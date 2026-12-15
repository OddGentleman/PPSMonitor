#pragma once
#include <stdint.h>

// All times are monotonic milliseconds from esp_timer_get_time().
// Only /status extends the live window. The launcher gets one bounded request.
struct PollDemand {
  int64_t liveUntil=0, shotUntil=0, minimumSample=0;
  bool live(int64_t now) const { return now<liveUntil; }
  bool pending(int64_t now) const { return now<shotUntil; }
  void watch(int64_t now, int64_t sampleMs) {
    if(!live(now) && (!sampleMs || now-sampleMs>=1000)) minimumSample=now;
    liveUntil=now+10000;
    shotUntil=0;
  }
  void preview(int64_t now,int64_t sampleMs) {
    if(!live(now) && (!sampleMs || now-sampleMs>=1000)){
      shotUntil=now+2000;
      minimumSample=now;
    }
  }
  bool valid(int64_t now,int64_t sampleMs) const {
    return sampleMs>0 && sampleMs>=minimumSample && now>=sampleMs && now-sampleMs<15000;
  }
  bool take(int64_t now) {
    if(!live(now) && !pending(now)) return false;
    shotUntil=0;
    return true;
  }
};
