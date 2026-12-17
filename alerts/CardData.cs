using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Runtime.Serialization;
using System.Runtime.Serialization.Json;
using System.Text;
using System.Text.RegularExpressions;

[DataContract]
internal sealed class Reading
{
    [DataMember] public bool connected {get;set;}
    [DataMember] public bool? stale {get;set;}
    [DataMember] public int? age_ms {get;set;}
    [DataMember] public long? sample_id {get;set;}
    internal long MeasuredAtMs;
    [DataMember] public double? battery {get;set;}
    [DataMember] public int? input_watts {get;set;}
    [DataMember] public int? output_watts {get;set;}
    [DataMember] public bool? grid_present {get;set;}
    [DataMember] public bool? charging {get;set;}
    [DataMember] public int? remaining_minutes {get;set;}

    public static Reading Parse(string json,bool useInput=false)
    {
        if (String.IsNullOrEmpty(json) || json.Length>4096) return null;
        using(var input=new MemoryStream(Encoding.UTF8.GetBytes(json))){
            var d=(Reading)new DataContractJsonSerializer(typeof(Reading)).ReadObject(input);
            int? watts=useInput ? d?.input_watts : d?.output_watts;
            return d!=null && d.connected && d.stale==false && d.age_ms>=0 && d.age_ms<5000 &&
                d.battery>=0 && d.battery<=100 && watts>=0 && watts<65535 ? d : null;
        }
    }
}

internal sealed class TimeColumn
{
    public readonly string Label, Value;
    public TimeColumn(string label,string value){ Label=label; Value=value; }
    public override string ToString() => Label+" "+Value;
}

internal sealed class CardData
{
    public string Title, Battery, Watts, Note="";
    public TimeColumn Left, Grid;
    public string Metric="Споживання";
    public bool Restored;
    public int Height => Grid!=null ? 318 : Note!="" ? 270 : 224;
    public static string Number(double n) => n.ToString("0.#",CultureInfo.InvariantCulture).Replace('.',',');
    internal static string Duration(int? minutes){
        if(!(minutes>0 && minutes<65535)) return "";
        int m=minutes.Value;
        return (m>=60 ? m/60+" год" : "") +
            (m%60==0 ? "" : (m>=60 ? " " : "") + m%60+" хв");
    }

    public static CardData Make(int kind, int percent, Reading d, TimeColumn schedule, bool waiting,
        NextOutage next=null, DateTime? now=null)
    {
        bool test=kind==1, outage=kind==2 || (test && d?.grid_present==false);
        bool restored=kind==3 || kind==LiveCard.RestoredTest;
        var card=new CardData {
            Title=test ? "Стан станції BLUETTI" :
                (outage ? "Світла нема" : "Світло є"),
            Battery=test || kind==LiveCard.RestoredTest ? "—" : percent+" %", Watts="—",
            Grid=outage ? schedule ?? OutageSchedule.Missing : null
        };
        if(restored){
            card.Restored=true;
            card.Metric="Вхід станції";
            if(d!=null){
                card.Battery=Number(d.battery.Value)+" %";
                if(d.input_watts>=0 && d.input_watts<65535) card.Watts=d.input_watts+" Вт";
            }
            if(next==null) card.Note="Перевіряємо графік…";
            else {
                card.Note=next.Note;
                card.Left=next.Window;
                card.Grid=next.Countdown(now ?? OutageSchedule.Now());
            }
            return card;
        }
        if(d==null){
            if(outage) card.Left=new TimeColumn("Час роботи",waiting ? "Уточнюємо…" : "Немає даних");
            else if(!waiting) card.Note="Немає свіжих показників";
            return card;
        }
        card.Battery=Number(d.battery.Value)+" %";
        card.Watts=d.output_watts+" Вт";
        if(!outage) return card;
        // Only show a discharge estimate while the station is supplying a load.
        var left=Duration(d.remaining_minutes);
        if(d.output_watts>0 && d.input_watts==0 && d.charging!=true && d.grid_present!=true && left!="")
            card.Left=new TimeColumn("Заряду ще на","≈ "+left);
        else
            card.Left=d.output_watts==0 ? new TimeColumn("Навантаження","Немає") :
                new TimeColumn("Час роботи","Невідомо");
        return card;
    }
}

