/* Test-only HTTPS boundary: real original disposable Node; replace exactly one
 * successful profile PUT response after it has committed. No production proxy. */
import { createServer } from 'node:https';
import { request } from 'node:http';
import { readFileSync, existsSync, unlinkSync, writeFileSync } from 'node:fs';
const [key, cert, tlsPort, backendPort] = process.argv.slice(2);
const flag = process.env.LOOM_TEST_PROFILE_DROP_FLAG;
if (!key || !cert || tlsPort !== '17483' || backendPort !== '17484' || !flag) throw new Error('Disposable profile fixture binding required');
const server = createServer({key: readFileSync(key), cert: readFileSync(cert)}, (incoming, outgoing) => {
  const upstream = request({hostname:'127.0.0.1', port: Number(backendPort), path:incoming.url, method:incoming.method, headers:incoming.headers}, response => {
    if (incoming.method === 'PUT' && incoming.url === '/api/v1/profile' && response.statusCode === 200 && existsSync(flag)) {
      // Consume the test flag synchronously, then drain the real committed
      // server response before substituting a bounded malformed success body.
      if (readFileSync(flag,'utf8') !== 'replace-next-profile-response') {response.destroy();outgoing.writeHead(500);outgoing.end();return;}
      unlinkSync(flag);response.on('end',()=>{writeFileSync(flag+'.consumed','real-profile-put-completed',{mode:0o600});const body='{"unexpected":true}';outgoing.writeHead(200,{'content-type':'application/json','content-length':Buffer.byteLength(body),'cache-control':'no-store'});outgoing.end(body);});
      response.on('error',()=>outgoing.destroy());response.resume();return;
    }
    outgoing.writeHead(response.statusCode,response.headers);response.pipe(outgoing);
  });
  upstream.on('error',()=>{if(!outgoing.headersSent)outgoing.writeHead(502);outgoing.end();});
  incoming.on('aborted',()=>upstream.destroy());incoming.pipe(upstream);
});
server.listen(Number(tlsPort),'127.0.0.1');
