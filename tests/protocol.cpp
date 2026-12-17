#include "../src/protocol.h"
#include "../src/demand.h"
static bool same(const char *a,const char *b){ while(*a && *a==*b){++a;++b;} return *a==*b; }
#define assert(condition) do { if(!(condition)) return __LINE__; } while(0)

// Build a Modbus read reply for `count` registers whose values come from `value(i)`.
template<class F> size_t reply(uint8_t *out, uint16_t count, F value){
  out[0]=1; out[1]=3; out[2]=2*count;
  for(uint16_t i=0;i<count;i++){ auto v=value(i); out[3+2*i]=v>>8; out[4+2*i]=v; }
  auto c=checksum(out,3+2*count);
  out[3+2*count]=c; out[4+2*count]=c>>8;
  return 5+2*count;
}

extern "C" __declspec(dllexport) int runTests(){
  PollDemand demand;
  assert(!demand.take(0) && !demand.live(32000));
  demand.preview(33000,0);
  assert(!demand.live(33001) && demand.take(33001) && !demand.take(33002));
  demand.preview(33200,33100);
  assert(!demand.take(33201)); // two simultaneous viewers can share a fresh frame
  demand.watch(50000,33100);
  assert(!demand.valid(50001,33100) && demand.take(50001));
  assert(demand.valid(50200,50100));
  demand.watch(5000000000LL,0);
  assert(demand.live(5000009999LL) && !demand.live(5000010000LL));

  // Model recognition from the BLE name: prefix plus serial digits only.
  assert(findModel("AC1802330001234567")->family==V2);
  assert(same(findModel("AC180P2330001234567")->prefix,"AC180P"));
  assert(same(findModel("EP500P2230001234")->prefix,"EP500P"));
  assert(same(findModel("EP5002230001234")->prefix,"EP500"));
  assert(findModel("AC200M2230001234")->family==V1 && findModel("EB3A0000000000000")->voltage==77);
  assert(findModel("EP6002230001234")->family==Grid);
  assert(findModel("Handsfree 1123")->family==V2);
  assert(!findModel("AC180") && !findModel("AC180X12") && !findModel("FOSSIBOT") && !findModel(nullptr));

  // Request framing: slave 1, function 3, CRC low byte first.
  uint8_t cmd[8];
  readCommand({0,1},cmd);
  assert(cmd[6]==0x84 && cmd[7]==0x0a);
  readCommand({10,40},cmd);
  assert(cmd[2]==0 && cmd[3]==10 && cmd[5]==40 && cmd[6]==0x65 && cmd[7]==0xd6);

  // V1: a reply split at every position is reassembled; the registers decode.
  auto ac300=findModel("AC3002230001234");
  uint8_t frame[2*62+5];
  auto n=reply(frame,40,[](int i)->uint16_t{
    int reg=10+i;
    return reg==43?81:reg==36?120:reg==37?0:reg==38?300:reg==39?19:reg==48?1:0;
  });
  for(size_t split=1;split<n;split++){
    Collector c;
    c.expect(40);
    assert(c.feed(frame,split)==Collector::More);
    assert(c.feed(frame+split,n-split)==Collector::Done);
    Reading r;
    apply(*ac300,{10,40},c,r);
    assert(r.soc10==810 && r.dcIn==120 && r.acIn==0 && r.acOut==300 && r.dcOut==19 && r.acOn==1);
  }
  // Voltage from the second V1 range, in tenths.
  n=reply(frame,21,[](int i)->uint16_t{return 70+i==77?2304:0;});
  Collector c;
  c.expect(21);
  assert(c.feed(frame,n)==Collector::Done);
  Reading r;
  apply(*ac300,{70,21},c,r);
  assert(r.ac10==2304);
  // A corrupted byte, a wrong length or a refused read never decode.
  frame[5]^=1;
  c.expect(21);
  assert(c.feed(frame,n)==Collector::Bad);
  c.expect(20);
  frame[5]^=1;
  assert(c.feed(frame,n)==Collector::Bad);
  uint8_t refused[5]={1,0x83,2};
  auto crc=checksum(refused,3);
  refused[3]=crc; refused[4]=crc>>8;
  c.expect(1);
  assert(c.feed(refused,5)==Collector::Refused);
  // Encrypted firmware greets with a key exchange.
  uint8_t hello[]={'*','*',1,0,0,0,0};
  c.expect(47);
  assert(c.feed(hello,sizeof(hello))==Collector::Bad && c.encrypted);

  // V2: SOC 102, powers 140-146, voltage 1314 in volts, AC switch 2011.
  auto ac180=findModel("AC1802330001234567");
  Range ranges[6];
  assert(plan(*ac180,ranges)==3 && ranges[0].start==100 && ranges[0].count==47 && ranges[1].start==1314);
  n=reply(frame,47,[](int i)->uint16_t{
    int reg=100+i;
    return reg==102?50:reg==140?10:reg==142?290:reg==144?0:reg==146?0:7;
  });
  Collector v2;
  v2.expect(47);
  assert(v2.feed(frame,n)==Collector::Done);
  Reading s;
  apply(*ac180,{100,47},v2,s);
  n=reply(frame,1,[](int)->uint16_t{return 230;});
  v2.expect(1);
  assert(v2.feed(frame,n)==Collector::Done);
  apply(*ac180,{1314,1},v2,s);
  assert(s.soc10==500 && s.acOut==290 && s.dcOut==10 && s.ac10==2300);
  finish(*ac180,s);
  // 1152 Wh at 50% with 300 W out: 576*0.9/300 h = 103 min.
  assert(s.input==0 && s.output==300 && s.charging==0 && s.left==103 && s.full==0);
  s.acIn=500;
  finish(*ac180,s);
  // 576 Wh missing at 200 W net: 576/(200*0.9) h = 192 min.
  assert(s.charging==1 && s.full==192 && s.left==0);
  // Grid passthrough: input covers the load. Runtime is what the battery would give at that load.
  s.acIn=300;
  finish(*ac180,s);
  assert(s.charging==0 && s.full==0 && s.left==103);
  // A SOC above 100 is not a battery level.
  n=reply(frame,47,[](int i)->uint16_t{return 100+i==102?4000:0;});
  v2.expect(47);
  assert(v2.feed(frame,n)==Collector::Done);
  Reading bad;
  apply(*ac180,{100,47},v2,bad);
  assert(bad.soc10==none);
  assert(tenths(229)==2290 && tenths(2290)==2290 && tenths(0)==0 && tenths(5000)==none);
  return 0;
}
