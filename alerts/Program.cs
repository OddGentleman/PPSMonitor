// Tizen 5.0 notification-window technique adapted from busycursor/tizen-notifier, see LICENSE-notifier.txt.
using System;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Threading;
using System.Diagnostics;
using Tizen.NUI;
using Tizen.NUI.BaseComponents;
using Timer = Tizen.NUI.Timer;

sealed class GridNotice : NUIApplication
{
    const int Port = 9136;
    readonly Stopwatch clock = Stopwatch.StartNew();
    long hideAt, resizeAt;
    Timer timer;
    View panel, stripe, separator;
    TextLabel title, note, eyebrow, battery, watts, metric, delay;
    TextLabel leftLabel, leftValue, gridLabel, gridValue;
    Color mint, white;
    LiveCard card;
    string rendered = "";
    bool stationDrawn, planDrawn, delayDrawn;
    long drawnMinute;
    Reading displayed;
    volatile bool allowed, running;
    volatile string state = "starting";
    string phase="created", issue="";
    int ticks, shown, stage;
    int queued;
    TcpListener listener;
    byte[] key;

    static void SizeWindow(bool show)
    {
        var w = Window.Instance;
        w.WindowPosition = new Position2D(0, 0);
        w.WindowSize = show ? new Size2D(1920, 1080) : new Size2D(1, 1);
    }

    void Configure()
    {
        var w = Window.Instance;
        w.BackgroundColor = Color.Transparent;
        w.SetTransparency(true);
        w.SetAcceptFocus(false);
        w.Type = WindowType.Notification;
        allowed = w.SetNotificationLevel(NotificationLevel.Base);
        SizeWindow(false);
        if (hideAt > clock.ElapsedMilliseconds) SizeWindow(true);
    }

    TextLabel Line(int y, int size, int height, Color color, int x=36, int width=624)
    {
        var line = new TextLabel {
            Position = new Position(x,y,0), Size = new Size(width,height,0),
            PixelSize = size, TextColor = color,
            HorizontalAlignment = HorizontalAlignment.Begin, VerticalAlignment = VerticalAlignment.Center
        };
        panel.Add(line);
        return line;
    }

    void Display(int kind, int percent)
    {
        bool test = kind==1, restored = kind==3 || kind==LiveCard.RestoredTest;
        var color = test ? new Color(.35f,.83f,1,1) :
            (restored ? new Color(.28f,.95f,.69f,1) : new Color(1,.62f,.25f,1));
        stripe.BackgroundColor = color;
        eyebrow.TextColor = color;
        eyebrow.Text = (test || kind==LiveCard.Demo || kind==LiveCard.RestoredTest) ? "FOSSiBOT    /    ТЕСТ" : "FOSSiBOT    /    F3600 PRO";
        card?.Close();
        card=new LiveCard(kind,percent);
        card.Begin();
        DrawData();
        hideAt = clock.ElapsedMilliseconds + LiveCard.DisplayMs;
        stage=kind;
        shown++;
        panel.Position=new Position(1184,58,0);
        resizeAt = clock.ElapsedMilliseconds + 500;
        panel.Show();
        panel.RaiseToTop();
        SizeWindow(true);
    }

    // Both columns use the same type scale. Measure only when the text changes.
    static void FitPair(TextLabel left,TextLabel right,string a,string b,int size){
        if(left.Text==a && right.Text==b) return;
        left.Text=a;
        right.Text=b;
        for(;size>=18;size--){
            left.PixelSize=right.PixelSize=size;
            if(left.NaturalSize.Width<=266 && right.NaturalSize.Width<=306) break;
        }
    }

    void DrawData(){
        stationDrawn=card.Done;
        planDrawn=card.PlanDone;
        displayed=card.Sample;
        delayDrawn=card.Delayed(displayed);
        delay.Text=delayDrawn ? "Дані із затримкою" : "";
        drawnMinute=card.Minute;
        var now=card.PlanTime;
        var plan=card.Restored ? null : card.Plan.At(now);
        var d=CardData.Make(card.Kind==LiveCard.Demo ? 2 : card.Kind,card.Percent,displayed,plan,!stationDrawn,card.Next,now);
        panel.Size=new Size(670,d.Height,0);
        stripe.Size=new Size(8,d.Height,0);
        title.Text=d.Title;
        battery.Text=d.Battery;
        metric.Text=d.Metric;
        watts.Text=d.Watts;
        note.Text=d.Note;
        if(d.Grid!=null){
            separator.Show();
            leftValue.TextColor=d.Restored ? white : mint;
            gridValue.TextColor=d.Restored ? mint : white;
            FitPair(leftLabel,gridLabel,d.Left.Label,d.Grid.Label,23);
            FitPair(leftValue,gridValue,d.Left.Value,d.Grid.Value,32);
        }else{
            separator.Hide();
            leftLabel.Text=gridLabel.Text=leftValue.Text=gridValue.Text="";
        }
        rendered="sample="+displayed?.sample_id+" delayed="+delayDrawn+" height="+d.Height+" | "+d.Title+" | "+d.Battery+" | "+d.Metric+" "+d.Watts+" | "+d.Note+d.Left+" | "+d.Grid;
    }

