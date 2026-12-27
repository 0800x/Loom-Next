package io.loom.next.auth;
import java.nio.file.*;
import java.util.Base64;
import org.json.JSONObject;

/** CLI interoperability harness for test-only fixtures. Never prints keys or clear data. */
public final class MediaInterop {
    public static void main(String[] args)throws Exception {
        JSONObject fixture=new JSONObject(Files.readString(Path.of(args[0])));
        byte[] clear=Base64.getDecoder().decode(fixture.getString("clear"));
        String authority=fixture.getString("authority");
        if(args.length==2){
            try(MediaCipher.Sealed sealed=MediaCipher.encrypt(clear)){
                String content=VerifiedFileAttachment.encode("caption فارسی","سند 📎.txt",
                    "https://"+authority+"/api/v1/attachments/att_"+"5a".repeat(32),authority,sealed);
                JSONObject out=new JSONObject().put("content",content)
                    .put("encrypted",Base64.getEncoder().encodeToString(sealed.ciphertext()));
                Files.writeString(Path.of(args[1]),out.toString());
            }
        }else{
            JSONObject envelope=new JSONObject(Files.readString(Path.of(args[1])));
            try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parse(envelope.getString("content"),authority)){
                byte[] opened=MediaCipher.decrypt(descriptor,Base64.getDecoder().decode(envelope.getString("encrypted")));
                if(!java.util.Arrays.equals(clear,opened)||!"caption فارسی".equals(descriptor.caption())||!"سند 📎.txt".equals(descriptor.name()))
                    throw new AssertionError("Dart->Java mismatch");
                java.util.Arrays.fill(opened,(byte)0);
                System.out.println("Original Dart->Java media PASS");
            }
        }
        java.util.Arrays.fill(clear,(byte)0);
    }
}
