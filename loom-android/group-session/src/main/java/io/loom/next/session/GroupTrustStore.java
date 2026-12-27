/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.content.Context;
import io.loom.next.auth.VerifiedDevice;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Group trust reuses the already confirmed direct root, but requires a separate explicit
 * exact-device confirmation. Never modifies the direct chat vault or trusts a group roster
 * to create a contact pin. All access occurs inside the real account group credential lease. */
final class GroupTrustStore implements LoomGroupWorker.Pins {
    private static final int MAX_PINS=256;
    private final Context context;private final AccountApi.Session session;private final KeystoreVault vault;private final String scope;
    GroupTrustStore(Context context,AccountApi.Session s)throws Exception{
        this.context=context.getApplicationContext();session=s;scope=s.nodeId+"\n"+s.accountId+"\n"+s.identityId+"\n"+s.deviceId;
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8));StringBuilder name=new StringBuilder("gp-");for(int i=0;i<16;i++)name.append(String.format(Locale.ROOT,"%02x",digest[i]&255));
        vault=new KeystoreVault(this.context,name.toString(),"LoomNextGroupTrust-v1\n"+scope,512*1024);
    }
    private JSONObject read()throws Exception{
        byte[] data=vault.load();if(data==null)return new JSONObject().put("version",1).put("scope",scope).put("devices",new JSONObject());
        try{JSONObject root=new JSONObject(new String(data,StandardCharsets.UTF_8));if(root.getInt("version")!=1||!scope.equals(root.getString("scope"))||root.getJSONObject("devices").length()>MAX_PINS)throw new SecurityException("Group trust scope mismatch");return root;}finally{Arrays.fill(data,(byte)0);}
    }
    private EncryptedChatStore.ConfirmedIdentityPin directPin(String address)throws Exception{
        EncryptedChatStore.ConfirmedIdentityPin p=EncryptedChatStore.confirmedIdentityPin(context,session,address);if(p==null)throw new SecurityException("Confirm this contact identity in Contacts first");return p;
    }
    @Override public LoomGroupWorker.PeerPin confirmed(String deviceId)throws Exception{
        JSONObject saved=read().getJSONObject("devices").optJSONObject(deviceId);if(saved==null)return null;
        LoomGroupWorker.PeerPin pin=LoomGroupWorker.PeerPin.restoreConfirmed(saved);if(!deviceId.equals(pin.deviceId))throw new SecurityException("Stored group device mismatch");
        EncryptedChatStore.ConfirmedIdentityPin root=directPin(pin.address);if(!root.identityId.equals(pin.identityId)||!root.publicKey.equals(pin.rootPublicKey)||!root.nodeId.equals(session.nodeId))throw new SecurityException("Confirmed contact root changed");return pin;
    }
    static final class Candidate {
        final String scope,address,displayName,identityFingerprint,deviceFingerprint;final LoomGroupWorker.PeerPin pin;final boolean alreadyConfirmed;
        Candidate(String s,ChatApi.Peer p,VerifiedDevice d,boolean confirmed){scope=s;address=p.address;displayName=p.displayName;identityFingerprint=p.fingerprint;deviceFingerprint=d.fingerprint;pin=new LoomGroupWorker.PeerPin(p,d);alreadyConfirmed=confirmed;}
    }
    List<Candidate> inspect(ChatApi chat,String address)throws Exception{
        EncryptedChatStore.ConfirmedIdentityPin expected=directPin(address);ChatApi.Peer peer=chat.resolvePeer(address);expected.require(peer);
        if(peer.identityId.equals(session.identityId))throw new SecurityException("Choose a different confirmed contact");
        List<Candidate> result=new ArrayList<>();for(VerifiedDevice device:peer.devices){LoomGroupWorker.PeerPin old=confirmed(device.deviceId);boolean verified=old!=null&&same(old,new LoomGroupWorker.PeerPin(peer,device));result.add(new Candidate(scope,peer,device,verified));}return result;
    }
    static boolean same(LoomGroupWorker.PeerPin a,LoomGroupWorker.PeerPin b){return a.address.equals(b.address)&&a.identityId.equals(b.identityId)&&a.rootPublicKey.equals(b.rootPublicKey)&&a.deviceId.equals(b.deviceId)&&a.deviceSigningKey.equals(b.deviceSigningKey)&&a.deviceAgreementKey.equals(b.deviceAgreementKey)&&a.deviceFingerprint.equals(b.deviceFingerprint);}
    String confirm(ChatApi chat,Candidate userSelected)throws Exception{
        if(userSelected==null||!scope.equals(userSelected.scope))throw new SecurityException("Stale group device choice");EncryptedChatStore.ConfirmedIdentityPin expected=directPin(userSelected.address);
        ChatApi.Peer fresh=chat.resolvePeer(userSelected.address);expected.require(fresh);LoomGroupWorker.PeerPin verified=new LoomGroupWorker.PeerPin(fresh,fresh.requireDevice(userSelected.pin.deviceId));
        if(!same(userSelected.pin,verified)||!userSelected.identityFingerprint.equals(fresh.fingerprint))throw new SecurityException("Device keys changed while confirming; re-open device list");
        JSONObject root=read(),devices=root.getJSONObject("devices"),old=devices.optJSONObject(verified.deviceId);
        if(old!=null){if(!same(LoomGroupWorker.PeerPin.restoreConfirmed(old),verified))throw new SecurityException("Previously confirmed device key changed; choose new device");return verified.deviceId;}
        if(devices.length()>=MAX_PINS)throw new IllegalStateException("Group trust store full");devices.put(verified.deviceId,verified.confirmedRecord());byte[] clear=root.toString().getBytes(StandardCharsets.UTF_8);try{vault.save(clear);}finally{Arrays.fill(clear,(byte)0);}return verified.deviceId;
    }
}
