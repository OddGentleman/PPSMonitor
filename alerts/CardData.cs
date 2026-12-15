using System;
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
            Title=test ? "Стан станції F3600 Pro" :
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

// Use only the dated configured group row. No HTML from the provider is rendered.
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

    public static string Row(string html,DateTime day)
    {
        if(String.IsNullOrEmpty(html) || html.Length>524288) return null;
        var date=Regex.Match(html,@"<div\b[^>]*\bid=['""]gsv_t['""][^>]*>[\s\S]{0,600}?<b>\s*(\d\d\.\d\d\.\d{4})\s*</b>",RegexOptions.IgnoreCase);
        if(!date.Success || date.Groups[1].Value!=day.ToString("dd.MM.yyyy",CultureInfo.InvariantCulture))return null;
        var row=Regex.Match(html,@"<div\b[^>]*\bid=['""]inf"+LocalConfig.Group+@"['""][^>]*>([\s\S]*?)</div>",RegexOptions.IgnoreCase);
        if(!row.Success || row.Groups[1].Length>4096)return null;
        var cells=new StringBuilder();
        var rest=Regex.Replace(row.Groups[1].Value.ToLowerInvariant(),@"<([uos])>\s*(мз|в|з)\s*</\1>", m=>{
            char tag=m.Groups[1].Value[0];
            string expected=tag=='o' ? "в" : tag=='s' ? "мз" : "з";
            cells.Append(m.Groups[2].Value==expected ? tag : '?');
            return "";
        });
        return cells.Length==48 && rest.Trim()=="" && !cells.ToString().Contains("?") ? cells.ToString() : null;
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
