/* Test-only HTTPS boundary for the disposable, real Loom server. */
import { createServer } from 'node:https';
import { request } from 'node:http';
import { readFileSync } from 'node:fs';
const [key, cert, tlsPort, backendPort] = process.argv.slice(2);
if (!key || !cert || !/^[0-9]+$/.test(tlsPort) || !/^[0-9]+$/.test(backendPort)) throw Error('usage: key cert tlsPort backendPort');
const server = createServer({key: readFileSync(key), cert: readFileSync(cert)}, (incoming, outgoing) => {
  // Test boundary: capability downloads must never carry account cookies,
  // bearer credentials or device proof. A regression fails the real Node test
  // before the header reaches the original server. Never print capability URLs.
  if (incoming.method === 'GET' && /^\/api\/v1\/attachments\/att_[a-f0-9]{64}$/.test(incoming.url ?? '') &&
      Object.keys(incoming.headers).some(key => key === 'authorization' || key === 'cookie' || key.startsWith('x-loom-'))) {
    outgoing.writeHead(400, {'content-type':'application/json'});
    outgoing.end('{"error":"staging_capability_credentials_forbidden"}');
    return;
  }
  const upstream = request({hostname:'127.0.0.1', port: Number(backendPort), path:incoming.url, method:incoming.method, headers:incoming.headers}, response => {
    outgoing.writeHead(response.statusCode, response.headers);
    response.pipe(outgoing);
  });
  upstream.on('error', () => { if (!outgoing.headersSent) outgoing.writeHead(502); outgoing.end(); });
  incoming.on('aborted', () => upstream.destroy());
  incoming.pipe(upstream);
});
// Actual WSS upgrade forwarded to the unchanged disposable Node. Only the
// exact private original Node conference signaling gateway permitted.
server.on('upgrade', (incoming, client, head) => {
  let url;try{url=new URL(incoming.url??'', 'http://127.0.0.1');}catch{client.destroy();return;}
  if (url.pathname !== '/conference/rtc' || url.search.length>16384 || url.searchParams.has('access_token') || incoming.method !== 'GET' || !incoming.headers.authorization?.startsWith('Bearer ')) {
    client.end('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n'); return;
  }
  const upstream=request({hostname:'127.0.0.1',port:Number(backendPort),path:incoming.url,method:incoming.method,headers:incoming.headers});
  upstream.on('upgrade',(response,backend,backendHead)=>{
    let headers='HTTP/1.1 '+response.statusCode+' '+response.statusMessage+'\r\n';
    for(let i=0;i<response.rawHeaders.length;i+=2)headers+=response.rawHeaders[i]+': '+response.rawHeaders[i+1]+'\r\n';
    client.write(headers+'\r\n');
    if(backendHead.length)client.write(backendHead);
    if(head.length)backend.write(head);
    client.pipe(backend);backend.pipe(client);
    client.on('error',()=>backend.destroy());backend.on('error',()=>client.destroy());
    client.on('close',()=>backend.destroy());backend.on('close',()=>client.destroy());
  });
  upstream.on('response',response=>{client.end('HTTP/1.1 '+response.statusCode+' Rejected\r\nConnection: close\r\n\r\n');response.resume();});
  upstream.on('error',()=>client.destroy());
  client.on('close',()=>upstream.destroy());
  upstream.end();
});
server.listen(Number(tlsPort),'127.0.0.1');
