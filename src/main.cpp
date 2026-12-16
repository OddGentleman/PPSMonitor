#include <Arduino.h>
#include <WiFi.h>
#include <WebServer.h>
#include <Preferences.h>
#include <NimBLEDevice.h>
#include <atomic>
#include "protocol.h"
#include "demand.h"
#include "page.h"
#include "icon.h"
#include "ota.h"
#ifdef FM_ALERTS
#include "grid.h"
#include "notify.h"
GridFilter gridFilter;
#include "history.h"
PowerHistory powerHistory;
#define FM_VERSION "0.8.0"
#else
#define FM_VERSION "0.6.1"
#endif

Preferences prefs;
WebServer web(80);
NimBLEClient *client;
NimBLERemoteCharacteristic *tx;
String peer, ssid, pass;
uint8_t addrType;
Reading sample{};
Decoder decoder;
PollDemand demand;
// Sampling rate changes via USB are temporary. They never write to NVS.
std::atomic<uint32_t> periodMs{1000}, requests{0}, frames{0}, drops{0};
std::atomic<uint32_t> failedConnects{0};
std::atomic<int> signalDbm{0};
portMUX_TYPE guard=portMUX_INITIALIZER_UNLOCKED;
int64_t clockMs(){return esp_timer_get_time()/1000;}
Reading snapshot(uint32_t* id=nullptr,bool onlyCurrent=false){
  portENTER_CRITICAL(&guard);
  auto r=sample;
  if(onlyCurrent && r.ms<demand.minimumSample) r={};
  if(id) *id=frames.load();
  portEXIT_CRITICAL(&guard);
  return r;
}
PollDemand demandSnapshot(){
  portENTER_CRITICAL(&guard);
  auto d=demand;
  portEXIT_CRITICAL(&guard);
  return d;
}
void requestReading(bool watch){
  auto now=clockMs();
  portENTER_CRITICAL(&guard);
  bool live=demand.live(now);
  if(watch) demand.watch(now,sample.ms);
  else demand.preview(now,sample.ms);
  bool wait=!demand.valid(now,sample.ms) && (!live || !watch);
  portEXIT_CRITICAL(&guard);
  // Wait only for a cold start, outside the lock. BLE runs on its own task.
  if(wait){
    auto deadline=now+(watch?1400:2000);
    while(clockMs()<deadline && !snapshot(nullptr,true).ms) delay(10);
  }
}
void receiveData(NimBLERemoteCharacteristic*,uint8_t* data,size_t len,bool){
  Reading r;
  auto now=clockMs();
  for(size_t i=0;i<len;++i) if(decoder.feed(data[i],now,r)){
    portENTER_CRITICAL(&guard);
    sample=r;
#ifdef FM_ALERTS
    powerHistory.record(r.ms,r.output);
    int event=gridFilter.update(gridState(r.ac10,r.gridWatts,r.flags),now);
#endif
    auto id=++frames;
    portEXIT_CRITICAL(&guard);
#ifdef FM_ALERTS
    if(event) notices::submit(event,(r.soc10+5)/10,now);
#endif
    Serial.printf("FRAME %lu at %llu ms req=%lu rssi=%d\n",(unsigned long)id,
      (unsigned long long)now,(unsigned long)requests.load(),signalDbm.load());
  }
}
struct LinkEvents : NimBLEClientCallbacks {
  void onDisconnect(NimBLEClient*,int reason) override {
    // Synchronous NimBLE also invokes this callback on unsuccessful connections.
    portENTER_CRITICAL(&guard);
    bool hadData=sample.ms!=0;
    sample={};
#ifdef FM_ALERTS
    gridFilter.clear();
#endif
    portEXIT_CRITICAL(&guard);
    decoder.used=0;
    signalDbm=0;
    if(hadData){
      ++drops;
      Serial.printf("BLE disconnected rc=%d\n",reason);
    }
  }
} linkEvents;
#ifdef FM_ALERTS
String boardTime(int64_t ms){
  char text[24];
  snprintf(text,sizeof(text),"%lld",(long long)ms);
  return String(text);
}
// Stream small chunks. Never build a full day's JSON on the ESP heap.
// Subsequent BLE reads cannot modify the sampled end bucket in this response.
void servePowerHistory(){
  portENTER_CRITICAL(&guard);
  auto now=clockMs();
  auto end=PowerHistory::minute(now);
  auto newest=powerHistory.get(end);
  portEXIT_CRITICAL(&guard);
  auto first=PowerHistory::start(end);
  web.sendHeader("Cache-Control","no-store");
  web.setContentLength(CONTENT_LENGTH_UNKNOWN);
  web.send(200,"application/json","");
  String part;
  part.reserve(1050);
  part="{\"uptime_ms\":"+boardTime(now)+",\"first_minute\":"+String(first)+",\"peaks\":[";
  for(auto m=first;m<=end;++m){
    portENTER_CRITICAL(&guard);
    auto v=m==end?newest:powerHistory.get(m);
    portEXIT_CRITICAL(&guard);
    if(m!=first) part+=',';
    if(v==PowerHistory::missing) part+="null";
    else{
      part+='[';
      part+=String(PowerHistory::watts(v));
      part+=',';
      part+=String(PowerHistory::offset(v));
      part+=']';
    }
    if(part.length()>=1000){
      web.sendContent(part);
      part="";
    }
  }
  part+="]}";
  web.sendContent(part);
  web.sendContent("");
}
#endif
String flag(int v){return v<0?"null":(v?"true":"false");}
#ifdef FM_ALERTS
String gridInfo(){
  portENTER_CRITICAL(&guard);
  auto r=sample;
  int stable=gridFilter.stable;
  portEXIT_CRITICAL(&guard);
  bool recent=r.ms && clockMs()-r.ms<15000;
  bool valid=recent && gridState(r.ac10,r.gridWatts,r.flags)==stable;
  String info=",\"grid_present\":"+flag(valid?stable:-1);
  info+=",\"ac_raw\":"+(recent?String(r.ac10):String("null"));
  info+=",\"ac_flags\":"+(recent?String(r.flags):String("null"));
  info+=",\"ac_watts\":"+(recent?String(r.gridWatts):String("null"));
  info+=",\"idle_poll_ms\":1000,\"alerts_accepted\":"+String(notices::accepted.load());
  return info+",\"alerts_failed\":"+String(notices::failed.load());
}
#endif
String number(int v){return v<0 || v>=65535?"null":String(v);}
String status(){
  uint32_t id;
  auto r=snapshot(&id,true);
  auto d=demandSnapshot();
  bool link=client && client->isConnected();
  int64_t ageMs=r.ms?clockMs()-r.ms:-1;
  int64_t age=ageMs<0?-1:ageMs/1000;
  bool ok=link && age>=0 && age<15;
  bool flags=ok && r.flags!=65535;
  String s;
  s.reserve(720);
  s="{\"connected\":"+flag(link)+",\"stale\":"+flag(!ok);
  s+=",\"last_update_seconds\":"+(age<0?String("null"):String((uint32_t)age));
  s+=",\"sample_id\":"+String(id);
#ifdef FM_ALERTS
  s+=",\"uptime_ms\":"+boardTime(clockMs());
#endif
  s+=",\"age_ms\":"+(ageMs<0?String("null"):String((uint32_t)ageMs));
  s+=",\"poll_ms\":"+String(periodMs.load());
  s+=",\"live_polling\":"+flag(d.live(clockMs()));
  s+=",\"ble_requests\":"+String(requests.load());
  s+=",\"ble_disconnects\":"+String(drops.load());
  s+=",\"ble_setup_failures\":"+String(failedConnects.load());
  s+=",\"wifi_rssi\":"+(WiFi.isConnected()?String(WiFi.RSSI()):String("null"));
  int dbm=signalDbm.load();
  s+=",\"ble_rssi\":"+(link && dbm<0?String(dbm):String("null"));
  s+=",\"battery\":"+(ok?String(r.soc10/10.f,1):String("null"));
  s+=",\"input_watts\":"+number(ok?r.input:-1);
  s+=",\"output_watts\":"+number(ok?r.output:-1);
  s+=",\"ac_input_watts\":"+number(ok?r.gridWatts:-1);
  s+=",\"dc_input_watts\":"+number(ok?r.dcWatts:-1);
  s+=",\"remaining_minutes\":"+number(ok&&r.left?r.left:-1);
  s+=",\"time_to_full_minutes\":"+number(ok&&r.full?r.full:-1);
  s+=",\"charging\":"+flag(flags?int((r.flags&0xa050)!=0):-1);
  s+=",\"ac_enabled\":"+flag(flags?int((r.flags&2048)!=0):-1);
#ifdef FM_ALERTS
  return s+gridInfo()+"}";
#else
  return s+",\"grid_present\":null}";
#endif
}
uint32_t feeds=0, icons=0, reads=0;
IPAddress feedIP, iconIP, readIP;
void preview(){
  ++feeds;feedIP=web.client().remoteIP();
  requestReading(false);
  auto r=snapshot(nullptr,true);
  bool ok=client && client->isConnected() && r.ms && clockMs()-r.ms<15000;
  String title=ok?String(r.soc10/10.f,1)+"% · "+String(r.output)+" Вт":String("Немає свіжих даних");
  String json=R"({"sections":[{"title":"FOSSiBOT F3600 Pro","title_display_mode":"AlwaysOn","subtitle_display_mode":"AlwaysOn","tiles":[{"title":")";
  json+=title;
  json+=R"(","subtitle":"Знімок · OK","image_url":"http://)";
  json+=WiFi.localIP().toString();
  json+=R"(/tile.png","image_ratio":"1by1","action_data":"{\"view\":\"status\"}","is_playable":false}]}]})";
  web.sendHeader("Cache-Control","no-store");
  web.send(200,"application/json",json);
}
void scan(){
  auto scanner=NimBLEDevice::getScan();
  scanner->setActiveScan(true);
  auto results=scanner->getResults(6000);
  int n=0;
  for(int i=0;i<results.getCount();++i){
    auto d=results.getDevice(i);
    String name=d->getName().c_str(), key=name;
    key.toUpperCase();
    bool svc=d->isAdvertisingService(NimBLEUUID((uint16_t)0xa002));
    if(!svc && key.indexOf("FOSS")<0 && key.indexOf("POWER")<0 &&
       key.indexOf("3600")<0 && key.indexOf("BRIGHT")<0) continue;
    name.replace("\r"," "); name.replace("\n"," ");
    Serial.printf("BLE %s %u %d A002=%d %s\n",d->getAddress().toString().c_str(),
       d->getAddress().getType(),d->getRSSI(),svc,name.c_str());
    ++n;
  }
  Serial.printf("SCAN total=%d candidates=%d\n",results.getCount(),n);
  scanner->clearResults();
}
bool bleFail(const char* step){
  Serial.printf("BLE %s failed rc=%d\n",step,client->getLastError());
  return false;
}
bool connectPeer(){
  NimBLEAddress address(std::string(peer.c_str()),addrType);
  Serial.printf("BLE connect %s type=%u\n",address.toString().c_str(),addrType);
  if(!client->connect(address)) return bleFail("connect");
  delay(350);
  Serial.printf("BLE mtu=%u services=%u\n", client->getMTU(), unsigned(client->getServices(true).size()));
  auto svc=client->getService(NimBLEUUID((uint16_t)0xa002));
  if(!svc) return bleFail("A002");
  svc->getCharacteristics(true);
  tx=svc->getCharacteristic(NimBLEUUID((uint16_t)0xc304));
  auto rx=svc->getCharacteristic(NimBLEUUID((uint16_t)0xc305));
  if(!tx || !rx || !rx->canNotify()) return bleFail("characteristics");
  if(!rx->subscribe(true,receiveData,true)) return bleFail("subscribe");
  delay(300);
  return true;
}
void bleLoop(void*){
  for(;;){
    if(!peer.length()){scan();delay(3500);continue;}
    if(connectPeer()){
      Serial.println("BLE connected");
      uint8_t readOnly[]={17,4,0,0,0,80,0,0};
      auto crc=checksum(readOnly,6);
      readOnly[6]=crc>>8; readOnly[7]=crc;
      int64_t nextPoll=0, nextSignal=0, lastSent=0, activeSince=0;
#ifdef FM_ALERTS
      const int64_t connectedAt=clockMs();
#endif
      while(client->isConnected()){
        auto now=clockMs();
        auto d=demandSnapshot();
#ifdef FM_ALERTS
        // Maintain history even with the TV closed. nextPoll still limits BLE reads.
        bool background=true;
        if(background && lastSent && now-std::max(snapshot().ms,connectedAt)>35000 && !d.live(now)) break;
#else
        bool background=false;
#endif
        if(!d.live(now)){
          activeSince=0;
          if(!d.pending(now) && !background){
            delay(40);
            continue;
          }
        }else if(!activeSince){
          activeSince=now;
        }
        auto last=snapshot().ms;
        if(activeSince && now-(last>activeSince?last:activeSince)>20000) break;
        if(now<nextPoll){delay(10);continue;}
        // Leave time for delayed or fragmented replies. Do not burst after a stall.
        if(lastSent && last<lastSent && now-lastSent<1800){
          delay(30);
          continue;
        }
        if(now>=nextSignal){
          signalDbm=client->getRssi();
          nextSignal=now+10000;
        }
        lastSent=clockMs();
        portENTER_CRITICAL(&guard);
        bool send=demand.take(lastSent) || background;
        portEXIT_CRITICAL(&guard);
        if(!send){lastSent=0;continue;}
        ++requests;
        if(!tx->writeValue(readOnly,sizeof(readOnly),!tx->canWriteNoResponse())){
          bleFail("read");break;
        }
        auto period=periodMs.load();
        nextPoll+=period;
        if(nextPoll<lastSent+period-50) nextPoll=lastSent+period;
      }
    }else ++failedConnects;
    if(client->isConnected()) client->disconnect();
    Serial.println("BLE retry");
    delay(2200+esp_random()%1800);
  }
}
void wifi(){
  if(!ssid.length()) return;
  WiFi.begin(ssid.c_str(),pass.c_str());
}
void command(String line){
#ifdef FM_ALERTS
  if(line=="alert test"){
    notices::submit(1,0,clockMs());
    Serial.println("Test alert queued");
    return;
  }
#endif
  if(line=="poll 1" || line=="poll 5"){
    periodMs=line=="poll 1"?1000:5000;
    Serial.printf("Polling %lu ms until restart\n",(unsigned long)periodMs.load());
    return;
  }
  if(line=="status") Serial.println(status());
  if(line=="ip") {
    Serial.println(WiFi.localIP());
    Serial.printf("HTTP feed=%lu(%s) image=%lu(%s) status=%lu(%s)\n",feeds,feedIP.toString().c_str(),
      icons,iconIP.toString().c_str(),reads,readIP.toString().c_str());
  }
  if(line=="unbind"){prefs.remove("peer");ESP.restart();}
  if(line.startsWith("bind ")&&line.length()==24&&line[22]==' '&&(line[23]=='0'||line[23]=='1')){
    for(int i=0;i<17;++i) if(i%3==2?line[i+5]!=':':!isxdigit(line[i+5])) return;
    prefs.putUChar("type",line[23]-'0');
    prefs.putString("peer",line.substring(5,22));
    ESP.restart();
  }
  if(line.startsWith("wifi ")){
    int pos=line.indexOf('\t',5);
    if(pos<6 || pos>37 || line.length()-pos-1>63) return;
    prefs.putString("net",line.substring(5));
    Serial.println("WiFi saved");
    Serial.flush();
    ESP.restart();
  }
}
void setup(){
  Serial.begin(115200);
  Serial.setTimeout(500);
  delay(400);
  Serial.println("\nFossibotMonitor " FM_VERSION " | read-only | ESP32");
  prefs.begin("monitor",false);
  if(prefs.isKey("peer"))peer=prefs.getString("peer","");
  addrType=prefs.getUChar("type",0);
  String net=prefs.isKey("net")?prefs.getString("net",""):String("");
  int pos=net.indexOf('\t');
  if(pos>0){ssid=net.substring(0,pos);pass=net.substring(pos+1);}
  WiFi.persistent(false);
  if(ssid.length()){
    WiFi.mode(WIFI_STA);WiFi.setAutoReconnect(true);wifi();
    web.on("/",HTTP_GET,[]{web.send_P(200,"text/html; charset=utf-8",page);});
    web.on("/preview.json",HTTP_GET,preview);
    web.on("/hub.json",HTTP_GET,preview);
    auto serveIcon=[](){
      ++icons;iconIP=web.client().remoteIP();
      web.send_P(200,"image/png",(const char*)icon,sizeof(icon));
    };
    web.on("/icon.png",HTTP_GET,serveIcon);
    web.on("/tile.png",HTTP_GET,serveIcon);
    web.on("/diagnostics",HTTP_GET,[]{
      // A passive check must not wake the station or extend the viewing window.
      auto d=demandSnapshot();
      auto now=clockMs();
      String s;
      s.reserve(480);
      s="{\"firmware\":\"" FM_VERSION "\"";
      s+=otaDiagnostics();
#ifdef FM_ALERTS
      s+=gridInfo();
#endif
      s+=",\"uptime_s\":"+String(uint32_t(now/1000));
      s+=",\"live_polling\":"+flag(d.live(now));
      s+=",\"remaining_ms\":"+String(d.live(now)?uint32_t(d.liveUntil-now):0u);
      s+=",\"connected\":"+flag(client && client->isConnected());
      s+=",\"ble_requests\":"+String(requests.load());
      s+=",\"sample_id\":"+String(frames.load());
      s+=",\"ble_disconnects\":"+String(drops.load());
      s+=",\"ble_setup_failures\":"+String(failedConnects.load());
      s+=",\"status_requests\":"+String(reads)+",\"preview_requests\":"+String(feeds)+"}";
      web.sendHeader("Cache-Control","no-store");
      web.send(200,"application/json",s);
    });
#ifdef FM_ALERTS
    web.on("/power-history",HTTP_GET,servePowerHistory);
#endif
    web.on("/status",HTTP_GET,[]{
      ++reads;readIP=web.client().remoteIP();
      requestReading(true);
      web.sendHeader("Cache-Control","no-store");
      web.send(200,"application/json",status());
    });
    web.begin();
  }
  NimBLEDevice::init("");
  NimBLEDevice::setPower(9);
  NimBLEDevice::setMTU(247);
  client=NimBLEDevice::createClient();
  client->setClientCallbacks(&linkEvents,false);
  client->setConnectionParams(24,40,0,600);
  client->setConnectTimeout(7000);
#ifdef FM_ALERTS
  bool notificationsStarted=notices::start();
#else
  bool notificationsStarted=true;
#endif
  bool monitorStarted=xTaskCreate(bleLoop,"monitor",8192,nullptr,1,nullptr)==pdPASS && notificationsStarted;
  startOta(monitorStarted);
}
void loop(){
  checkBoot();
  static uint32_t retry=0, logAt=0;
  static bool online=false;
  if(Serial.available()){
    String line=Serial.readStringUntil('\n');
    if(line.endsWith("\r"))line.remove(line.length()-1);
    command(line);
  }
  if(ssid.length()&&WiFi.isConnected()){
    if(!online){Serial.print("HTTP ");Serial.println(WiFi.localIP());online=true;}
    web.handleClient();
  }else if(ssid.length()){
    online=false;
    if(millis()-retry>=30000){retry=millis();wifi();}
  }
  if(peer.length() && millis()-logAt>=5000){logAt=millis();Serial.println(status());}
  delay(5);
}
