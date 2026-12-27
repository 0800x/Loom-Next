// Test-only non-operational key. Load exact original pinned server token code.
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';
const repo=process.argv[2];if(!repo)throw new Error('Provide verified original test checkout');
const {LiveKitGroupCallMedia}=await import(pathToFileURL(resolve(repo,'services/loom_server/src/calls/group_call_media.ts')));
const media=new LiveKitGroupCallMedia({apiUrl:'http://127.0.0.1:17880',apiKey:'fixture-ephemeral',apiSecret:'fixture-key-not-used-by-any-server-1234567890',maxParticipants:8});
process.stdout.write(await media.token({room:'gc_11111111-1111-1111-1111-111111111111'},{id:'p_22222222-2222-2222-2222-222222222222',name:'Fixture'}));
