"""Independent deterministic test vector, never use these keys outside tests.

Reference: Loom f8e6fe326bc33d8ec6da04e8b7a6225cd6849825
packages/loom_crypto_bridge/lib/src/{direct_message_codec,relay_sealing}.dart
Uses Python cryptography (OpenSSL-backed) not the Java implementation.
"""
import base64, hashlib, json
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ed25519, x25519
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

def b64(x): return base64.b64encode(x).decode()
def pub(key): return key.public_key().public_bytes(serialization.Encoding.Raw,serialization.PublicFormat.Raw)
def wire(obj): return json.dumps(obj,ensure_ascii=False,separators=(',',':')).encode()
def fp(x):
    hx=hashlib.sha256(x).hexdigest().upper()
    return ' '.join(hx[i:i+4] for i in range(0,len(hx),4))
def bundle(n,name):
    ident=ed25519.Ed25519PrivateKey.from_private_bytes(bytes([n])*32)
    sign=ed25519.Ed25519PrivateKey.from_private_bytes(bytes([n+1])*32)
    agr=x25519.X25519PrivateKey.from_private_bytes(bytes([n+2])*32)
    identity="chn:"+base64.urlsafe_b64encode(hashlib.sha256(pub(ident)).digest()).decode().rstrip('=')
    canonical=dict(bundleVersion=1,identityId=identity,deviceId=f"dev_00000000-0000-4000-8000-{n:012}",deviceName=name,
      signingPublicKey=b64(pub(sign)),agreementPublicKey=b64(pub(agr)),createdAt='2026-09-04T00:00:00.000Z',
      capabilities=['agreement-x25519','signing-ed25519'])
    cb=wire(canonical)
    return dict(identityPublicKey=b64(pub(ident)),bundle=dict(canonical,fingerprint=fp(cb),
      deviceSignature=b64(sign.sign(cb)),identitySignature=b64(ident.sign(cb))),agreementSeed=b64(bytes([n+2])*32),
      signingSeed=b64(bytes([n+1])*32))
alice=bundle(1,'Alice / 📱')
bob=bundle(5,'بابک 📱')
a,b=alice['bundle'],bob['bundle']
binding='Loom-Direct-Participants-v1|'+'|'.join(sorted([a['identityId'],b['identityId']]))
adr='@alice:node.test'
reply='msg_reply-example'
text='سلام به Loom! / "quote"\nline 📱\\'
clear=wire(dict(v=1,kind='text',text=text,replyToMessageId=reply))
boxes=[]
for i,d in enumerate(sorted([a,b],key=lambda d:(d['identityId'],d['deviceId']))):
    aad='\n'.join(['Loom-Direct-Box-v1',binding,adr,a['identityId'],a['deviceId'],d['identityId'],d['deviceId']]).encode()
    eph=x25519.X25519PrivateKey.from_private_bytes(bytes([10+i])*32)
    shared=eph.exchange(x25519.X25519PublicKey.from_public_bytes(base64.b64decode(d['agreementPublicKey'])))
    key=HKDF(algorithm=hashes.SHA256(),length=32,salt=b'Loom-Relay-Seal-v1',info=aad).derive(shared)
    nonce=bytes([40+i])*12
    ct=AESGCM(key).encrypt(nonce,clear,aad)
    boxes.append(dict(identityId=d['identityId'],deviceId=d['deviceId'],sealed=dict(version=1,
      ephemeralPublicKey=b64(pub(eph)),nonce=b64(nonce),ciphertext=b64(ct[:-16]),mac=b64(ct[-16:]))))
unsigned=dict(v=1,protocol='Loom-Direct-v1',senderAddress=adr,senderIdentityId=a['identityId'],senderDeviceId=a['deviceId'],
              conversationId=binding,replyToMessageId=reply,boxes=boxes)
sig=ed25519.Ed25519PrivateKey.from_private_bytes(base64.b64decode(alice['signingSeed'])).sign(wire(unsigned))
envelope=wire(dict(unsigned,signature=b64(sig))).decode()
print(json.dumps(dict(alice=alice,bob=bob,text=text,reply=reply,address=adr,envelope=envelope),ensure_ascii=False,indent=2))
