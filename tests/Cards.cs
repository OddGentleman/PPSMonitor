using System;
using System.IO;
using System.Net.Http;
using System.Threading;
using System.Threading.Tasks;
class Cards {
    static void Test(bool ok,string name){if(!ok)throw new Exception(name);}
    static System.Collections.Generic.List<ScheduleDay> Day(string periods,string date="15.12.2030"){
        return OutageSchedule.Days("{\"current\":{\"queue\":4},\"schedule\":[{\"eventDate\":\""+date+"\",\"scheduleApprovedSince\":\"x\","+
            "\"queues\":{\"4.1\":[{\"from\":\"00:00\",\"to\":\"24:00\"}],\"4.2\":["+periods+"]}}]}");
    }
    sealed class Responses : HttpMessageHandler {
        public int Count;
        public bool HeldWhileDelayed, IgnoredRepeat;
        public string JSON;
        public LiveCard Card;
        public readonly TaskCompletionSource<bool> Pending=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken token){
            ++Count;
            string json=JSON;
            if(Count==2) throw new HttpRequestException("offline");
            if(Count==3) json="{}";
            if(Count==4) {
                HeldWhileDelayed=Card.Updates==1 && Card.Sample.output_watts==420 && Card.Delayed(Card.Sample);
                json=JSON.Replace("420","500");
            }
            if(Count==5) {
                IgnoredRepeat=Card.Updates==1 && Card.Sample.output_watts==420;
                json=JSON.Replace("420","530").Replace("4990","20").Replace("12345","12346");
            }
            if(Count>=6) {
                Pending.TrySetResult(true);
                await Task.Delay(10000,token);
            }
            return new HttpResponseMessage(System.Net.HttpStatusCode.OK){ Content=new StringContent(json) };
        }
    }
    static async Task VerifyPolling(string sample){
        var card=new LiveCard(2,84);
        var handler=new Responses {Card=card,JSON=sample.Replace("240",@"4990,""sample_id"":12345")};
        using(var http=new HttpClient(handler)){
            var loop=card.LoadStation(http);
            await handler.Pending.Task.WaitAsync(TimeSpan.FromSeconds(9));
            card.Close();
            await loop.WaitAsync(TimeSpan.FromSeconds(1));
            Test(handler.HeldWhileDelayed && handler.IgnoredRepeat,"hold during interruption, mark delay, ignore duplicate");
            Test(card.Closed && handler.Count==6 && card.Updates==2 && card.Sample.sample_id==12346 &&
                card.Sample.output_watts==530 && !card.Delayed(card.Sample),"fresh reading and cancellation");
            Console.WriteLine("PASS polling, interrupted connection, repeated id, recovery, stop");
        }
    }
    public static void Main(){
        var now=new DateTime(2030,12,15,12,0,0);
        var preview=new LiveCard(LiveCard.Demo,0);
        preview.Begin();
        Test(preview.Requests==0 && preview.Source=="demo" && preview.Sample.output_watts==850 &&
             preview.Plan.At(preview.PlanTime).Label=="Світло за графіком о 18:00" &&
             preview.Plan.At(preview.PlanTime).Value=="через 1 год 25 хв" &&
             preview.Plan.At(preview.PlanTime.AddSeconds(16)).Value=="через 1 год 24 хв","scheduled demo");
        preview.Close();
        var sample=@"{""connected"":true,""stale"":false,""age_ms"":240,""grid_present"":false,""battery"":84,""input_watts"":0,""output_watts"":420,""charging"":false,""remaining_minutes"":400,""time_to_full_minutes"":null}";
        var power=Reading.Parse(sample);
        var plan=OutageSchedule.Plan(now,new string('o',26)+new string('u',22),null).At(now);
        var a=CardData.Make(2,84,power,plan,false);
        Test(a.Title=="Світла нема" && a.Battery=="84 %" && a.Watts=="420 Вт" &&
            a.Left.Label=="Заряду ще на" && a.Left.Value=="≈ 6 год 40 хв" &&
            a.Grid.Label.Contains("13:00") && a.Grid.Value=="через 1 год","outage");
        Console.WriteLine(a.Left+" / "+a.Grid);
        var noPlan=CardData.Make(2,84,power,null,false);
        Test(noPlan.Grid==OutageSchedule.Missing && noPlan.Left.Value==a.Left.Value,"independent columns");
        Test(a.Height==318 && a.Metric=="Споживання","outage layout");
        var restored=@"{""connected"":true,""stale"":false,""age_ms"":250,""grid_present"":true,""battery"":39.3,""input_watts"":171,""output_watts"":0,""charging"":true,""ac_raw"":2354,""time_to_full_minutes"":1375}";
        power=Reading.Parse(restored);
        var day=now.Date.AddDays(1);
        var row="uuuuuuuuuuuuoooosuuuuuuuoooosuuuuuoooosuuuuuuuuu";
        var allOn=new string('u',48);
        var next=NextOutage.Find(day,row,null);
        var b=CardData.Make(3,44,power,null,false,next,day);
        Test(b.Title=="Світло є" && b.Battery=="39,3 %" && b.Watts=="171 Вт" && b.Metric=="Вхід станції" &&
            b.Left.Label=="Відключення 16.12" && b.Left.Value=="06:00–08:00" && b.Grid.Label=="До відключення" &&
            b.Grid.Value=="6 год" && b.Height==318,"restored");
        Console.WriteLine(b.Title+" / "+b.Battery+" / "+b.Watts+" / "+b.Left+" / "+b.Grid);
        var green=CardData.Make(LiveCard.RestoredTest,0,power,null,false,next,day.AddMinutes(1));
        Test(green.Title==b.Title && green.Watts==b.Watts && green.Grid.Value=="5 год 59 хв","green test");
        Test(next.Countdown(day.AddHours(6)).Value=="вже час","no negative countdown");
        Test(NextOutage.Find(day.AddHours(6.5),row,null).Window.Value=="12:00–14:00","skip current");
        Test(NextOutage.Find(day.AddHours(14),row,null).Window.Value=="17:00–19:00","skip possible");
        Test(!NextOutage.NeedsTomorrow(day,row) && NextOutage.NeedsTomorrow(day.AddHours(20),row),"fetch tomorrow on demand");
        Test(NextOutage.Find(day.AddHours(20),row,row).Window.Label=="Відключення 17.12","tomorrow");
        Test(NextOutage.Find(day.AddHours(20),row,null,true).Note.Contains("ще не опубліковано"),"unpublished");
        Test(NextOutage.Find(day,null,null).Note.Contains("недоступний"),"unavailable");
        Test(NextOutage.Find(day,allOn,allOn).Note.Contains("не заплановано"),"all on");
        var night=new string('u',46)+"oo";
        var afterMidnight="oo"+row.Substring(2);
        Test(NextOutage.NeedsTomorrow(day,night) && NextOutage.Find(day,night,afterMidnight).Window.Value=="23:00–01:00","overnight");
        Test(NextOutage.Find(day,night,null).Window.Value=="з 23:00","unknown end");
        Test(NextOutage.Find(day.AddHours(23.5),night,afterMidnight).Window.Value=="06:00–08:00","skip continued outage");
        Test(NextOutage.Find(day.AddHours(23.5),allOn,afterMidnight).Window.Value=="00:00–01:00","midnight start");
        var withoutInput=Reading.Parse(restored.Replace("171","null").Replace(@"""output_watts"":0",@"""output_watts"":420"));
        Test(CardData.Make(3,39,withoutInput,null,false).Watts=="—","never substitute output for input");
        Test(Reading.Parse(restored.Replace("171","null"),true)==null &&
             Reading.Parse(restored.Replace(@"""output_watts"":0",@"""output_watts"":null"),true)!=null,"independent input");
        var demo=CardData.Make(1,0,power,plan,false);
        Test(demo.Watts=="0 Вт" && demo.Height==224 && demo.Grid==null && demo.Left==null,"test during charge");
        Test(CardData.Make(2,39,withoutInput,plan,false).Left.Value=="Невідомо","no charging ETA on outage");
        var offline=CardData.Make(3,39,null,null,false,next,day);
        Test(offline.Battery=="39 %" && offline.Watts=="—" && offline.Grid.Value=="6 год","schedule independent of station");
        power.charging=false;power.input_watts=0;power.output_watts=0;power.remaining_minutes=20123;
        var c=CardData.Make(1,0,power,null,false);
        Test(c.Watts=="0 Вт" && c.Left==null && c.Grid==null,"idle");
        Test(CardData.Make(2,44,power,plan,false).Left.Value=="Немає","idle runtime");
        Test(Reading.Parse(sample.Replace("240","5000"))==null && Reading.Parse("{}")==null,"stale");
        Test(CardData.Make(2,72,null,plan,false).Battery=="72 %" && CardData.Make(1,0,null,plan,false).Battery!="0 %","no wifi");
        Test(OutageSchedule.Row(Day(""),now)==new string('u',48),"no outages");
        var two=OutageSchedule.Row(Day("{\"from\":\"10:15\",\"to\":\"12:00\"},{\"to\":\"00:00\",\"from\":\"22:00\"}"),now);
        Test(two==new string('u',20)+"oooo"+new string('u',20)+"oooo","periods, field order, midnight");
        Test(OutageSchedule.Row(Day(""),now.AddDays(1))==null && OutageSchedule.Row(OutageSchedule.Days("[]"),now)==null,"bad date");
        Test(OutageSchedule.Row(Day("{\"from\":\"10:00\",\"to\":\"25:00\"}"),now)==null && OutageSchedule.Days("<html>")==null,"bad times");
        var start=now.Date.AddHours(16).AddMinutes(35).AddSeconds(47);
        var target=OutageSchedule.Plan(start,new string('o',36)+new string('u',12),null);
        Test(target.At(start).Label=="Світло за графіком о 18:00" && target.At(start).Value=="через 1 год 25 хв","time to restoration");
        Test(target.At(start.AddSeconds(13)).Value=="через 1 год 24 хв","minute boundary");
        Test(target.At(now.Date.AddHours(18).AddSeconds(-1)).Value=="через 1 хв","last minute");
        Test(target.At(now.Date.AddHours(18)).Value=="вже має бути","no false recovery");
        Test(OutageSchedule.Plan(now,new string('u',48),null).At(now).ToString()=="Відключення поза графіком","unscheduled");
        Test(OutageSchedule.Plan(now,null,null).At(now)==OutageSchedule.Missing,"no forecast");
        Test(OutageSchedule.Plan(now,new string('s',48),null).At(now).Value=="вже зараз","uncertain");
        var late=now.Date.AddHours(23).AddMinutes(59).AddSeconds(50);
        var midnight=OutageSchedule.Plan(late,new string('o',48),"os"+new string('u',46));
        Test(midnight.At(late).Label=="Можливо, завтра о 00:30" && midnight.At(late).Value=="через 31 хв","midnight");
        Test(midnight.At(late.AddSeconds(10)).Label=="Світло можливе о 00:30" && midnight.At(late.AddSeconds(10)).Value=="через 30 хв","next day");
        Test(!OutageSchedule.Plan(now,new string('o',48),null).At(now).Label.Contains("00:00"),"no next day");
        Console.WriteLine(target.At(start)+" / "+midnight.At(late));
        Console.WriteLine("PASS cards");
        VerifyPolling(sample).GetAwaiter().GetResult();
    }
}

internal static class LocalConfig {
    public const string MonitorIP="192.0.2.42";
    public const string Group="4.2";
}
