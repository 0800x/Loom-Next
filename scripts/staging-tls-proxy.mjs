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
    const forward = () => {
      if (outgoing.destroyed) { response.destroy(); return; }
      outgoing.writeHead(response.statusCode, response.headers);
      response.pipe(outgoing);
    };
    // Exercise durable UI-independent upload receipt handling with a real
    // original Node response, delayed only at the disposable test TLS boundary.
    if (incoming.method === 'POST' && incoming.url === '/api/v1/attachments') setTimeout(forward, 1500);
    else forward();
  });
  upstream.on('error', () => { if (!outgoing.headersSent) outgoing.writeHead(502); outgoing.end(); });
  incoming.on('aborted', () => upstream.destroy());
  incoming.pipe(upstream);
});
server.listen(Number(tlsPort),'127.0.0.1');
