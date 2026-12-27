package io.loom.next.auth;
import org.json.JSONObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Arrays;

public final class PhotoInterop {
    private static final String AUTHORITY="node.example:8443";
    private static final String URL="https://"+AUTHORITY+"/api/v1/attachments/att_"+"a".repeat(64);
    private static final byte[] PNG=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
    public static void main(String[] args)throws Exception{
        if(args.length!=2)throw new IllegalArgumentException("write|read PATH");
        if("write".equals(args[0]))try(MediaCipher.Sealed sealed=MediaCipher.encrypt(PNG)){
            JSONObject value=new JSONObject().put("clear",Base64.getEncoder().encodeToString(PNG))
                .put("content",VerifiedFileAttachment.encodePhoto("عکس",URL,AUTHORITY,sealed,"image/png",1,1))
                .put("encrypted",Base64.getEncoder().encodeToString(sealed.ciphertext()));
            Files.writeString(Path.of(args[1]),value.toString());
        }else if("read".equals(args[0])){
            JSONObject value=new JSONObject(Files.readString(Path.of(args[1])));
            try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(value.getString("content"),AUTHORITY)){
                byte[] clear=MediaCipher.decrypt(descriptor,Base64.getDecoder().decode(value.getString("encrypted")));
                try{if(descriptor.kind()!=VerifiedFileAttachment.Kind.PHOTO||!Arrays.equals(PNG,clear)||!"image/png".equals(descriptor.mime())||
                    descriptor.width()!=1||descriptor.height()!=1||!"عکس".equals(descriptor.caption()))throw new AssertionError("Original Dart static photo mismatch");}
                finally{Arrays.fill(clear,(byte)0);}
            }
            System.out.println("Original Dart -> Java static photo PASS");
        }else throw new IllegalArgumentException("unknown command");
    }
}
