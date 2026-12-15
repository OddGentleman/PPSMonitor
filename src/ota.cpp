#include <Arduino.h>
#include <WiFi.h>
#include <esp_ota_ops.h>
#include <esp_system.h>
#include <mbedtls/ecdsa.h>
#include <mbedtls/sha256.h>
#include <atomic>
#include "ota.h"
#include "ota_key.h"

#ifndef CONFIG_BOOTLOADER_APP_ROLLBACK_ENABLE
#error "This firmware requires OTA rollback support"
#endif

// Override Arduino's weak hook so a new image must get through setup and online first.
extern "C" bool verifyRollbackLater(){ return true; }

namespace {
WiFiServer server(3232,1);
std::atomic<bool> ready{false}, pending{false};
uint8_t chunk[2048];
std::atomic<uint32_t> received{0};
uint32_t sinceOnline=0;

bool readExact(WiFiClient& c,uint8_t* dst,size_t count,uint32_t start,uint32_t budget){
  uint32_t last=millis();
  while(count){
    if(millis()-start>=budget || millis()-last>30000) return false;
    int n=c.read(dst,count);
    if(n>0){
      dst+=n;
      count-=n;
      last=millis();
    }else if(!c.connected()) return false;
    else delay(2);
  }
  return true;
}

bool authorize(WiFiClient& c,uint8_t* meta){
  // Signed message: protocol tag | STA MAC | fresh challenge | big-endian length | SHA-256.
  uint8_t msg[80]={'F','M','O','T','A','1'}, hash[32];
  if(!WiFi.macAddress(msg+6)) return false;
  esp_fill_random(msg+12,32);
  if(c.write(msg,44)!=44 || !readExact(c,meta,109,millis(),3500)) return false;
  if(meta[36]<8 || meta[36]>72) return false;
  memcpy(msg+44,meta,36);
  if(mbedtls_sha256_ret(msg,sizeof(msg),hash,0)) return false;
  mbedtls_ecdsa_context ctx;
  mbedtls_ecdsa_init(&ctx);
  bool ok=mbedtls_ecp_group_load(&ctx.grp,MBEDTLS_ECP_DP_SECP256R1)==0 &&
          mbedtls_ecp_point_read_binary(&ctx.grp,&ctx.Q,otaPublicKey,sizeof(otaPublicKey))==0 &&
          mbedtls_ecdsa_read_signature(&ctx,hash,32,meta+37,meta[36])==0;
  mbedtls_ecdsa_free(&ctx);
  return ok;
}

bool install(WiFiClient& c){
  uint8_t meta[109];
  if(pending || !authorize(c,meta)) return false;
  const esp_partition_t* target=esp_ota_get_next_update_partition(nullptr);
  size_t size=uint32_t(meta[0])<<24 | uint32_t(meta[1])<<16 | uint32_t(meta[2])<<8 | meta[3];
  if(!target || target==esp_ota_get_running_partition() || size<4096 || size>target->size) return false;
  esp_ota_handle_t handle;
  if(esp_ota_begin(target,OTA_WITH_SEQUENTIAL_WRITES,&handle)!=ESP_OK) return false;
  received=0;
  const uint32_t start=millis();
  bool ok=c.write(uint8_t('R'))==1;
  for(size_t off=0;ok && off<size;off+=sizeof(chunk)){
    size_t n=std::min(sizeof(chunk),size-off);
    ok=readExact(c,chunk,n,start,300000) && esp_ota_write(handle,chunk,n)==ESP_OK;
    if(ok) received=off+n;
  }
  if(!ok){
    Serial.printf("OTA interrupted at %u bytes\n",unsigned(received.load()));
    esp_ota_abort(handle);
    return false;
  }
  if(esp_ota_end(handle)!=ESP_OK) return false;
  // Read back the inactive partition. Select it only after the signed digest matches.
  uint8_t digest[32];
  mbedtls_sha256_context sha;
  mbedtls_sha256_init(&sha);
  ok=mbedtls_sha256_starts_ret(&sha,0)==0;
  for(size_t off=0;ok && off<size;off+=sizeof(chunk)){
    size_t n=std::min(sizeof(chunk),size-off);
    ok=esp_partition_read(target,off,chunk,n)==ESP_OK && mbedtls_sha256_update_ret(&sha,chunk,n)==0;
  }
  ok=ok && mbedtls_sha256_finish_ret(&sha,digest)==0 && memcmp(meta+4,digest,32)==0;
  mbedtls_sha256_free(&sha);
  return ok && esp_ota_set_boot_partition(target)==ESP_OK;
}

void listenOta(void*){
  for(;;){
    if(WiFi.isConnected()){
      if(!server) server.begin();
      ready=bool(server);
      auto c=server.available();
      if(c){
        bool accepted=install(c);
        c.write(uint8_t(accepted?'Y':'N'));
        delay(100);
        c.stop();
        if(accepted){
          Serial.println("OTA image verified. Restarting");
          delay(500);
          ESP.restart();
        }
      }
    }else ready=false;
    delay(60);
  }
}
}

void startOta(bool monitorStarted){
  esp_ota_img_states_t state;
  pending=esp_ota_get_state_partition(esp_ota_get_running_partition(),&state)==ESP_OK &&
          state==ESP_OTA_IMG_PENDING_VERIFY;
  // A powered-off station is fine. A monitor task that failed to start is not.
  if(!monitorStarted && pending){
    esp_ota_mark_app_invalid_rollback_and_reboot();
    ESP.restart();
  }
  if(xTaskCreate(listenOta,"ota",10240,nullptr,1,nullptr)!=pdPASS)
    Serial.println("OTA task failed");
}

void checkBoot(){
  if(!pending) return;
  if(!ready || !WiFi.isConnected()) sinceOnline=0;
  else if(!sinceOnline) sinceOnline=millis();
  else if(millis()-sinceOnline>=12000 && esp_ota_mark_app_valid_cancel_rollback()==ESP_OK){
    pending=false;
    Serial.println("OTA boot confirmed");
    return;
  }
  if(millis()>90000) esp_ota_mark_app_invalid_rollback_and_reboot();
}

String otaDiagnostics(){
  String s=",\"slot\":\"";
  s+=esp_ota_get_running_partition()->label;
  s+="\",\"pending\":";
  s+=pending?"true":"false";
  s+=",\"ota_ready\":";
  s+=ready?"true":"false";
  s+=",\"ota_bytes\":"+String(received.load());
  s+=",\"elf_sha256\":\"";
  const char hex[]="0123456789abcdef";
  for(uint8_t b:esp_ota_get_app_description()->app_elf_sha256){
    s+=hex[b>>4];s+=hex[b&15];
  }
  return s+"\"";
}