    protected override void OnCreate()
    {
        base.OnCreate();
        Configure();
        panel = new View { Position = new Position(1184,58,0), Size = new Size(670,318,0),
            BackgroundColor = new Color(.035f,.078f,.118f,.97f) };
        stripe = new View { Position = new Position(0,0,0), Size = new Size(8,318,0) };
        panel.Add(stripe);
        var muted=new Color(.72f,.81f,.88f,1);
        mint=new Color(.40f,.92f,.76f,1);
        white=new Color(.96f,.98f,1,1);
        eyebrow=Line(12,22,33,Color.White,36,335);
        delay=Line(12,21,33,new Color(1,.72f,.35f,1),380,260);
        delay.HorizontalAlignment=HorizontalAlignment.End;
        title=Line(43,38,54,Color.White);
        panel.Add(new View { Position=new Position(36,103,0), Size=new Size(600,2,0),
            BackgroundColor=new Color(.20f,.29f,.36f,1) });
        Line(113,23,33,muted,36,250).Text="Заряд батареї";
        metric=Line(113,23,33,muted,330,310);
        battery=Line(142,50,64,new Color(.40f,.92f,.76f,1),36,270);
        watts=Line(142,50,64,Color.White,330,310);
        note=Line(211,26,43,Color.White);
        separator=new View { Position=new Position(36,210,0), Size=new Size(600,1,0),
            BackgroundColor=new Color(.20f,.29f,.36f,1) };
        panel.Add(separator);
        var caption=new Color(.75f,.83f,.89f,1);
        leftLabel=Line(220,23,34,caption,36,270);
        gridLabel=Line(220,23,34,caption,330,310);
        leftValue=Line(252,32,46,mint,36,270);
        gridValue=Line(252,32,46,white,330,310);
        var emphasis=new PropertyMap();
        emphasis.Add("weight",new PropertyValue("semiBold"));
        leftValue.FontStyle=emphasis;
        gridValue.FontStyle=emphasis;
        panel.Hide();
        Window.Instance.GetDefaultLayer().Add(panel);
        timer = new Timer(50);
        timer.Tick += (s,e) => {
          try {
            var next = Interlocked.Exchange(ref queued,0);
            if (next!=0) Display(next>>8, next&255);
            var now = clock.ElapsedMilliseconds;
            if (hideAt>0 && now>=hideAt) {
                card.Close();
                hideAt=0; resizeAt=0; stage=0; panel.Hide(); SizeWindow(false);
            } else if (resizeAt>0 && now>=resizeAt) {
                resizeAt=0; SizeWindow(false); SizeWindow(true);
            }
            if(stage!=0 && (card.Sample!=displayed || card.Done!=stationDrawn ||
                card.PlanDone!=planDrawn || card.Delayed(displayed)!=delayDrawn ||
                drawnMinute!=card.Minute))DrawData();
            if(++ticks%8==0){
                var w=Window.Instance;
                var sz=w.WindowSize;
                state=$"{phase} ticks={ticks} shows={shown} stage={stage} size={sz.Width}x{sz.Height} level={w.GetNotificationLevel()} error={issue} data={card?.Source} reads={card?.Requests} updates={card?.Updates} plan={card?.Schedule} {rendered}";
            }
          } catch(Exception ex){issue=ex.GetType().Name;state="error "+issue;}
            return true;
        };
        timer.Start();
        key = File.ReadAllBytes(System.IO.Path.Combine(Tizen.Applications.Application.Current.DirectoryInfo.Resource,"notice.key"));
        if (key.Length!=32) return;
        running=true;
        new Thread(Serve){IsBackground=true}.Start();
    }

    protected override void OnResume() { base.OnResume(); phase="resume"; Configure(); }
    protected override void OnPause() { base.OnPause(); phase="pause"; }
    protected override void OnTerminate()
    {
        running=false;
        card?.Close();
        listener?.Stop();
        timer?.Stop();
        base.OnTerminate();
    }

    // One fresh challenge per connection. Only fixed templates are accepted.
    void Reply(TcpClient connection)
    {
        connection.ReceiveTimeout = 3000;
        connection.SendTimeout = 3000;
        using (var stream=connection.GetStream())
        using (var rng=RandomNumberGenerator.Create())
        using (var h=new HMACSHA256(key)) {
            byte[] data=new byte[34], request=new byte[34];
            rng.GetBytes(data);
            stream.Write(data,0,32);
            for (int pos=0;pos<34;) {
                int n=stream.Read(request,pos,34-pos);
                if(n<=0) return;
                pos+=n;
            }
            data[32]=request[0]; data[33]=request[1];
            var sig=h.ComputeHash(data);
            int diff=0;
            for(int i=0;i<32;i++) diff|=sig[i]^request[i+2];
            if (diff!=0 || request[0]>LiveCard.RestoredTest || request[1]>100) return;
            if (request[0]>=LiveCard.Demo && request[1]!=0) return;
            if(request[0]!=0) Interlocked.Exchange(ref queued, (request[0]<<8) | request[1]);
            stream.WriteByte(allowed ? (byte)'Y' : (byte)'N');
            if(request[0]==0){
                var details=System.Text.Encoding.UTF8.GetBytes(state+"\n");
                stream.Write(details,0,details.Length);
            }
        }
    }

    void Serve()
    {
        listener=new TcpListener(IPAddress.Any,Port);
        try {
            listener.Start(2);
            while(running){
                try { using(var connection=listener.AcceptTcpClient()) Reply(connection); }
                catch(IOException) { }
                catch(SocketException) { if(running) Thread.Sleep(200); }
            }
        } catch (Exception ex) { Tizen.Log.Warn("FmAlert",ex.GetType().Name); }
    }
    static void Main(string[] args) { new GridNotice().Run(args); }
}
