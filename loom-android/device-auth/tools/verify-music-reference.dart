import 'dart:convert';import 'dart:io';import 'dart:typed_data';import 'lib/encrypted_media.dart';import 'lib/message_content.dart';
Future<void> main(List<String> args) async {
 final fixture=jsonDecode(File(args[0]).readAsStringSync());final clear=base64Decode(fixture['clear']);final value=LoomMessageContent.decode(fixture['content']);final a=value.attachment;
 if(value.text!='آهنگ'||a==null||a['kind']!='audio'||a['name']!=args[2]||a['music']!=true||a['durationMs']!=1500)throw StateError('Original music descriptor mismatch');
 final opened=await LoomEncryptedMedia.decrypt(base64Decode(fixture['encrypted']),a['key'] as String,a['bytes'] as int);if(base64Encode(opened)!=base64Encode(clear))throw StateError('Original music bytes mismatch');opened.fillRange(0,opened.length,0);
 final sealed=await LoomEncryptedMedia.encrypt(Uint8List.fromList(clear));final document=LoomMessageContent(text:'آهنگ',attachment:{'kind':'audio','url':a['url'],'key':sealed.key,'bytes':clear.length,'name':args[2],'music':true,'durationMs':1500,'waveform':[0,0.31,1]});
 File(args[1]).writeAsStringSync(jsonEncode({'content':document.encode(),'encrypted':base64Encode(sealed.bytes)}));print('Java -> original Dart music PASS');clear.fillRange(0,clear.length,0);
}
