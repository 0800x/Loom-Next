import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'lib/encrypted_media.dart';
import 'lib/message_content.dart';

Future<void> main(List<String> args) async {
  final fixture=jsonDecode(File(args[0]).readAsStringSync());
  final java=jsonDecode(File(args[1]).readAsStringSync());
  final clear=base64Decode(fixture['clear']);
  for(final envelope in [fixture,java]){
    final document=LoomMessageContent.decode(envelope['content']);
    final a=document.attachment;
    if(document.text!='caption فارسی'||a==null||a['kind']!='file'||a['name']!='سند 📎.txt')throw StateError('Original Dart content parse mismatch');
    final opened=await LoomEncryptedMedia.decrypt(base64Decode(envelope['encrypted']),a['key'] as String,a['bytes'] as int);
    if(base64Encode(opened)!=base64Encode(clear))throw StateError('Original Dart decrypt mismatch');
    opened.fillRange(0,opened.length,0);
  }
  print('Independent Python->original Dart and Java->original Dart media PASS');
  final sealed=await LoomEncryptedMedia.encrypt(Uint8List.fromList(clear));
  final document=LoomMessageContent(text:'caption فارسی',attachment:{
    'kind':'file',
    'url':'https://${fixture["authority"]}/api/v1/attachments/att_${List.filled(32,"5a").join()}',
    'key':sealed.key,'bytes':clear.length,'name':'سند 📎.txt',
  });
  File(args[2]).writeAsStringSync(jsonEncode({'content':document.encode(),'encrypted':base64Encode(sealed.bytes)}));
  clear.fillRange(0,clear.length,0);
}
