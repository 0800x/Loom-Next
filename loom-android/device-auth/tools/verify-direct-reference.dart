import 'dart:convert';
import 'dart:io';
import 'package:cryptography/cryptography.dart';
import 'package:loom_models/loom_models.dart';
import 'lib/direct_message_codec.dart';
import 'lib/relay_sealing.dart';

Future<void> main(List<String> args) async {
  final fixture = jsonDecode(File(args[0]).readAsStringSync());
  final a=fixture['alice'], b=fixture['bob'];
  final alice=LoomDeviceKeyBundle.fromJson(Map<String,Object?>.from(a['bundle']));
  final bob=LoomDeviceKeyBundle.fromJson(Map<String,Object?>.from(b['bundle']));
  final ed=Ed25519(),x=X25519(),sealer=LoomRelaySealer();
  final signing=await ed.newKeyPairFromSeed(base64Decode(a['signingSeed']));
  final agreement=await x.newKeyPairFromSeed(base64Decode(b['agreementSeed']));
  final codec=LoomDirectMessageCodec(signer:(data)async=>(await ed.sign(data,keyPair:signing)).bytes,
    opener:({required payload,required associatedData})=>sealer.open(payload:payload,recipientAgreementKeyPair:agreement,associatedData:associatedData));
  for(final entry in [fixture['envelope'],File(args[1]).readAsStringSync()]){
    final opened=await codec.decryptText(envelope:entry,expectedConversationId:'local-node-row-id',expectedSenderAddress:fixture['address'],localIdentityId:bob.identityId,localDeviceId:bob.deviceId,senderDevice:alice,expectedReplyToMessageId:fixture['reply']);
    if(opened!=fixture['text'])throw StateError('reference decrypt mismatch');
  }
  print('Independent Python->Dart and Java->Dart PASS');
  final fresh=await codec.encryptText(conversationId:'different-node-row',plaintext:fixture['text'],senderAddress:fixture['address'],senderIdentityId:alice.identityId,senderDeviceId:alice.deviceId,recipientDevices:[alice,bob],replyToMessageId:fixture['reply']);
  File(args[2]).writeAsStringSync(fresh);
}
