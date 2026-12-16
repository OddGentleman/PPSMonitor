#include "../src/history.h"
#define CHECK(x) do{if(!(x))return __LINE__;}while(0)
static PowerHistory p;
extern "C" __declspec(dllexport) int testHistory(){
  p.clear(); // The freestanding test DLL has no C++ startup code.
  CHECK(sizeof(p)<=5800);
  CHECK(p.get(0)==p.missing);
  for(int i=0;i<86400;i++){
    if(i/60==82)continue;
    p.record(int64_t(i)*1000+567,i==173?1960:0);
  }
  CHECK(p.watts(p.get(2))==1960 && p.offset(p.get(2))==53567);
  CHECK(p.watts(p.get(1))==0 && p.get(82)==p.missing);
  CHECK(p.get(1440)==p.missing && p.get(0)!=p.missing);
  p.record(86400000LL,128);
  CHECK(p.get(0)!=p.missing && p.watts(p.get(1440))==128);
  p.record(86400000LL+60000,65535);
  CHECK(p.get(1441)==p.missing);
  p.record(86460000LL,500);
  CHECK(p.get(0)==p.missing && p.get(1)!=p.missing);
  p.record(86460000LL+59999,500);
  CHECK(p.offset(p.get(1441))==0);
  p.record(86460000LL+59999,510);
  CHECK(p.offset(p.get(1441))==59999);
  p.record(1443*60000LL,64);
  CHECK(p.get(1442)==p.missing && p.get(2)==p.missing);
  p.record(5000000000LL,6500);
  CHECK(p.get(1443)==p.missing && p.watts(p.get(83333))==6500);
  CHECK(p.start(83333)==81893 && p.start(2)==0);
  return 0;
}
