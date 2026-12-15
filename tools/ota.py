"""FossibotMonitor local updater. The signing key never leaves Windows DPAPI storage in plaintext on disk."""
import argparse
import ctypes as ct
from ctypes import wintypes as wt
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import socket
import struct
import time
import urllib.request
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

ROOT = Path(__file__).resolve().parents[1]
KEY = Path(os.environ["LOCALAPPDATA"]) / "FossibotMonitorCommunity" / "keys" / "ota-p256.dpapi"
PUBLIC = KEY.with_name("ota_key.h")

PORT = 3232
TAG = b"FMOTA1"
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))

class Blob(ct.Structure):
    _fields_ = [("size", wt.DWORD), ("data", ct.c_void_p)]

def dpapi(data, encrypt):
    raw = ct.create_string_buffer(data)
    src, dst = Blob(len(data), ct.addressof(raw)), Blob()
    lib = ct.WinDLL("crypt32", use_last_error=True)
    fn = lib.CryptProtectData if encrypt else lib.CryptUnprotectData
    if not fn(ct.byref(src), None, None, None, None, 1, ct.byref(dst)):
        raise ct.WinError(ct.get_last_error())
    try:
        return ct.string_at(dst.data, dst.size)
    finally:
        ct.memset(dst.data, 0, dst.size)
        ct.windll.kernel32.LocalFree(ct.c_void_p(dst.data))

def pub(key):
    return key.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)

def header(key):
    return "#pragma once\n// Public verification key only.\nstatic const uint8_t otaPublicKey[] = {" + ",".join(map(str,pub(key))) + "};\n"

def signer(init=False):
    if init and not KEY.exists():
        if PUBLIC.exists():
            raise RuntimeError("Public key already provisioned. Restore the original Windows key or re-provision by USB.")
        key = ec.generate_private_key(ec.SECP256R1())
        der = key.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
        KEY.parent.mkdir(parents=True, exist_ok=True)
        with KEY.open("xb") as f:
            f.write(dpapi(der, True))
    key = serialization.load_der_private_key(dpapi(KEY.read_bytes(), False), password=None)
    if init and not PUBLIC.exists():
        with PUBLIC.open("x", encoding="ascii") as f:
            f.write(header(key))
    if PUBLIC.read_text("ascii") != header(key):
        raise RuntimeError("Public key mismatch")
    return key

def receive(sock, count):
    data = bytearray()
    while len(data) < count:
        block = sock.recv(count-len(data))
        if not block:
            raise ConnectionError("OTA disconnected")
        data.extend(block)
    return bytes(data)

def descriptor(key, image):
    match = re.search(rb'FossibotMonitor ([0-9]+\.[0-9]+\.[0-9]+) \| read-only \| ESP32', image)
    if not match or not 4096 <= len(image) <= 0x140000 or image[0] != 0xe9 or pub(key) not in image:
        raise ValueError("Not this monitor's OTA image")
    if hashlib.sha256(image[:-32]).digest() != image[-32:]:
        raise ValueError("Invalid ESP image digest")
    return match[1].decode(), image[176:208].hex()

def packet(key, hello, image, device):
    if len(hello)!=44 or len(device)!=6 or hello[:12] != TAG+device:
        raise ValueError("Unexpected board or protocol")
    meta = struct.pack(">I",len(image)) + hashlib.sha256(image).digest()
    sig = key.sign(hello + meta, ec.ECDSA(hashes.SHA256()))
    return meta + bytes([len(sig)]) + sig.ljust(72,b'\0')

def diagnostics(host, attempts=3):
    for i in range(attempts):
        try:
            with HTTP.open("http://"+host+"/diagnostics", timeout=5) as response:
                state = json.load(response)
            break
        except (OSError, ValueError):
            if i+1==attempts:
                raise
            time.sleep(1)
    print({k:state.get(k) for k in ("firmware","slot","pending","ota_ready","connected","live_polling","ble_disconnects")},flush=True)
    return state

def install(host,key,image,device,probe=False):
    version, elf = descriptor(key,image)
    before = diagnostics(host)
    slot = before.get("slot")
    if slot not in ("app0","app1") or before.get("pending") is not False or not before.get("ota_ready"):
        raise RuntimeError("No confirmed OTA installation")
    if not probe and before.get("elf_sha256")==elf:
        raise RuntimeError("Already running this build")
    with socket.create_connection((host, PORT),timeout=12) as sock:
        msg = packet(key,receive(sock,44),image,device)
        if probe:
            msg = msg[:37]+bytes([msg[37]^1])+msg[38:]
        sock.sendall(msg)
        reply = receive(sock,1)
        if probe:
            if reply!=b"N":
                raise RuntimeError("Signature rejection test failed")
            print("PASS: invalid signature rejected before upload")
            return
        if reply!=b"R":
            raise RuntimeError("Authorization or partition error")
        sock.settimeout(45)
        sock.setsockopt(socket.SOL_SOCKET,socket.SO_SNDBUF,16384)
        start=time.monotonic()
        for pos in range(0,len(image),16384):
            sock.sendall(image[pos:pos+16384])
            if pos%131072==0:
                print(f"Sent {pos+16384} bytes in {time.monotonic()-start:.1f} s",flush=True)
        try:
            if receive(sock,1)!=b"Y":
                raise RuntimeError("Image rejected")
            print("Image verified by ESP32. Checking reboot...",flush=True)
        except OSError:
            print("No final reply. Checking actual boot without resending.",flush=True)
    end=time.monotonic()+115
    while time.monotonic()<end:
        time.sleep(3)
        try:
            state=diagnostics(host,1)
        except (OSError,ValueError):
            continue
        if (state.get("slot")==("app1" if slot=="app0" else "app0") and
            state.get("firmware")==version and state.get("elf_sha256")==elf and state.get("pending") is False):
            print("PASS: running confirmed build", version, state["slot"])
            return
    raise RuntimeError("Boot not confirmed. Check diagnostics before retrying.")

def main():
    p=argparse.ArgumentParser()
    p.add_argument("action",choices=["init","check","status","probe","install"])
    p.add_argument("--host",help="ESP32 LAN IPv4")
    p.add_argument("--device",help="Expected ESP32 Wi-Fi STA MAC (six hex octets)")
    p.add_argument("--alerts",action="store_true",help="Use the local, device-specific alert build")
    args=p.parse_args()
    if args.action=="init":
        signer(True)
        print("Local signing key and verification header ready")
        return
    if args.action!="check":
        if not args.host:
            p.error("--host is required")
        host=ipaddress.IPv4Address(args.host)
        if not host.is_private or host.is_loopback or host.is_unspecified or host.is_link_local or host.is_multicast or host.is_reserved:
            p.error("LAN address required")
        if args.action=="status":
            diagnostics(str(host))
            return
        if not re.fullmatch(r"(?:[a-fA-F0-9]{2}:){5}[a-fA-F0-9]{2}", args.device or ""):
            p.error("Provide the known STA MAC with --device")
        device=bytes.fromhex(args.device.replace(":",""))
    key=signer()
    dist=ROOT/".pio"/"dist-alerts" if args.alerts else ROOT/"dist"
    image=(dist/"firmware.bin").read_bytes()
    sums=(dist/"SHA256SUMS.txt").read_text("ascii").splitlines()
    if hashlib.sha256(image).hexdigest().upper()+"  firmware.bin" not in sums:
        raise ValueError("Unverified build")
    print("Candidate:", descriptor(key,image)[0], len(image), "bytes")
    if args.action!="check":
        install(str(host),key,image,device,args.action=="probe")

if __name__=="__main__":
    main()