// Only a new run of confirmed outage slots counts. A block already in
// progress (including one spanning midnight) is not the next outage.
internal sealed class NextOutage
{
    public readonly string Note="";
    public readonly TimeColumn Window;
    readonly DateTime start;
    public NextOutage(string note){ Note=note; }
    NextOutage(DateTime start, DateTime? end){
        this.start=start;
        string from=start.ToString("HH:mm",CultureInfo.InvariantCulture);
        string range=end.HasValue ? from+"–"+end.Value.ToString("HH:mm",CultureInfo.InvariantCulture) : "з "+from;
        Window=new TimeColumn("Відключення "+start.ToString("dd.MM",CultureInfo.InvariantCulture),range);
    }
    public TimeColumn Countdown(DateTime now){
        if(Window==null)return null;
        int minutes=(int)Math.Ceiling(OutageSchedule.Until(now,start).TotalMinutes);
        return minutes>0 ? new TimeColumn("До відключення",CardData.Duration(minutes)) :
            new TimeColumn("За графіком","вже час");
    }
    static int FindStart(DateTime now,string cells){
        for(int i=now.Hour*2+now.Minute/30+1;i<cells.Length;i++)
            if(cells[i]=='o' && cells[i-1]!='o') return i;
        return -1;
    }
    public static bool NeedsTomorrow(DateTime now,string today){
        if(today==null) return false;
        int i=FindStart(now,today);
        return i<0 || today.Substring(i).TrimEnd('o').Length==0;
    }
    public static NextOutage Find(DateTime now,string today,string tomorrow,bool notPublished=false){
        if(today==null)return new NextOutage("Графік відключень недоступний");
        string cells=today+(tomorrow??"");
        int i=FindStart(now,cells);
        if(i<0){
            if(tomorrow!=null)return new NextOutage("Відключень за графіком не заплановано");
            return new NextOutage(notPublished ? "Графік на завтра ще не опубліковано" :
                "Графік на завтра недоступний");
        }
        int end=i+1;
        while(end<cells.Length && cells[end]=='o') end++;
        return new NextOutage(now.Date.AddMinutes(i*30),
            end==cells.Length ? (DateTime?)null : now.Date.AddMinutes(end*30));
    }
}

// Keep the target from the dated schedule even if the card spans midnight.
internal sealed class GridPlan
{
    readonly TimeColumn message;
    readonly DateTime? target;
    readonly bool possible;
    public GridPlan(TimeColumn message){ this.message=message; }
    public GridPlan(DateTime target,bool possible){ this.target=target; this.possible=possible; }

    public TimeColumn At(DateTime now){
        if(!target.HasValue) return message;
        var end=target.Value;
        var remaining=OutageSchedule.Until(now,end);
        if(remaining<=TimeSpan.Zero)
            return possible ? OutageSchedule.PossibleNow : new TimeColumn("За графіком світло","вже має бути");
        string duration=CardData.Duration((int)Math.Ceiling(remaining.TotalMinutes));
        bool tomorrow=end.Date>now.Date;
        string time=end.ToString("HH:mm",CultureInfo.InvariantCulture);
        string label=possible ? (tomorrow ? "Можливо, завтра о " : "Світло можливе о ") :
            (tomorrow ? "За графіком завтра о " : "Світло за графіком о ");
        return new TimeColumn(label+time,"через "+duration);
    }
}

// Prykarpattiaoblenergo (be-svitlo.oe.if.ua): days with outage periods per queue. Only these fields are read.
[DataContract] internal sealed class ScheduleReply { [DataMember(Name="schedule")] public List<ScheduleDay> Days {get;set;} }
[DataContract] internal sealed class ScheduleDay {
    [DataMember(Name="eventDate")] public string Date {get;set;}
    [DataMember(Name="queues")] public Dictionary<string,List<SchedulePeriod>> Queues {get;set;}
}
[DataContract] internal sealed class SchedulePeriod {
    [DataMember(Name="from")] public string From {get;set;}
    [DataMember(Name="to")] public string To {get;set;}
}

