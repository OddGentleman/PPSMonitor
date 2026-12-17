#include "../alerts/grid.h"
#define CHECK(cond) do { if(!(cond)) return __LINE__; } while(0)
extern "C" __declspec(dllexport) int testGrid(){
  CHECK(gridState(2319,0)==1);
  CHECK(gridState(0,0)==0);
  CHECK(gridState(0,500)<0 && gridState(650,0)<0);
  // Models without a voltage register: input power confirms the grid but never an outage.
  CHECK(gridState(65535,300)==1 && gridState(65535,0)<0 && gridState(65535,65535)<0);
  GridFilter g;
  CHECK(!g.update(1,1000) && !g.update(1,4000) && g.stable==1);
  CHECK(!g.update(0,5000) && !g.update(1,6000));
  CHECK(!g.update(0,7000) && !g.update(0,8000) && g.update(0,9000)==2);
  CHECK(!g.update(0,19000));
  CHECK(!g.update(1,29000) && !g.update(-1,39000) && !g.update(1,49000));
  CHECK(g.update(1,59000)==3 && !g.update(1,69000));
  CHECK(!g.update(0,99000) && !g.update(0,109000) && g.stable==0);
  g.clear();
  CHECK(!g.update(1,120000) && !g.update(1,130000) && g.stable==1);
  return 0;
}
