/* Test-only HTTPS boundary for the disposable, real Loom server. */
import { createServer } from 'node:https';
import { request } from 'node:http';
import { readFileSync } from 'node:fs';
const [key, cert, tlsPort, backendPort] = process.argv.slice(2);
if (!key || !cert || !/^[0-9]+$/.test(tlsPort) || !/^[0-9]+$/.test(backendPort)) throw Error('usage: key cert tlsPort backendPort');
const server = createServer({key: readFileSync(key), cert: readFileSync(cert)}, (incoming, outgoing) => {
  const upstream = request({hostname:'127.0.0.1', port: Number(backendPort), path:incoming.url, method:incoming.method, headers:incoming.headers}, response => {
    outgoing.writeHead(response.statusCode, response.headers);
    response.pipe(outgoing);
  });
  upstream.on('error', () => { if (!outgoing.headersSent) outgoing.writeHead(502); outgoing.end(); });
  incoming.on('aborted', () => upstream.destroy());
  incoming.pipe(upstream);
});
server.listen(Number(tlsPort),'127.0.0.1');
