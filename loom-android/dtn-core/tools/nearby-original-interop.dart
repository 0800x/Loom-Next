import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:cryptography/cryptography.dart';
import 'package:loom_protocol/loom_protocol.dart';
import 'nearby_dtn_peer_bootstrap.dart';
import 'nearby_transport.dart';
import 'direct_node_delivery.dart';

String hex(List<int> b)=>b.map((v)=>v.toRadixString(16).padLeft(2,'0')).join();
Uint8List unhex(String s)=>Uint8List.fromList(List.generate(s.length~/2,(i)=>int.parse(s.substring(i*2,i*2+2),radix:16)));
final class PipeLink implements LoomNearbyLink {
  final StreamIterator<String> lines=StreamIterator(stdin.transform(utf8.decoder).transform(const LineSplitter()));
  @override LoomNearbyBearer get bearer=>LoomNearbyBearer.localPeer;
  @override Future<List<int>> receive({Duration timeout=const Duration(seconds:30)}) async {
    if(!await lines.moveNext().timeout(timeout))throw StateError('pipe closed');
    return unhex(lines.current);
  }
  @override Future<void> send(List<int> bytes)async {stdout.writeln(hex(bytes));await stdout.flush();}
  @override Future<void> close()async {await lines.cancel();}
}
final class TestSigner implements LoomDirectTransportSigner {
  final SimpleKeyPair key;
  TestSigner(this.key);
  @override Future<Uint8List> ed25519PublicKey()async=>Uint8List.fromList((await key.extractPublicKey()).bytes);
  @override Future<Uint8List> sign(Uint8List canonical)async=>Uint8List.fromList((await Ed25519().sign(canonical,keyPair:key)).bytes);
}
LoomOuterEnvelopeV2 fixture()=>LoomOuterEnvelopeV2(packetId:'pkt_immutable_1234',routingHint:LoomRoutingHintV2(scope:LoomRoutingScopeV2.domesticRelay,mailboxToken:Uint8List.fromList(List.generate(32,(i)=>i))),expiresAtBucket:DateTime.fromMillisecondsSinceEpoch(1893456000000,isUtc:true),priority:LoomPriorityClassV2.urgent,initialHopLimit:5,forwardingState:LoomForwardingStateV2(hopsUsed:1,copiesRemaining:4),encryptedPayload:Uint8List.fromList(List.generate(73,(i)=>(i*31+17)&255)));
Future<void> main(List<String> args)async {
  final key=await Ed25519().newKeyPairFromSeed(List.generate(32,(i)=>55+i));
  final signer=TestSigner(key),pipe=PipeLink(),bootstrap=LoomNearbyDtnPeerBootstrap();
  final initiator=args[0]=='initiator';
  final session=initiator?await bootstrap.establishAsInitiator(link:pipe,signer:signer):await bootstrap.establishAsResponder(link:pipe,signer:signer);
  if(!session.opportunity.authenticated||session.opportunity.directRecipient||session.opportunity.destinationNode)throw StateError('false authorization');
  final conn=session.connection,outer=LoomEnvelopeV2Codec.encodeOuter(fixture());
  if(initiator){
    await conn.send(LoomDtnPeerFrameV2Codec.encode(LoomDtnPacketTransferFrameV2(transmissionId:'tx_opaque_2345',outerEnvelopeBytes:outer,destinationNodeDomain:'node.example:8443')));
    final ack=LoomDtnPeerFrameV2Codec.decode(Uint8List.fromList(await conn.receive())) as LoomDtnHopAckFrameV2;
    if(ack.packetId!=fixture().packetId||ack.transmissionId!='tx_opaque_2345'||ack.recipientDeliveryConfirmed)throw StateError('wrong ACK');
  }else{
    final transfer=LoomDtnPeerFrameV2Codec.decode(Uint8List.fromList(await conn.receive())) as LoomDtnPacketTransferFrameV2;
    if(hex(transfer.outerEnvelopeBytes)!=hex(outer))throw StateError('wrong actual packet');
    await conn.send(LoomDtnPeerFrameV2Codec.encode(LoomDtnHopAckFrameV2(transmissionId:transfer.transmissionId,packetId:transfer.packetId,acceptedAt:DateTime.now().toUtc(),duplicate:false)));
  }
  stderr.writeln('Unchanged original Dart protected exchange PASS');
  await conn.close();key.destroy();
}
