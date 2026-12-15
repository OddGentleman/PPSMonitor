from pathlib import Path
import struct,zlib
def chunk(name,data):
    return struct.pack('>I',len(data))+name+data+struct.pack('>I',zlib.crc32(name+data))
def icon(n,offset=0):
    data=bytearray()
    for y in range(n):
        data.append(0)
        for x in range(n):
            a,b=x*256/n,y*256/n+offset
            cell=(36<=a<=207 and 78<=b<=178 and not(47<=a<=196 and 89<=b<=167))
            cap=208<=a<220 and 109<b<147
            bolt=abs(a-123+(b-128)*.57)<(16 if b<129 else 12) and 99<b<157
            data.extend((106,231,171) if cell or cap or bolt else (21,31,38))
    return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',n,n,8,2,0,0,0))+chunk(b'IDAT',zlib.compress(data,9))+chunk(b'IEND',b'')
Path('src/icon.h').write_text('static const uint8_t icon[] PROGMEM={'+','.join(map(str,icon(256,24)))+'};\n')
Path('tv').mkdir(exist_ok=True)
Path('tv/icon.png').write_bytes(icon(117))
