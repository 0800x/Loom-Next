import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;
public final class VoiceInterop {
    private static final String AUTHORITY="example.test:443",URL="https://"+AUTHORITY+"/api/v1/attachments/att_"+"a".repeat(64);
    public static void main(String[] args)throws Exception{
        byte[] source=Files.readAllBytes(Path.of(args[1]));double[] peaks={0,0.31,1,1e-8};
        if(args[0].equals("write"))try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source)){
            String content=VerifiedFileAttachment.encodeVoice("صدای من","voice.m4a",URL,AUTHORITY,sealed,1200,peaks);
            Files.writeString(Path.of(args[2]),new JSONObject().put("clear",Base64.getEncoder().encodeToString(source)).put("content",content).put("encrypted",Base64.getEncoder().encodeToString(sealed.ciphertext())).toString());
        }else{
            JSONObject value=new JSONObject(Files.readString(Path.of(args[2])));
            try(VerifiedFileAttachment voice=VerifiedFileAttachment.parseMedia(value.getString("content"),AUTHORITY)){
                if(voice.kind()!=VerifiedFileAttachment.Kind.VOICE||voice.durationMillis()!=1200||!Arrays.equals(peaks,voice.waveform())||!"voice.m4a".equals(voice.name())||!Arrays.equals(source,MediaCipher.decrypt(voice,Base64.getDecoder().decode(value.getString("encrypted")))))throw new AssertionError("Dart voice differs");
            }
            System.out.println("Original Dart -> Java voice PASS");
        }
        Arrays.fill(source,(byte)0);
    }
}
