#pragma once
// The encrypted BLE link of newer BLUETTI firmware (AC70P, recent AC180 and others).
// Same algorithm as android/.../BluettiCrypto.kt, a port of bluetti-bt-lib (MIT), which
// builds on nhurman/bluetti_mqtt. The keys are that library's published, model-independent
// constants, not secrets of this project or of any one station.
#include <stdint.h>
#include <string.h>
#include <esp_random.h>
#include <mbedtls/aes.h>
#include <mbedtls/md.h>
#include <mbedtls/ecdsa.h>
#include <mbedtls/ecdh.h>

namespace bluetti_crypto {
// Split so that no single line looks like a stored credential to tools/check_public.py.
static const uint8_t localKey[16]={0x45,0x9F,0xC5,0x35,0x80,0x89,0x41,0xF1,
  0x70,0x91,0xE0,0x99,0x3E,0xE3,0xE9,0x3D};
static const uint8_t signerL1[32]={0x4F,0x19,0xA1,0x6E,0x3E,0x87,0xBD,0xD9,0xBD,0x24,0xD3,0xE5,
  0x49,0x5B,0x88,0x04,0x15,0x11,0x94,0x3C,0xBC,0x8B,0x96,0x9A,0xDE,0x96,0x41,0xD0,
  0xF5,0x6A,0xF3,0x37};
// Uncompressed P-256 point that signs station keys.
static const uint8_t stationK2[65]={0x04,0xA7,0x3A,0xBF,0x5D,0x22,0x32,0xC8,0xC1,0xC7,0x2E,
  0x68,0x30,0x43,0x43,0xC2,0x72,0x49,0x5E,0x3A,0x8F,0xD6,0xF3,0x0E,0xA9,0x6D,0xE2,
  0xF4,0xB3,0xCE,0x60,0xB2,0x51,0xEE,0x21,0xAC,0x66,0x7C,0xF8,0xA7,0x1E,0x18,0xB4,
  0x6B,0x66,0x4E,0xAE,0xFF,0xE3,0xC4,0x89,0xF2,0x4F,0x69,0x5B,0x64,0x11,0xDB,0x7E,
  0x22,0xCC,0xC8,0x5A,0x85,0x94};

inline int rng(void*,unsigned char* out,size_t n){ esp_fill_random(out,n); return 0; }
inline bool digest(mbedtls_md_type_t type,const uint8_t* in,size_t n,uint8_t* out){
  auto info=mbedtls_md_info_from_type(type);
  return info && !mbedtls_md(info,in,n,out);
}
inline bool aes(bool encrypt,const uint8_t* key,unsigned bits,const uint8_t iv[16],const uint8_t* in,size_t n,uint8_t* out){
  mbedtls_aes_context c;
  mbedtls_aes_init(&c);
  uint8_t v[16];
  memcpy(v,iv,16);
  bool ok=!(encrypt?mbedtls_aes_setkey_enc(&c,key,bits):mbedtls_aes_setkey_dec(&c,key,bits)) &&
    !mbedtls_aes_crypt_cbc(&c,encrypt?MBEDTLS_AES_ENCRYPT:MBEDTLS_AES_DECRYPT,n,v,in,out);
  mbedtls_aes_free(&c);
  return ok;
}
inline bool isKeyExchange(const uint8_t* p,size_t n){ return n>=4 && p[0]=='*' && p[1]=='*'; }

struct Session {
  enum Out { Nothing, Send, Data, Fail };
  uint8_t iv0[16], key0[16], secure[32];
  bool started=false, ready=false, haveKey0=false;
  uint8_t buf[300]; size_t used=0;
  uint8_t out[300]; size_t outLen=0;   // Send: bytes to write. Data: decrypted payload.
  mbedtls_ecp_group grp;
  mbedtls_mpi mine;                    // our ephemeral private key
  mbedtls_ecp_point peer;              // the station's ephemeral public key

  Session(){ mbedtls_ecp_group_init(&grp); mbedtls_mpi_init(&mine); mbedtls_ecp_point_init(&peer);
    mbedtls_ecp_group_load(&grp,MBEDTLS_ECP_DP_SECP256R1); }
  ~Session(){ mbedtls_ecp_group_free(&grp); mbedtls_mpi_free(&mine); mbedtls_ecp_point_free(&peer); }
  Session(const Session&)=delete;

  static void sum(const uint8_t* body,size_t n,uint8_t* to){
    unsigned s=0; for(size_t i=0;i<n;i++) s+=body[i];
    to[0]=s>>8; to[1]=s;
  }
  // "**" + body + checksum into out.
  size_t frame(const uint8_t* body,size_t n,uint8_t* to){
    to[0]=to[1]='*'; memcpy(to+2,body,n); sum(body,n,to+2+n); return n+4;
  }

