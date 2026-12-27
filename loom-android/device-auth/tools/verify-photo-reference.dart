import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'lib/encrypted_media.dart';
import 'lib/message_content.dart';

Future<void> main(List<String> args) async {
  final fixture=jsonDecode(File(args[0]).readAsStringSync());
  final clear=base64Decode(fixture['clear']);
  final value=LoomMessageContent.decode(fixture['content']);
  final a=value.attachment;
  if(value.text!='عکس'||a==null||a['kind']!='image'||a['mime']!='image/png'||a['width']!=1||a['height']!=1)throw StateError('Original static image descriptor mismatch');
  final opened=await LoomEncryptedMedia.decrypt(base64Decode(fixture['encrypted']),a['key'] as String,a['bytes'] as int);
  if(base64Encode(opened)!=base64Encode(clear))throw StateError('Original static image decrypt mismatch');
  opened.fillRange(0,opened.length,0);
  final sealed=await LoomEncryptedMedia.encrypt(Uint8List.fromList(clear));
  final document=LoomMessageContent(text:'عکس',attachment:{
    'kind':'image','url':a['url'],'key':sealed.key,'bytes':clear.length,
    'mime':'image/png','width':1,'height':1,'animated':false,'cover32':base64Encode(clear),
  });
  File(args[1]).writeAsStringSync(jsonEncode({'content':document.encode(),'encrypted':base64Encode(sealed.bytes)}));
  print('Java -> original Dart static photo PASS');
  clear.fillRange(0,clear.length,0);
}
