import 'dart:convert';import 'dart:io';import 'dart:typed_data';import 'lib/encrypted_media.dart';import 'lib/message_content.dart';
Future<void> main(List<String> args) async {
 final fixture=jsonDecode(File(args[0]).readAsStringSync());final clear=base64Decode(fixture['clear']);final value=LoomMessageContent.decode(fixture['content']);final a=value.attachment;
 if(value.text!='ویدیو'||a==null||a['kind']!='video'||a['name']!=args[2]||a['width']!=128||a['height']!=96||a['durationMs']!=1500)throw StateError('Original video descriptor mismatch');
 final opened=await LoomEncryptedMedia.decrypt(base64Decode(fixture['encrypted']),a['key'] as String,a['bytes'] as int);if(base64Encode(opened)!=base64Encode(clear))throw StateError('Original video bytes mismatch');opened.fillRange(0,opened.length,0);
 final sealed=await LoomEncryptedMedia.encrypt(Uint8List.fromList(clear));final document=LoomMessageContent(text:'ویدیو',attachment:{'kind':'video','url':a['url'],'key':sealed.key,'bytes':clear.length,'name':args[2],'width':128,'height':96,'durationMs':1500});
 File(args[1]).writeAsStringSync(jsonEncode({'content':document.encode(),'encrypted':base64Encode(sealed.bytes)}));print('Java -> original Dart video PASS');clear.fillRange(0,clear.length,0);
}
