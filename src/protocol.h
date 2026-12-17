#pragma once
#include <stdint.h>
#include <stddef.h>

// Bluetti stations speak Modbus RTU over BLE: write to FF02, replies arrive on FF01.
// Register maps follow warhammerkid/bluetti_mqtt and Patrick762/bluetti-bt-lib (MIT).
// Read only: this file never builds a write command.

// Standard Modbus CRC. The low byte goes first on the wire.
inline uint16_t checksum(const uint8_t *p, size_t n) {
  uint16_t c = 65535;
  while(n--) {
    c ^= *p++;
    for(int bit=0; bit<8; ++bit) c = (c>>1) ^ ((c&1) ? 0xa001 : 0);
  }
  return c;
}
inline uint16_t wordBE(const uint8_t *p) { return (p[0]<<8) | p[1]; }
static constexpr uint16_t none=65535;

// V1: classic map (SOC 43, powers 36-39). V2: IoT map (SOC 102, powers 140-146).
// Grid: home systems that report PV, grid and AC phase power instead.
enum Family : uint8_t { Unsupported=0, V1=1, V2=2, Grid=3 };
// Voltage register for grid detection. 0 means the model reports none.
struct Model { const char *prefix; Family family; uint16_t voltage; uint16_t wh; };
// Longer prefixes come first so that EP500P never matches EP500.
static const Model models[]={
  {"AC200PL",V1,0,2304},{"AC200L",V1,0,2048},{"AC200M",V1,71,2048},
  {"AC300",V1,77,0},{"AC500",V1,77,0},{"EP500P",V1,77,5100},{"EP500",V1,77,5100},
  {"EB3A",V1,77,268},
  {"AC180T",V2,1314,1152},{"AC180P",V2,1314,1440},{"AC180",V2,1314,1152},
  {"AC70P",V2,1314,864},{"AC70",V2,1314,768},{"AC60P",V2,1314,504},{"AC60",V2,1314,403},
  {"AC50B",V2,0,448},{"AC2A",V2,0,204},{"AC2P",V2,0,230},{"AP300",V2,0,0},
  {"EL100V2",V2,1314,1024},{"EL30V2",V2,1314,288},{"EL10",V2,0,0},
  {"PR100V2",V2,0,0},{"PR30V2",V2,0,0},{"Handsfree",V2,0,0},
  {"EP2000",Grid,1314,0},{"EP800",Grid,1314,0},{"EP760",Grid,1314,0},{"EP600",Grid,1314,0},
};
// A name is the model followed by the serial digits, e.g. AC1802330001234567.
inline const Model* findModel(const char *name) {
  if(!name) return nullptr;
  for(auto &m:models){
    // No libc: the host tests link without it.
    const char *p=m.prefix, *rest=name;
    while(*p && *p==*rest){ ++p; ++rest; }
    if(*p) continue;
    if(*rest==' ') ++rest; // "Handsfree 1"
    if(!*rest) return nullptr;
    for(const char *c=rest;*c;++c) if(*c<'0' || *c>'9') return nullptr;
    return &m;
  }
  return nullptr;
}

struct Range { uint16_t start, count; };
// The first range is required. Later ranges are best effort and may be refused.
inline size_t plan(const Model &m, Range *out) {
  size_t n=0;
  if(m.family==V1){
    out[n++]={10,40};
    if(m.voltage) out[n++]={70,21};
  }else if(m.family==V2){
    out[n++]={100,47};
    if(m.voltage) out[n++]={m.voltage,1};
    out[n++]={2011,2};
  }else if(m.family==Grid){
    out[n++]={100,4};
    out[n++]={1212,1};
    out[n++]={1313,2};
    out[n++]={1510,1};
  }
  return n;
}

inline void readCommand(Range r, uint8_t out[8]) {
  out[0]=1; out[1]=3; out[2]=r.start>>8; out[3]=r.start; out[4]=r.count>>8; out[5]=r.count;
  auto c=checksum(out,6);
  out[6]=c; out[7]=c>>8;
}

