#pragma once
#include <stdint.h>
#include <stddef.h>

// BrightEMS places the high byte first, including in the CRC field.
inline uint16_t checksum(const uint8_t *p, size_t n) {
  uint16_t c = 65535;
  while(n--) {
    c ^= *p++;
    for(int bit=0; bit<8; ++bit) c = (c>>1) ^ ((c&1) ? 0xa001 : 0);
  }
  return c;
}
inline uint16_t wordBE(const uint8_t *p) { return (p[0]<<8) | p[1]; }

struct Reading {
  uint16_t soc10, input, output, gridWatts, dcWatts, flags, full, left;
  int64_t ms;
  uint16_t ac10;
};
struct Decoder {
  uint8_t buf[168];
  size_t used = 0;
  int64_t last = 0;
  bool feed(uint8_t b, int64_t now, Reading &out) {
    if(now-last>1500) used=0;
    last=now;
    static const uint8_t header[]={17,4,0,0,0,80};
    if(used<6 && b!=header[used]) used=0;
    if(!used && b!=17) return false;
    buf[used++]=b;
    if(used!=sizeof(buf)) return false;
    used=0;
    auto reg=[&](int i){ return wordBE(buf+6+2*i); };
    if(checksum(buf,166)!=wordBE(buf+166) || reg(56)>1000 ||
       reg(6)==65535 || reg(39)==65535) return false;
    out={reg(56),reg(6),reg(39),reg(3),reg(4),reg(41),reg(58),reg(59),now,reg(21)};
    return true;
  }
};
