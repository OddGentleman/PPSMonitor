"""Monitor only this project's CH340, without echoing Wi-Fi secrets."""
import sys,time,serial
from serial.tools.list_ports import comports

def open_board():
    ports=[p for p in comports() if (p.vid,p.pid)==(0x1a86,0x7523)]
    if len(ports)!=1:
        raise RuntimeError("Expected exactly one CH340")
    port=serial.Serial(port=None, baudrate=115200, timeout=.35)
    port.port=ports[0].device
    port.dtr=port.rts=False
    port.open()
    return port
if __name__=="__main__":
    with open_board() as p:
        end=time.monotonic()+int(sys.argv[1])
        time.sleep(1.2)
        p.write(b"status\n")
        if len(sys.argv)>2:
            cmd=sys.argv[2]
            if not (cmd in ("status","ip","unbind","poll 1","poll 5") or cmd.startswith("bind ")):
                raise ValueError("Use the local Wi-Fi dialog")
            p.write(cmd.encode('ascii')+b'\n')
        next_stats=time.monotonic()+15
        while time.monotonic()<end:
            if sys.argv[2:]==["ip"] and time.monotonic()>=next_stats:
                p.write(b"ip\n")
                next_stats=time.monotonic()+15
            s=p.readline().decode('utf8','replace').strip()
            if s: print(time.strftime("%H:%M:%S"),s,flush=True)
