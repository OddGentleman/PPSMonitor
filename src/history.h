#pragma once
#include <stdint.h>

// Fixed RAM only. Index by monotonic board minutes, never by network time.
// One extra bucket covers the partial minute at the left edge of a 24h window.
struct PowerHistory {
  static constexpr uint32_t minutes=24*60;
  static constexpr uint32_t capacity=minutes+1;
  static constexpr uint32_t missing=0xffffffffu;
  uint32_t bins[capacity];
  uint32_t last=0;
  PowerHistory(){ clear(); }
  void clear(){ last=0; for(auto &v:bins) v=missing; }
  static uint32_t minute(int64_t ms){return uint32_t(ms/60000);}
  static uint32_t start(uint32_t end){return end>minutes?end-minutes:0;}
  void record(int64_t ms,uint16_t w){
    if(ms<0 || w==65535) return;
    auto m=minute(ms);
    if(m<last) return;
    // A long outage never resurrects old readings on wrap.
    if(m-last>=capacity){
      for(auto &v:bins) v=missing;
    }else{
      for(uint32_t n=last;n<m;n++) bins[(n+1)%capacity]=missing;
    }
    last=m;
    auto &v=bins[m%capacity];
    if(v==missing || w>watts(v)) v=(uint32_t(w)<<16)|uint32_t(ms%60000);
  }
  uint32_t get(uint32_t m) const {
    return m>last || last-m>=capacity ? missing : bins[m%capacity];
  }
  static uint16_t watts(uint32_t v){return uint16_t(v>>16);}
  static uint16_t offset(uint32_t v){return uint16_t(v);}
};
