"""Local readiness check or clearly marked test alert. Never sends a real outage."""
import argparse
import hashlib
import hmac
import os
from pathlib import Path
import socket
import time

from ipaddress import IPv4Address
KEY=Path(os.environ['LOCALAPPDATA'])/'FossibotMonitorCommunity'/'keys'/'notify.local.bin'

def send(host,kind=0,timeout=4):
    key=KEY.read_bytes()
    if len(key)!=32 or kind not in (0,1,4,5):
        raise ValueError('Invalid key or test mode')
    with socket.create_connection((host,9136),timeout) as conn:
        challenge=conn.makefile('rb').read(32)
        if len(challenge)!=32:
            raise ConnectionError('Invalid handshake')
        data=bytes([kind,0])
        conn.sendall(data+hmac.digest(key,challenge+data,hashlib.sha256))
        reply=conn.recv(1)
        if reply not in (b'Y',b'N'):
            raise ConnectionError('No acknowledgement')
        print(time.strftime('%H:%M:%S'), 'test queued' if kind else 'ready', 'notification level:',reply.decode(),flush=True)
        if not kind:
            print(conn.makefile('rb').readline(512).decode('utf8','replace').strip(),flush=True)
        return reply==b'Y'

if __name__=='__main__':
    p=argparse.ArgumentParser()
    modes={'status':0,'test':1,'demo':4,'restored-test':5}
    p.add_argument('mode',choices=['init',*modes])
    p.add_argument('--host',type=IPv4Address)
    p.add_argument('--wait',type=int,default=0)
    args=p.parse_args()
    if args.mode=='init':
        KEY.parent.mkdir(parents=True,exist_ok=True)
        if not KEY.exists():
            with KEY.open('xb') as stream:
                stream.write(os.urandom(32))
        if KEY.stat().st_size!=32:
            p.error('Invalid notification key')
        print('Local notification key ready')
        raise SystemExit(0)
    ip=args.host
    if not ip or not ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_unspecified or ip.is_reserved or ip.is_multicast:
        p.error('Pass the TV LAN address via --host')
    limit=time.monotonic()+args.wait
    while True:
        try:
            send(str(ip),modes[args.mode])
            break
        except OSError:
            if args.mode!='status' or time.monotonic()>=limit:raise
            time.sleep(1)
