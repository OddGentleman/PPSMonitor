"""Local tests with a generated throwaway key, no board or DPAPI required."""
from pathlib import Path
import sys, hashlib, os, struct
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"tools"))
from ota import ec, hashes, pub, descriptor, packet, TAG
DEVICE=os.urandom(6)
from cryptography.exceptions import InvalidSignature

key=ec.generate_private_key(ec.SECP256R1())
body=b'\xe9'+bytes(4095)+b'FossibotMonitor 0.6.1 | read-only | ESP32'+pub(key)
image=body+hashlib.sha256(body).digest()
assert descriptor(key,image)[0]=='0.6.1'
hello=TAG+DEVICE+os.urandom(32)
msg=packet(key,hello,image,DEVICE)
assert len(msg)==109 and msg[:4]==struct.pack(">I", len(image))
assert msg[4:36]==hashlib.sha256(image).digest()
sig=msg[37:37+msg[36]]
def verify(signed):
    key.public_key().verify(sig, signed, ec.ECDSA(hashes.SHA256()))
verify(hello+msg[:36])
for pos in (0,6,14,44,48,79):
    bad=bytearray(hello+msg[:36])
    bad[pos]^=1
    try: verify(bytes(bad))
    except InvalidSignature: pass
    else: raise AssertionError(pos)
for invalid in (lambda:packet(key,hello,image,bytes(b^1 for b in DEVICE)),lambda:packet(key,bytes(44),image,DEVICE),lambda:descriptor(key,image[:-1]),
                lambda:descriptor(ec.generate_private_key(ec.SECP256R1()),image)):
    try:invalid()
    except ValueError:pass
    else:raise AssertionError("invalid input accepted")
print("PASS: OTA signature, nonce, MAC, length, digest, key and truncation")