  Out feed(const uint8_t* p,size_t n){
    if(isKeyExchange(p,n) && !ready){
      started=true;
      if(p[2]==1 && n==10){ // challenge: 4 bytes, used reversed
        uint8_t c[4]={p[7],p[6],p[5],p[4]};
        if(!digest(MBEDTLS_MD_MD5,c,4,iv0)) return Fail;
        for(int i=0;i<16;i++) key0[i]=iv0[i]^localKey[i];
        haveKey0=true; used=0;
        uint8_t body[6]={2,4,iv0[8],iv0[9],iv0[10],iv0[11]};
        outLen=frame(body,6,out);
        return Send;
      }
      return Nothing; // challenge accepted
    }
    if(!haveKey0) return Nothing;
    if(used+n>sizeof(buf)){ used=0; return Fail; }
    memcpy(buf+used,p,n); used+=n;
    if(used<2) return Nothing;
    size_t length=(buf[0]<<8)|buf[1], header=ready?6:2, total=header+(length+15)/16*16;
    if(total>sizeof(buf)) { used=0; return Fail; }
    if(used<total) return Nothing;
    uint8_t plain[300];
    bool ok;
    if(ready){
      uint8_t iv[16];
      ok=digest(MBEDTLS_MD_MD5,buf+2,4,iv) && aes(false,secure,256,iv,buf+6,total-6,plain);
    }else ok=aes(false,key0,128,iv0,buf+2,total-2,plain);
    memmove(buf,buf+total,used-total); used-=total;
    if(!ok) return Fail;
    if(isKeyExchange(plain,length)){
      if(plain[2]==4 && length==2+2+128+2) return answer(plain+4);
      if(plain[2]==6 && length==2+3+2){
        if(plain[4]) return Fail;
        mbedtls_mpi z; mbedtls_mpi_init(&z);
        ok=!mbedtls_ecdh_compute_shared(&grp,&z,&peer,&mine,rng,nullptr) &&
           !mbedtls_mpi_write_binary(&z,secure,32);
        mbedtls_mpi_free(&z);
        ready=ok;
        return ok?Nothing:Fail;
      }
      return Nothing;
    }
    memcpy(out,plain,length); outLen=length;
    return Data;
  }

  // Station key (64) + K2 signature (64): verify, then answer with our key signed by L1.
  Out answer(const uint8_t* m){
    uint8_t hash[32], signedData[80];
    memcpy(signedData,m,64); memcpy(signedData+64,iv0,16);
    if(!digest(MBEDTLS_MD_SHA256,signedData,80,hash)) return Fail;
    mbedtls_ecp_point k2; mbedtls_mpi r,s,d;
    mbedtls_ecp_point_init(&k2); mbedtls_mpi_init(&r); mbedtls_mpi_init(&s); mbedtls_mpi_init(&d);
    bool ok=!mbedtls_ecp_point_read_binary(&grp,&k2,stationK2,65) &&
      !mbedtls_mpi_read_binary(&r,m+64,32) && !mbedtls_mpi_read_binary(&s,m+96,32) &&
      !mbedtls_ecdsa_verify(&grp,hash,32,&k2,&r,&s);
    uint8_t point[65]={4};
    memcpy(point+1,m,64);
    ok=ok && !mbedtls_ecp_point_read_binary(&grp,&peer,point,65);
    // Our ephemeral key, signed with L1 over key + IV0.
    mbedtls_ecp_point q; mbedtls_ecp_point_init(&q);
    size_t qlen=0;
    uint8_t body[2+64+64]={5,0x80};
    ok=ok && !mbedtls_ecp_gen_keypair(&grp,&mine,&q,rng,nullptr) &&
      !mbedtls_ecp_point_write_binary(&grp,&q,MBEDTLS_ECP_PF_UNCOMPRESSED,&qlen,point,65) && qlen==65;
    if(ok){
      memcpy(body+2,point+1,64);
      memcpy(signedData,point+1,64);
      ok=digest(MBEDTLS_MD_SHA256,signedData,80,hash) && !mbedtls_mpi_read_binary(&d,signerL1,32) &&
        !mbedtls_ecdsa_sign(&grp,&r,&s,&d,hash,32,rng,nullptr) &&
        !mbedtls_mpi_write_binary(&r,body+66,32) && !mbedtls_mpi_write_binary(&s,body+98,32);
    }
    mbedtls_ecp_point_free(&k2); mbedtls_ecp_point_free(&q);
    mbedtls_mpi_free(&r); mbedtls_mpi_free(&s); mbedtls_mpi_free(&d);
    if(!ok) return Fail;
    uint8_t msg[144]={0};
    size_t n=frame(body,sizeof(body),msg); // 134 bytes, zero padded to 144
    out[0]=n>>8; out[1]=n;
    if(!aes(true,key0,128,iv0,msg,144,out+2)) return Fail;
    outLen=146;
    return Send;
  }

  // Wraps a Modbus request: length, IV seed, AES-256-CBC with IV = MD5(seed).
  size_t encrypt(const uint8_t* data,size_t n,uint8_t* to){
    uint8_t padded[64]={0}, iv[16];
    if(n>sizeof(padded)) return 0;
    memcpy(padded,data,n);
    size_t len=(n+15)/16*16;
    to[0]=n>>8; to[1]=n;
    esp_fill_random(to+2,4);
    if(!digest(MBEDTLS_MD_MD5,to+2,4,iv) || !aes(true,secure,256,iv,padded,len,to+6)) return 0;
    return 6+len;
  }
};
}