// Use only the dated configured queue. Nothing from the provider is rendered as markup.
internal static class OutageSchedule
{
    static readonly TimeZoneInfo Kyiv=FindZone();
    static TimeZoneInfo FindZone(){
        foreach(string zone in new[]{"Europe/Kyiv","Europe/Kiev","FLE Standard Time"}){
            try {return TimeZoneInfo.FindSystemTimeZoneById(zone);}
            catch(TimeZoneNotFoundException){}
            catch(InvalidTimeZoneException){}
        }
        return TimeZoneInfo.Local;
    }
    public static DateTime Now() => TimeZoneInfo.ConvertTimeFromUtc(DateTime.UtcNow,Kyiv);
    public static TimeSpan Until(DateTime now,DateTime end) =>
        end-now+Kyiv.GetUtcOffset(now)-Kyiv.GetUtcOffset(end);

    static int? Minutes(string hm){
        var m=Regex.Match(hm??"",@"^\s*(\d{1,2}):(\d{2})\s*$");
        if(!m.Success) return null;
        int min=int.Parse(m.Groups[2].Value,CultureInfo.InvariantCulture), v=int.Parse(m.Groups[1].Value,CultureInfo.InvariantCulture)*60+min;
        return min<60 && v<=1440 ? v : (int?)null;
    }
    public static List<ScheduleDay> Days(string json){
        if(String.IsNullOrEmpty(json) || json.Length>524288) return null;
        var settings=new DataContractJsonSerializerSettings{UseSimpleDictionaryFormat=true};
        try {
            using(var input=new MemoryStream(Encoding.UTF8.GetBytes(json))){
                string t=json.TrimStart();
                if(t.StartsWith("[")) return (List<ScheduleDay>)new DataContractJsonSerializer(typeof(List<ScheduleDay>),settings).ReadObject(input);
                if(t.StartsWith("{")) return ((ScheduleReply)new DataContractJsonSerializer(typeof(ScheduleReply),settings).ReadObject(input)).Days;
            }
        }catch(Exception){ }
        return null;
    }
    // The configured queue on that day as 48 half-hour cells: o if any planned outage touches the half hour.
    public static string Row(List<ScheduleDay> days,DateTime day)
    {
        if(days==null) return null;
        string date=day.ToString("dd.MM.yyyy",CultureInfo.InvariantCulture);
        foreach(var d in days){
            List<SchedulePeriod> list=null;
            if(d==null || d.Date!=date || d.Queues==null || !d.Queues.TryGetValue(LocalConfig.Group,out list) || list==null) continue;
            var cells=new string('u',48).ToCharArray();
            foreach(var p in list){
                int? a=Minutes(p?.From), b=Minutes(p?.To);
                if(a==null || b==null || a>=1440) return null;
                int end=b<=a ? 1440 : b.Value;  // 00:00 or past midnight: until the end of the day
                for(int i=a.Value/30;i*30<end;i++) cells[i]='o';
            }
            return new string(cells);
        }
        return null;
    }
    public static readonly TimeColumn Missing=new TimeColumn("Графік","Недоступний");
    public static readonly TimeColumn PossibleNow=new TimeColumn("Світло можливе","вже зараз");
    public static GridPlan Plan(DateTime now,string today,string tomorrow)
    {
        if(today==null)return new GridPlan(Missing);
        int slot=now.Hour*2+now.Minute/30;
        if(today[slot]=='u')return new GridPlan(new TimeColumn("Відключення","поза графіком"));
        string both=today+(tomorrow??"");
        int end=slot;
        while(end<both.Length && both[end]=='o')end++;
        if(end==both.Length)return new GridPlan(new TimeColumn("Коли буде світло","Поки невідомо"));
        if(end==slot)return new GridPlan(PossibleNow);
        return new GridPlan(now.Date.AddMinutes(end*30),both[end]=='s');
    }
}
