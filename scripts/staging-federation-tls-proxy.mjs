/* Test-only HTTPS boundary for two disposable original Loom Nodes. No production trust bypass. */
import { createServer } from 'node:https';
import { request } from 'node:http';
import { readFileSync } from 'node:fs';
const [key, cert, tlsPort, backendPort] = process.argv.slice(2);
if (!key || !cert || !/^[0-9]+$/.test(tlsPort) || !/^[0-9]+$/.test(backendPort)) throw Error('usage: key cert tlsPort backendPort');
const server = createServer({key: readFileSync(key), cert: readFileSync(cert)}, (incoming, outgoing) => {
  // Federation is node-signed, never a bearer-authenticated account endpoint. Fail the real test
  // if any account credential/cookie/device HTTP proof travels across this origin boundary.
  if ((incoming.url ?? '').startsWith('/federation/v1/') && Object.keys(incoming.headers).some(key => key === 'authorization' || key === 'cookie' || key.startsWith('x-loom-'))) {
    outgoing.writeHead(400, {'content-type':'application/json'});outgoing.end('{"error":"staging_federation_credentials_forbidden"}');return;
  }
  const upstream = request({hostname:'127.0.0.1', port: Number(backendPort), path:incoming.url, method:incoming.method, headers:incoming.headers}, response => {outgoing.writeHead(response.statusCode,response.headers);response.pipe(outgoing);});
  upstream.on('error', () => {if (!outgoing.headersSent) outgoing.writeHead(502);outgoing.end();});incoming.on('aborted',()=>upstream.destroy());incoming.pipe(upstream);
});
server.listen(Number(tlsPort),'127.0.0.1');
