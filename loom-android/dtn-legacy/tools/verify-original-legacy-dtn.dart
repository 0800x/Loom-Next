import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:cryptography/cryptography.dart';
import 'package:loom_models/loom_models.dart';
import 'package:loom_protocol/src/envelope_v2.dart';
import 'package:loom_protocol/src/envelope_v2_codec.dart';
import 'legacy_dtn_compatibility.dart';
import 'relay_sealing.dart';

void require(bool ok,String message){if(!ok)throw StateError(message);}
Future<void> main(List<String> args) async {
  final j=jsonDecode(File(args[0]).readAsStringSync()) as Map<String,dynamic>;
  final at=DateTime.fromMillisecondsSinceEpoch(j['now'] as int,isUtc:true);
  final codec=LoomLegacyDtnCompatibilityCodec();
  final sealer=LoomRelaySealer();
  final recipient=await X25519().newKeyPairFromSeed(base64Decode(j['recipientSeed'] as String));
  try {
    final outer=LoomEnvelopeV2Codec.decodeOuter(base64Decode(j['outer'] as String));
    final mailbox=Uint8List.fromList(base64Decode(j['mailbox'] as String));
    require(outer.packetId==j['packet'],'Java packet mismatch');
    require(base64Encode(outer.routingHint.mailboxToken)==base64Encode(mailbox),'Java mailbox mismatch');
    final packet=await codec.deterministicPacketId(clientId:j['client'],recipientDeviceId:j['recipientDevice'],packetGeneration:j['generation']);
    require(outer.packetId==packet,'Original packet id mismatch');
    final tag=await sealer.recipientTag(recipientAgreementPublicKey:j['recipientPublic'],time:at);
    require(base64Encode(base64Url.decode(base64Url.normalize(tag)))==j['mailbox'],'Original tag mismatch');
    final opened=await sealer.open(payload:codec.decodeSealedPayload(outer.encryptedPayload),recipientAgreementKeyPair:recipient,associatedData:codec.associatedData(packetId:packet,mailboxToken:mailbox,recipientDeviceId:j['recipientDevice']));
    final capsule=codec.decodeClearCapsule(opened);
    require(capsule.ciphertext==j['ciphertext']&&capsule.senderAddress==j['sender']&&capsule.clientId==j['client']&&capsule.replyToMessageId==j['reply'],'Original open failed');
    final draft=await codec.seal(capsule:capsule,recipientDeviceId:j['recipientDevice'],recipientAgreementPublicKey:j['recipientPublic'],now:at,packetGeneration:j['generation']);
    final dartOuter=LoomOuterEnvelopeV2(packetId:draft.packetId,routingHint:LoomRoutingHintV2(scope:LoomRoutingScopeV2.globalRelay,mailboxToken:draft.mailboxToken),expiresAtBucket:at.add(const Duration(days:6)),priority:LoomPriorityClassV2.normal,initialHopLimit:6,forwardingState:const LoomForwardingStateV2(hopsUsed:0,copiesRemaining:4),encryptedPayload:draft.encryptedPayload);
    File(args[1]).writeAsStringSync(jsonEncode({'outer':base64Encode(LoomEnvelopeV2Codec.encodeOuter(dartOuter)),'packet':draft.packetId,'mailbox':base64Encode(draft.mailboxToken),'ciphertext':capsule.ciphertext}));
    print('JAVA_TO_UNCHANGED_ORIGINAL_DART_LEGACY_CAPSULE_PASS');
  } finally {recipient.destroy();}
}