// Collects one reply that may be split across notifications.
struct Collector {
  uint8_t buf[2*62+5];
  size_t used=0, want=0;
  bool encrypted=false;
  enum Result { More, Done, Refused, Bad };
  void expect(uint16_t count){ used=0; want=2*count+5; }
  Result feed(const uint8_t *p, size_t n) {
    // Encrypted firmware opens with a key exchange that starts with "**".
    if(!used && n>=2 && p[0]=='*' && p[1]=='*'){ encrypted=true; return Bad; }
    for(size_t i=0;i<n;++i){
      if(!used && p[i]!=1) continue;
      if(used>=sizeof(buf)) return Bad;
      buf[used++]=p[i];
      if(used==2 && buf[1]!=3 && buf[1]!=0x83){ used=0; continue; }
      if(used==5 && buf[1]==0x83){
        auto c=checksum(buf,3);
        used=0;
        return buf[3]==uint8_t(c) && buf[4]==uint8_t(c>>8) ? Refused : Bad;
      }
      if(used==3 && buf[1]==3 && size_t(buf[2])+5!=want){ used=0; return Bad; }
      if(want && used==want){
        auto c=checksum(buf,want-2);
        bool ok=buf[want-2]==uint8_t(c) && buf[want-1]==uint8_t(c>>8);
        return ok ? Done : Bad;
      }
    }
    return More;
  }
  uint16_t reg(size_t i) const { return wordBE(buf+3+2*i); }
};

struct Reading {
  uint16_t soc10=none, input=none, output=none, acIn=none, dcIn=none, acOut=none, dcOut=none;
  uint16_t ac10=none, full=0, left=0;
  int8_t acOn=-1, charging=-1;
  int64_t ms=0;
};

// Some firmware reports volts, some tenths of a volt. Normalise to tenths.
inline uint16_t tenths(uint16_t v) {
  if(v==none) return none;
  if(v>=80 && v<=300) return v*10;
  return v<=3000 ? v : none;
}
inline uint16_t add(uint16_t a, uint16_t b) {
  return a==none || b==none ? none : (a+b>=none ? none-1 : a+b);
}

// Applies one completed reply to the reading under construction.
inline void apply(const Model &m, Range r, const Collector &c, Reading &out) {
  auto at=[&](uint16_t address)->uint16_t{
    return address>=r.start && address<r.start+r.count ? c.reg(address-r.start) : none;
  };
  if(m.family==V1 && r.start==10){
    auto soc=at(43);
    out.soc10=soc<=100 ? soc*10 : none;
    out.dcIn=at(36); out.acIn=at(37); out.acOut=at(38); out.dcOut=at(39);
    auto on=at(48);
    out.acOn=on<=1 ? on : -1;
  }else if(m.family==V2 && r.start==100){
    auto soc=at(102);
    out.soc10=soc<=100 ? soc*10 : none;
    out.dcOut=at(140); out.acOut=at(142); out.dcIn=at(144); out.acIn=at(146);
  }else if(m.family==Grid){
    if(r.start==100){ auto soc=at(102); out.soc10=soc<=100 ? soc*10 : none; }
    if(r.start==1212) out.dcIn=at(1212);
    if(r.start==1313) out.acIn=at(1313);
    if(r.start==1510){ out.acOut=at(1510); out.dcOut=0; }
  }
  if(m.voltage && at(m.voltage)!=none) out.ac10=tenths(at(m.voltage));
  if(m.family==V2 && r.start==2011){ auto on=at(2011); out.acOn=on<=1 ? on : -1; }
}

inline uint16_t minutes(float v) { return v>=65534 ? 65534 : v<1 ? 1 : uint16_t(v); }
// Totals and time estimates. Bluetti does not report runtime, so use rated capacity.
inline void finish(const Model &m, Reading &r) {
  r.input=add(r.acIn,r.dcIn);
  r.output=add(r.acOut,r.dcOut);
  r.full=r.left=0;
  r.charging=-1;
  if(r.input==none || r.output==none || r.soc10==none) return;
  int net=int(r.input)-int(r.output);
  r.charging=net>10;
  if(!m.wh) return;
  float stored=m.wh*r.soc10/1000.f, missing=m.wh-stored;
  // Allow for about 10% inverter and charger losses. On grid power the battery does not drain,
  // so show how long it would last at the current load if the grid went out.
  int drain=net<-10 ? -net : int(r.output);
  if(net>10 && r.soc10<1000) r.full=minutes(missing/(net*.9f)*60);
  else if(net<=10 && drain>10) r.left=minutes(stored*.9f/drain*60);
}
