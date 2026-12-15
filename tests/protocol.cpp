#include "../src/protocol.h"
#include "../src/demand.h"
#define assert(condition) do { if(!(condition)) return __LINE__; } while(0)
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
  demand.watch(59000,58000);
  demand.preview(68900,68100);
  assert(demand.take(68999) && !demand.take(69000));
  demand.preview(90000,68200);
  assert(!demand.take(92000)); // the launcher has stopped waiting
  demand.watch(93000,68200);
  assert(demand.take(93001) && !demand.take(103000));
  demand.watch(103001,102000);
  assert(!demand.valid(103002,102000) && demand.valid(103100,103080));
  demand.watch(5000000000LL,0);
  assert(demand.live(5000009999LL) && !demand.live(5000010000LL));
  Decoder d;
  Reading r{};
  uint8_t frame[168]={17,4,0,0,0,80};
  assert(checksum(frame,6)==0xa6f2);
  auto put=[&](int reg,int n){frame[6+2*reg]=n>>8;frame[7+2*reg]=n;};
  auto seal=[&](){put(80,checksum(frame,166));};
  auto send=[&](int lo,int hi,int t){
    bool valid=false;
    for(int i=lo;i<hi;i++) valid |= d.feed(frame[i],t,r);
    return valid;
  };
  put(56,812);put(39,319);put(59,498);put(41,2048);put(6,125);
  seal();
  for(int split=1;split<168;split++){
    assert(!send(0,split,1));
    assert(send(split,168,2));
    assert(r.soc10==812 && r.output==319 && r.input==125 && r.left==498 && r.flags==2048);
  }
  frame[7]^=1;assert(!send(0,168,3));
  frame[1]=3;seal();assert(!send(0,168,4));
  frame[1]=4;put(56,1001);seal();assert(!send(0,168,5));
  put(56,0);seal();assert(!send(0,100,6));assert(!send(100,168,2000));
  assert(send(0,168,2200)&&r.soc10==0);
  return 0;
}
