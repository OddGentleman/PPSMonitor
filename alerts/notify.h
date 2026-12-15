#pragma once
#include <Arduino.h>
#include <WiFi.h>
#include <mbedtls/md.h>
#include "notify.local.h"

namespace notices {
struct Event { uint8_t kind,soc; int64_t observed; };
QueueHandle_t queue=nullptr;
std::atomic<uint32_t> accepted{0}, failed{0};
const IPAddress& tv=tvAddress;

bool readBytes(WiFiClient& socket,uint8_t* at,size_t count){
  auto start=millis();
  while(count && millis()-start<2400){
    int n=socket.read(at,count);
    if(n>0){ at+=n;count-=n; }
    else if(!socket.connected()) break;
    else delay(5);
  }
  return count==0;
}

enum class Result { Offline, Unknown, Accepted };
Result send(const Event& event){
  WiFiClient c;
  if(!c.connect(tv,9136,1200)) return Result::Offline;
  uint8_t msg[34],reply[34]={event.kind,event.soc},ack;
  if(!readBytes(c,msg,32)) return Result::Unknown;
  msg[32]=event.kind;
  msg[33]=event.soc;
  auto info=mbedtls_md_info_from_type(MBEDTLS_MD_SHA256);
  if(!info || mbedtls_md_hmac(info,noticeKey,sizeof(noticeKey),msg,sizeof(msg),reply+2))
    return Result::Unknown;
  if(c.write(reply,sizeof(reply))!=sizeof(reply)) return Result::Unknown;
  if(readBytes(c,&ack,1) && ack=='Y') return Result::Accepted;
  return Result::Unknown;
}

bool startIfAvailable(){
  // Only address the installed app. Never send a TV power command.
  WiFiClient client;
  if(!client.connect(tv,8001,1200)) return false;
  client.print("POST /api/v2/applications/FmAlert360.Notice HTTP/1.1\r\nHost: ");
  client.print(tv.toString());
  client.print(":8001\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
  uint8_t status[12];
  return readBytes(client,status,sizeof(status)) && !memcmp(status,"HTTP/1.",7) && status[9]=='2';
}

void worker(void*){
  Event event;
  for(;;){
    if(xQueueReceive(queue,&event,portMAX_DELAY)!=pdTRUE) continue;
    if(esp_timer_get_time()/1000-event.observed>15000 || !WiFi.isConnected()){
      ++failed;continue;
    }
    auto result=send(event);
    // Never retry a notification that may already have been displayed.
    if(result==Result::Offline && startIfAvailable()){
      for(int i=0;i<4 && result==Result::Offline && uxQueueMessagesWaiting(queue)==0;i++){
        delay(1250);
        if(esp_timer_get_time()/1000-event.observed>15000) break;
        result=send(event);
      }
    }
    if(result==Result::Accepted) ++accepted;
    else ++failed;
  }
}

bool start(){
  queue=xQueueCreate(1,sizeof(Event));
  return queue && xTaskCreate(worker,"alert",5120,nullptr,1,nullptr)==pdPASS;
}
void submit(int kind,int percent,int64_t now){
  Event e={uint8_t(kind),uint8_t(percent),now};
  if(queue) xQueueOverwrite(queue,&e);
}
}
