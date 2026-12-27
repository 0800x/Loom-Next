import 'dart:convert';
import 'dart:io';
import 'message_content.dart';
import 'live_location_projection.dart';

void require(bool ok,String message){if(!ok)throw StateError(message);}
class Row {final String id,sender;final int order;final Map<String,Object?>? point;Row(this.id,this.sender,this.order,this.point);}
void main(List<String> args){
  final fixture=jsonDecode(File(args[0]).readAsStringSync()) as Map<String,dynamic>;
  const now=1893456000000, until=now+900000, session='AbcdEfghIJKLmnOPqrstUVWXyz012345';
  final staticPoint=LoomMessageContent.decode(fixture['static'] as String);
  final start=LoomMessageContent.decode(fixture['start'] as String), update=LoomMessageContent.decode(fixture['update'] as String), stop=LoomMessageContent.decode(fixture['stop'] as String);
  require(staticPoint.location!['lat']==35.8327&&staticPoint.location!['lon']==50.9916&&staticPoint.text=='نقطه 🌿','Java static point mismatch');
  require(start.location!['session']==session&&start.location!['until']==until&&start.location!['stopped']==false,'Java live start mismatch');
  require(update.location!['at']==now+30000&&update.location!['lat']==35.1,'Java live update mismatch');
  require(stop.location!['stopped']==true&&stop.location!['at']==until+1000,'Java late terminal mismatch');
  final projected=projectLoomLiveLocations<Row>([
    Row('later','alice',4,update.location), Row('first','alice',2,start.location), Row('ordinary','alice',3,null), Row('foreign','bob',6,{...start.location!,'lat':40.0,'at':now+32000}), Row('stop','alice',7,stop.location), Row('delayed','alice',8,{...update.location!,'at':until+3000}), Row('extended','alice',9,{...update.location!,'until':until+1000}),
  ],location:(r)=>r.point,sender:(r)=>r.sender,compare:(a,b)=>a.order.compareTo(b.order),merge:(a,b)=>Row(a.id,a.sender,a.order,b.point));
  require(projected.map((r)=>r.id).join(',')=='first,ordinary,foreign','Original anchor/other sender mismatch');
  require(projected.first.point!['stopped']==true&&projected.first.point!['until']==until,'Original terminal/no expiry extension mismatch');
  final dartStatic=LoomMessageContent(text:'نقطه 🌿',location:{'lat':35.8327,'lon':50.9916,'at':now});
  final dartStart=LoomMessageContent(location:{'lat':35.0,'lon':51.0,'at':now,'session':session,'until':until,'stopped':false});
  final dartUpdate=LoomMessageContent(location:{...dartStart.location!,'lat':35.1,'lon':51.2,'at':now+30000});
  final dartStop=LoomMessageContent(location:{...dartUpdate.location!,'at':until+1000,'stopped':true});
  final dartForward=LoomMessageContent(location:dartUpdate.location,forwarded:true);
  File(args[1]).writeAsStringSync(jsonEncode({'static':dartStatic.encode(),'start':dartStart.encode(),'update':dartUpdate.encode(),'stop':dartStop.encode(),'forward':dartForward.encode()}));
  print('JAVA_TO_UNCHANGED_ORIGINAL_DART_LOCATION_PASS');
  print('UNCHANGED_ORIGINAL_DART_LOCATION_FOLD_PASS');
}
