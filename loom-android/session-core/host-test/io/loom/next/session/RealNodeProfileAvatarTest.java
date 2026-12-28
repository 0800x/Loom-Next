package io.loom.next.session;
import io.loom.next.auth.*;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.transport.NodeTransport;
import java.io.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import javax.net.ssl.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual original staging Node only; synthetic normalized ARGB pixels. */
public final class RealNodeProfileAvatarTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final class Person {
        final byte[] root=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();
        final AccountIdentity key=AccountIdentity.fromEntropy(root);final AccountApi.Session session;final VerifiedDevice local;
        Person(AccountApi api,String label)throws Exception{String name=label+UUID.randomUUID().toString().replace("-","").substring(0,12);AccountApi.Registration r=api.register(name,label,"disposable-avatar-"+UUID.randomUUID(),"CI device",key);assertNotNull(r.session);DeviceBundle bundle=DeviceBundle.create(root,sign,agree,r.session.deviceId,"CI device",System.currentTimeMillis());session=api.refresh(r.session,api.publishInitialBundle(r.session,bundle,sign),sign);local=VerifiedDevice.verify(new JSONObject(new String(bundle.wireBytes(),java.nio.charset.StandardCharsets.UTF_8)),key.identityId,key.publicKey);}
        ProfileApi profile(DiscoveryVerifier.Verified n){return new ProfileApi(n,n.nodeId,session,key.publicKey,local,sign);}
    }
    private static int[] pixels(int side,int seed){int[] p=new int[side*side];Random r=new Random(seed);for(int i=0;i<p.length;i++)p[i]=r.nextInt();return p;}
    private static void assertPixels(ProfileApi.PublicAvatar avatar,int side,int[] expected,int color)throws Exception{
        assertTrue(avatar.published);assertTrue(avatar.hasPhoto);assertEquals(color,avatar.color);assertEquals(side,avatar.width);assertEquals(side,avatar.height);
        byte[] bytes=avatar.pngBytes(),before=bytes.clone();bytes[0]^=1;assertArrayEquals(before,avatar.pngBytes());
        BufferedImage decoded=ImageIO.read(new ByteArrayInputStream(before));assertNotNull(decoded);assertArrayEquals(expected,decoded.getRGB(0,0,side,side,null,0,side));
    }
    @Test public void ownPublicAvatarAndExactPinnedPeerReadWithUncertainResponse()throws Exception{
        assertEquals(ORIGIN,System.getenv("LOOM_TEST_NODE_URL"));KeyStore trust=KeyStore.getInstance("PKCS12");try(InputStream in=Files.newInputStream(Path.of(System.getenv("LOOM_TEST_NODE_TRUSTSTORE")))){trust.load(in,"changeit".toCharArray());}TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(trust);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,tm.getTrustManagers(),null);SSLSocketFactory before=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try{JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));DiscoveryVerifier.Verified node=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));AccountApi api=new AccountApi(node,node.nodeId);Person a=new Person(api,"alice"),b=new Person(api,"bob");
            try(ProfileApi ap=a.profile(node);ProfileApi bp=b.profile(node);ChatApi ac=new ChatApi(node,node.nodeId,a.session,a.sign)){
                ProfileApi.Snapshot original=ap.read(),bob=bp.read();assertNull(original.revision);assertFalse(original.hasAvatar);assertEquals("alice",original.displayName);
                ProfileApi.PublicAvatar absent=bp.readPinnedLocalPeerAvatar(a.session.address,a.key.identityId,a.key.publicKey,node.nodeId);assertFalse(absent.published);assertFalse(absent.hasPhoto);assertEquals(-1,absent.color);assertNull(absent.pngBytes());
                assertThrows(SecurityException.class,()->ap.updatePublicAvatar(bob,0,1,new int[]{0}));
                assertThrows(IllegalArgumentException.class,()->ap.updatePublicAvatar(original,1,257,new int[1]));
                assertThrows(IllegalArgumentException.class,()->ap.updatePublicAvatar(original,6,1,new int[1]));
                int[] p=pixels(256,18);ProfileApi.Snapshot set=ap.updatePublicAvatar(original,4,256,p);assertEquals(original.displayName,set.displayName);assertNotNull(set.revision);assertPixels(set.publicAvatar(),256,p,4);
                assertPixels(bp.readPinnedLocalPeerAvatar(a.session.address,a.key.identityId,a.key.publicKey,node.nodeId),256,p,4);
                assertThrows(SecurityException.class,()->bp.readPinnedLocalPeerAvatar(a.session.address,b.key.identityId,b.key.publicKey,node.nodeId));
                assertThrows(SecurityException.class,()->bp.readPinnedLocalPeerAvatar(a.session.address,a.key.identityId,a.key.publicKey,"node:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"));
                assertThrows(SecurityException.class,()->bp.readPinnedLocalPeerAvatar("@remote:untrusted.example",a.key.identityId,a.key.publicKey,node.nodeId));
                assertThrows(ProfileApi.StaleProfileException.class,()->ap.removePublicAvatar(original,0));
                ProfileApi.Snapshot tint=ap.updatePublicAvatarColor(set,2);assertNotEquals(set.revision,tint.revision);assertArrayEquals(set.publicAvatar().pngBytes(),tint.publicAvatar().pngBytes());assertPixels(tint.publicAvatar(),256,p,2);
                ProfileApi.Snapshot noOp=ap.updatePublicAvatarColor(tint,2);assertEquals(tint.revision,noOp.revision);
                ProfileApi.Snapshot name=ap.updateDisplayName(tint,"امیر 🌱");assertArrayEquals(tint.publicAvatar().pngBytes(),name.publicAvatar().pngBytes());assertEquals("امیر 🌱",name.displayName);
                int[] smaller=pixels(7,19);ProfileApi.Snapshot replacement=ap.updatePublicAvatar(name,1,7,smaller);assertPixels(replacement.publicAvatar(),7,smaller,1);assertEquals(name.displayName,replacement.displayName);
                Path flag=Path.of(System.getenv("LOOM_TEST_PROFILE_DROP_FLAG"));Files.writeString(flag,"replace-next-profile-response");int[] uncertain=pixels(8,42);
                assertThrows(ProfileApi.UncertainUpdateException.class,()->ap.updatePublicAvatar(replacement,5,8,uncertain));
                assertTrue(Files.isRegularFile(Path.of(flag+".consumed")));assertFalse(Files.exists(flag));
                ProfileApi.Snapshot after=ap.read();assertNotEquals(replacement.revision,after.revision);assertPixels(after.publicAvatar(),8,uncertain,5);
                assertThrows(ProfileApi.StaleProfileException.class,()->ap.updatePublicAvatar(replacement,0,1,new int[]{0}));
                ProfileApi.Snapshot removed=ap.removePublicAvatar(after,3);assertEquals(after.displayName,removed.displayName);assertFalse(removed.hasAvatar);assertEquals(3,removed.avatarColor);assertNull(removed.publicAvatar().pngBytes());
                ProfileApi.PublicAvatar peer=bp.readPinnedLocalPeerAvatar(a.session.address,a.key.identityId,a.key.publicKey,node.nodeId);assertTrue(peer.published);assertFalse(peer.hasPhoto);assertEquals(3,peer.color);
                ProfileApi.Snapshot bobAfter=bp.read();assertEquals(bob.displayName,bobAfter.displayName);assertEquals(bob.revision,bobAfter.revision);assertFalse(bobAfter.hasAvatar);
                ac.revokeCurrentDevice();assertThrows(Exception.class,()->ap.updatePublicAvatar(removed,1,1,new int[]{0}));
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(before);}
        System.out.println("\nACTUAL_PUBLIC_AVATAR_PINNED_PEER_UNCERTAIN_WRITE_PASS");
    }
}
