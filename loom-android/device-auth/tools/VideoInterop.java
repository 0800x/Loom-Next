import io.loom.next.auth.*;import java.nio.file.*;import java.util.*;import org.json.*;
public class VideoInterop {
 public static void main(String[] args)throws Exception{byte[] clear=Files.readAllBytes(Path.of(args[1]));String authority="example.test:443",url="https://"+authority+"/api/v1/attachments/att_"+"a".repeat(64);String name=Path.of(args[1]).getFileName().toString();
  if(args[0].equals("encode")){try(MediaCipher.Sealed s=MediaCipher.encrypt(clear)){String content=VerifiedFileAttachment.encodeVideo("ویدیو",name,url,authority,s,128,96,1500);Files.writeString(Path.of(args[2]),new JSONObject().put("clear",Base64.getEncoder().encodeToString(clear)).put("content",content).put("encrypted",Base64.getEncoder().encodeToString(s.ciphertext())).toString());}}
  else{JSONObject v=new JSONObject(Files.readString(Path.of(args[2])));try(VerifiedFileAttachment a=VerifiedFileAttachment.parseMedia(v.getString("content"),authority)){if(a.kind()!=VerifiedFileAttachment.Kind.VIDEO||a.width()!=128||a.height()!=96||a.durationMillis()!=1500||!a.name().equals(name)||!Arrays.equals(clear,MediaCipher.decrypt(a,Base64.getDecoder().decode(v.getString("encrypted")))))throw new AssertionError("Dart video mismatch");}System.out.println("Original Dart -> Java video PASS");}
 }
}
