using System;
using System.Diagnostics;
using System.Net.Http;
using System.Threading;
using System.Threading.Tasks;

// One polling loop per visible card. The NUI thread owns all labels.
internal sealed class LiveCard
{
    public const int DisplayMs=30000;
    public const int Demo=4;
    public const int RestoredTest=5;
    public bool Restored => Kind==3 || Kind==RestoredTest;
    static readonly DateTime DemoStart=new DateTime(2030,12,15,16,35,45);
    public DateTime PlanTime => Kind==Demo ? DemoStart+clock.Elapsed : OutageSchedule.Now();
    public long Minute => (Kind==Demo ? PlanTime : DateTime.UtcNow).Ticks/TimeSpan.TicksPerMinute;
    const int PeriodMs=1000;
    readonly Stopwatch clock=Stopwatch.StartNew();
    readonly CancellationTokenSource stop=new CancellationTokenSource();
    const string StatusUrl="http://"+LocalConfig.MonitorIP+"/status";
    const string HoursUrl="https://oblenergo.cv.ua/shutdowns/";
    public readonly int Kind, Percent;
    public volatile Reading Sample;
    public volatile GridPlan Plan=new GridPlan(new TimeColumn("Графік","Перевіряємо…"));
    public volatile NextOutage Next;
    public volatile string Source="waiting", Schedule="skip";
    public volatile bool Done, PlanDone;
    public volatile int Requests, Updates;
    public bool Closed => stop.IsCancellationRequested;
    public void Close(){ stop.Cancel(); }
    public bool Delayed(Reading sample) => Kind!=Demo && sample!=null && clock.ElapsedMilliseconds-sample.MeasuredAtMs>=5000;

    public LiveCard(int kind,int percent){Kind=kind; Percent=percent;}

    static HttpClient Client(int seconds) {
        return new HttpClient(new HttpClientHandler { AllowAutoRedirect=false, UseProxy=false }){
            Timeout=TimeSpan.FromSeconds(seconds), MaxResponseContentBufferSize=524288
        };
    }

    public void Begin(){
        if(Kind==Demo){
            // Isolated demo: at 15 s the simulated clock crosses the next minute.
            Sample=new Reading { battery=65, output_watts=850, input_watts=0,
                grid_present=false, charging=false, remaining_minutes=160 };
            Plan=OutageSchedule.Plan(DemoStart,new string('o',36)+new string('u',12),null);
            Source=Schedule="demo";
            Done=PlanDone=true;
            return;
        }
        Task.Run(async ()=>{
            using(var http=Client(3)) await LoadStation(http).ConfigureAwait(false);
        });
        Task.Run(LoadSchedule);
    }

    internal async Task LoadStation(HttpClient http){
        var token=stop.Token;
        try{
            for(long due=0;due<DisplayMs && !Closed;due+=PeriodMs){
                long wait=due-clock.ElapsedMilliseconds;
                if(wait>0) await Task.Delay((int)wait,token).ConfigureAwait(false);
                if(Closed || clock.ElapsedMilliseconds>=DisplayMs) break;
                try {
                    Requests++;
                    using(var response=await http.GetAsync(StatusUrl,token).ConfigureAwait(false)){
                        response.EnsureSuccessStatusCode();
                        var d=Reading.Parse(await response.Content.ReadAsStringAsync().ConfigureAwait(false),Restored);
                        if(Closed || clock.ElapsedMilliseconds>=DisplayMs) break;
                        if(d==null) Source="stale";
                        else if(d.sample_id.HasValue && d.sample_id==Sample?.sample_id) Source="repeat";
                        else {
                            d.MeasuredAtMs=clock.ElapsedMilliseconds-d.age_ms.Value;
                            Sample=d;
                            Updates++;
                            Source="live";
                        }
                    }
                }catch(Exception e){
                    if(Closed) break;
                    Source=e.GetType().Name;
                }
                Done=true;
                // Skip missed slots on a slow connection instead of sending a burst.
                due=Math.Max(due,clock.ElapsedMilliseconds/PeriodMs*PeriodMs);
            }
        }catch(OperationCanceledException) when(Closed){}
    }
    async Task LoadSchedule(){
        Schedule="pending";
        try {
            var now=OutageSchedule.Now();
            using(var http=Client(4)){
                var today=OutageSchedule.Row(await http.GetStringAsync(HoursUrl).ConfigureAwait(false),now);
                string tomorrow=null;
                bool unpublished=false;
                bool needNext=Restored ? NextOutage.NeedsTomorrow(now,today) :
                    today!=null && today.Substring(now.Hour*2+now.Minute/30).Trim('o').Length==0;
                if(needNext && !Closed){
                    try {
                        var html=await http.GetStringAsync(HoursUrl+"?next").ConfigureAwait(false);
                        tomorrow=OutageSchedule.Row(html,now.AddDays(1));
                        unpublished=tomorrow==null && OutageSchedule.Row(html,now)!=null;
                    }catch(Exception){ }
                }
                if(Restored) Next=NextOutage.Find(now,today,tomorrow,unpublished);
                else Plan=OutageSchedule.Plan(now,today,tomorrow);
                Schedule=today==null ? "unavailable" : "verified";
            }
        }catch(Exception e){
            Schedule=e.GetType().Name;
            if(Restored) Next=new NextOutage("Графік відключень недоступний");
            else Plan=new GridPlan(OutageSchedule.Missing);
        }
        finally { PlanDone=true; }
    }
}
