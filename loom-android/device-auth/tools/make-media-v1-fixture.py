"""Public deterministic test vector, never use these keys outside tests.

Original Loom 0.10.18 apps/loom/lib/features/messaging/application/
encrypted_media.dart + message_content.dart. Uses independent OpenSSL-backed
Python cryptography, not Java or Dart.
"""
import base64, json, hashlib
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

key=bytes(range(32))
nonce=bytes(range(12))
clear='سلام Loom!\nPortable media 🔒\x00\x01'.encode('utf-8')
ciphertext=nonce+AESGCM(key).encrypt(nonce,clear,b"loom.media.v1")
b64=lambda x:base64.b64encode(x).decode()
url='https://node.example:8443/api/v1/attachments/att_'+'5a'*32
attachment=dict(kind='file',url=url,key=base64.urlsafe_b64encode(key).decode(),bytes=len(clear),name='سند 📎.txt')
content='\u2063loom.content.v1:'+json.dumps(dict(v=1,text='caption فارسی',attachment=attachment),ensure_ascii=False,separators=(',',':'))
print(json.dumps(dict(authority='node.example:8443',content=content,clear=b64(clear),encrypted=b64(ciphertext),
    vault=dict(v=1,key=attachment['key'],clearBytes=len(clear),sha256=hashlib.sha256(ciphertext).hexdigest())),
    ensure_ascii=False,indent=2))
