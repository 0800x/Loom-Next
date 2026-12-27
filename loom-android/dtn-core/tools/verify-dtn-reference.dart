import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'packages/loom_protocol/lib/src/envelope_v2.dart';
import 'packages/loom_protocol/lib/src/envelope_v2_codec.dart';
import 'packages/loom_protocol/lib/src/dtn_peer_frame_v2.dart';

String hex(List<int> b) => b.map((v)=>v.toRadixString(16).padLeft(2,'0')).join();
Uint8List unhex(String s) => Uint8List.fromList(List.generate(s.length~/2,(i)=>int.parse(s.substring(i*2,i*2+2),radix:16)));

void main(List<String> args) {
  final outer = LoomOuterEnvelopeV2(packetId:'pkt_immutable_1234',
    routingHint:LoomRoutingHintV2(scope:LoomRoutingScopeV2.domesticRelay, mailboxToken:Uint8List.fromList(List.generate(32,(i)=>i))),
    expiresAtBucket:DateTime.fromMillisecondsSinceEpoch(1893456000000,isUtc:true), priority:LoomPriorityClassV2.urgent,
    initialHopLimit:5, forwardingState:LoomForwardingStateV2(hopsUsed:1,copiesRemaining:4),
    encryptedPayload:Uint8List.fromList(List.generate(73,(i)=>(i*31+17)&255)));
  final ob=LoomEnvelopeV2Codec.encodeOuter(outer);
  final transfer=LoomDtnPeerFrameV2Codec.encode(LoomDtnPacketTransferFrameV2(transmissionId:'tx_opaque_2345',outerEnvelopeBytes:ob,destinationNodeDomain:'Node.Example:8443'));
  final ack=LoomDtnPeerFrameV2Codec.encode(LoomDtnHopAckFrameV2(transmissionId:'tx_opaque_2345',packetId:outer.packetId,acceptedAt:DateTime.fromMillisecondsSinceEpoch(1893455000000,isUtc:true),duplicate:false));
  if(args.isNotEmpty){
    final java=jsonDecode(File(args[0]).readAsStringSync()) as Map;
    final o=LoomEnvelopeV2Codec.decodeOuter(unhex(java['outer'] as String));
    final t=LoomDtnPeerFrameV2Codec.decode(unhex(java['transfer'] as String)) as LoomDtnPacketTransferFrameV2;
    final a=LoomDtnPeerFrameV2Codec.decode(unhex(java['ack'] as String)) as LoomDtnHopAckFrameV2;
    if(hex(LoomEnvelopeV2Codec.encodeOuter(o))!=hex(ob)||hex(t.outerEnvelopeBytes)!=hex(ob)||t.packetId!=outer.packetId||a.packetId!=outer.packetId||a.recipientDeliveryConfirmed||a.duplicate) throw StateError('Java vector differs');
    print('Java -> original Dart DTN codec PASS');return;
  }
  print(jsonEncode({'outer':hex(ob),'transfer':hex(transfer),'ack':hex(ack)}));
}
