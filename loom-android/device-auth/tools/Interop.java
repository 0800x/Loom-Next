package io.loom.next.auth;
import java.nio.file.*;
import java.util.List;
import org.json.JSONObject;
public class Interop {
    public static void main(String[] args) throws Exception {
        JSONObject vector=new JSONObject(Files.readString(Path.of(args[0])));
        JSONObject a=vector.getJSONObject("alice"),b=vector.getJSONObject("bob");
        VerifiedDevice alice=VerifiedDevice.verify(a.getJSONObject("bundle"),a.getJSONObject("bundle").getString("identityId"),a.getString("identityPublicKey"));
        VerifiedDevice bob=VerifiedDevice.verify(b.getJSONObject("bundle"),b.getJSONObject("bundle").getString("identityId"),b.getString("identityPublicKey"));
        byte[] aSign=DirectWire.b64(a.getString("signingSeed"),32,32),bAgr=DirectWire.b64(b.getString("agreementSeed"),32,32);
        String text=vector.getString("text"),address=vector.getString("address"),reply=vector.getString("reply");
        if(args.length==2){
            String enc=DirectMessageCodec.encrypt(address,alice,aSign,bob.identityId,List.of(bob,alice),text,reply);
            Files.writeString(Path.of(args[1]),enc);
        } else {
            String actual=DirectMessageCodec.decrypt(Files.readString(Path.of(args[1])),address,alice,bob,bAgr,alice.identityId,reply);
            if(!text.equals(actual))throw new AssertionError("Dart->Java mismatch");
            System.out.println("Dart->Java PASS");
        }
    }
}
