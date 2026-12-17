#pragma once
#include <stdint.h>

// Read only. Loss of a BLE link cannot be used as a mains state.
// ac10 is the station's AC input voltage in tenths of a volt, 65535 when the model has none.
// Without a voltage register, input power can only confirm that the grid is present.
inline int gridState(uint16_t ac10,uint16_t acWatts) {
  if(ac10>=1000 && ac10<=3000) return 1;
  if(ac10==65535) return acWatts>0 && acWatts!=65535 ? 1 : -1;
  if(ac10<=32 && acWatts==0) return 0;
  return -1;
}
struct GridFilter {
  int stable=-1, candidate=-1;
  int64_t started=0, last=0;
  void clear(){ stable=candidate=-1; started=last=0; }
  // Only changes after two readings separated by at least 2 s are events.
  // A long data gap starts a new baseline, even if the voltage changed.
  int update(int value,int64_t now){
    if(last && now-last>25000) clear();
    if(value<0){ candidate=-1; return 0; }
    last=now;
    if(candidate!=value){candidate=value;started=now;return 0;}
    if(now-started<2000 || stable==value) return 0;
    int previous=stable;stable=value;
    return previous<0 ? 0 : (stable ? 3 : 2);
  }
};
