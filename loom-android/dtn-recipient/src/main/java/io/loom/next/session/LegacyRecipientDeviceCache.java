/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.content.Context;
import android.os.SystemClock;
import io.loom.next.auth.VerifiedDevice;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Conservative encrypted previous LOCAL directory observation. NOT current
 * revocation proof. Usable for speculative candidate only, never ordinary
 * online sends or custody handoff. Cache lifetime is this live worker object:
 * reopening, process death or reboot requires fresh authenticated observation.
 * This intentionally declines ambiguous trusted-time/rollback across restart.
 * Every definitive home lookup/revocation must invalidate or replace its
 * observation before further candidate processing; no app activation here. */
final class LegacyRecipientDeviceCache {
    static final long MAX_AGE_MS=24L*60*60*1000,MAX_CLOCK_SKEW_MS=120_000L;
    static final int MAX_BYTES=256*1024,MAX_PEERS=32,MAX_DEVICES=16;
    interface TimeSource { long wall(); long monotonic(); }
    private final KeystoreVault vault;private final AccountApi.Session scope;
    private final EncryptedChatStore store;private final BooleanSupplier current;private final TimeSource time;
    private final String generation=UUID.randomUUID().toString();
    private boolean poisoned;
    LegacyRecipientDeviceCache(Context context,AccountApi.Session scope,EncryptedChatStore store,BooleanSupplier current)throws Exception{
        this(new KeystoreVault(context,namespace(scope),"LoomNextLegacyRecipientCache-v1:"+scope.nodeId+":"+scope.accountId+":"+scope.identityId+":"+scope.deviceId,MAX_BYTES),scope,store,current,
            new TimeSource(){public long wall(){return System.currentTimeMillis();}public long monotonic(){return SystemClock.elapsedRealtime();}});
    }
    LegacyRecipientDeviceCache(KeystoreVault vault,AccountApi.Session scope,EncryptedChatStore store,BooleanSupplier current,TimeSource time)throws Exception{
        this.vault=vault;this.scope=scope;this.store=store;this.current=current;this.time=time;requireScope();
        // Fresh lifetime: old encrypted snapshots are never accepted across
        // process/object restart; validate existing key custody before replacing.
        byte[] old=vault.load();if(old!=null)Arrays.fill(old,(byte)0);
        write(new JSONObject().put("v",1).put("generation",generation).put("peers",new JSONObject()));
    }
    private static String namespace(AccountApi.Session scope)throws Exception{
        byte[] d=MessageDigest.getInstance("SHA-256").digest((scope.nodeId+"\n"+scope.accountId+"\n"+scope.identityId+"\n"+scope.deviceId).getBytes(StandardCharsets.UTF_8));StringBuilder s=new StringBuilder("legacy-recipient-");for(int i=0;i<12;i++)s.append(String.format(java.util.Locale.ROOT,"%02x",d[i]&255));return s.toString();
    }
    private void requireScope()throws Exception{
        if(poisoned||current==null||!current.getAsBoolean()){poisoned=true;throw new SecurityException("Recipient cache retired");}
        store.requireRecipientCandidateScope(scope);
    }
    synchronized void requireCandidateScope(AccountApi.Session candidate,EncryptedChatStore writer)throws Exception{
        requireScope();if(writer!=store||candidate==null||!scope.nodeId.equals(candidate.nodeId)||!scope.accountId.equals(candidate.accountId)||!scope.identityId.equals(candidate.identityId)||!scope.deviceId.equals(candidate.deviceId)||!scope.address.equals(candidate.address))throw new SecurityException("Recipient cache scope mismatch");
    }
    /** Irreversible worker retirement; no subsequent acceptance from this lifetime. */
    synchronized void retire(){poisoned=true;}
    private boolean local(String address){int a=scope.address.indexOf(':',1),b=address==null?-1:address.indexOf(':',1);return a>0&&b>0&&!scope.address.equals(address)&&scope.address.substring(a+1).equals(address.substring(b+1));}
    private JSONObject read()throws Exception{
        requireScope();byte[] raw=null;
        try{raw=vault.load();if(raw==null)throw new SecurityException("Recipient cache unavailable");JSONObject r=new JSONObject(new String(raw,StandardCharsets.UTF_8));if(r.length()!=3||r.getInt("v")!=1||!generation.equals(r.getString("generation"))||r.getJSONObject("peers").length()>MAX_PEERS)throw new SecurityException("Recipient cache lifetime changed");return r;}
        catch(Exception failure){poisoned=true;throw failure;}finally{if(raw!=null)Arrays.fill(raw,(byte)0);}
    }
    private void write(JSONObject next)throws Exception{
        requireScope();byte[] raw=next.toString().getBytes(StandardCharsets.UTF_8);
        try{if(raw.length>MAX_BYTES)throw new SecurityException("Recipient cache bound");vault.save(raw);requireScope();}
        catch(Exception failure){poisoned=true;throw failure;}finally{Arrays.fill(raw,(byte)0);}
    }
    synchronized void invalidate(String address)throws Exception{
        JSONObject r=read();if(r.getJSONObject("peers").remove(address)!=null)write(r);
    }
    synchronized void invalidateAll()throws Exception{
        JSONObject r=read();r.put("peers",new JSONObject());write(r);
    }
    /** Fresh exact home Node resolve, only on the ordinary network/direct worker.
     * Remove stale observation BEFORE any network attempt (even transient failure).
     * No supplied caller bundle can masquerade as an authenticated observation. */
    synchronized ChatApi.Peer observeFromHome(ChatApi api,String address)throws Exception{
        requireScope();if(!local(address))throw new SecurityException("Nonlocal recipient cache observation");
        invalidate(address);JSONObject pin=store.pinFor(address);
        if(pin==null||!address.equals(pin.getString("address"))||!scope.nodeId.equals(pin.getString("node")))throw new SecurityException("Unknown local pinned contact");
        ChatApi.Peer peer=api.resolvePeer(address);
        if(!scope.nodeId.equals(peer.nodeId)||!address.equals(peer.address)||!pin.getString("identity").equals(peer.identityId)||!pin.getString("publicKey").equals(peer.publicKey))throw new SecurityException("Observed identity/node changed");
        // Resolve returns actual active devices; full replacement removes revoked
        // devices immediately. Empty directory intentionally leaves no observation.
        if(peer.devices.isEmpty()||peer.devices.size()>MAX_DEVICES)return peer;
        JSONArray bundles=new JSONArray();HashSet<String> seen=new HashSet<>();
        for(VerifiedDevice d:peer.devices){VerifiedDevice verified=VerifiedDevice.verify(new JSONObject(d.signedBundleForCustody()),peer.identityId,peer.publicKey);if(!d.fingerprint.equals(verified.fingerprint)||!seen.add(verified.deviceId))throw new SecurityException("Invalid device observation");bundles.put(new JSONObject(verified.signedBundleForCustody()));}
        long wall=time.wall(),mono=time.monotonic();if(wall<=0||mono<0)throw new SecurityException("Unusable observation clock");
        JSONObject record=read(),peers=record.getJSONObject("peers");
        Iterator<String> keys=peers.keys();java.util.List<String> expired=new java.util.ArrayList<>();while(keys.hasNext()){String k=keys.next();if(!fresh(peers.getJSONObject(k),wall,mono))expired.add(k);}for(String k:expired)peers.remove(k);
        if(peers.length()>=MAX_PEERS)return peer;
        peers.put(address,new JSONObject().put("address",address).put("node",scope.nodeId).put("identity",peer.identityId).put("root",peer.publicKey).put("wall",wall).put("mono",mono).put("bundles",bundles));
        // Cache capacity is conservative: refuse new observation, never evict a
        // different valid observation merely to fit an unsolicited candidate.
        if(record.toString().getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)return peer;
        write(record);return peer;
    }
    private static boolean fresh(JSONObject row,long wall,long mono)throws Exception{
        long w=row.getLong("wall"),m=row.getLong("mono");if(w<=0||m<0||wall<w||mono<m)return false;
        long dw=wall-w,dm=mono-m;return dw<=MAX_AGE_MS&&dm<=MAX_AGE_MS&&Math.abs(dw-dm)<=MAX_CLOCK_SKEW_MS;
    }
    /** Previous observation only; actual device revocation may have occurred
     * during disconnection. It authorizes no visible trusted message or receipt. */
    synchronized VerifiedDevice require(String address,String identity,String root,String node,String device)throws Exception{
        requireScope();if(!local(address)||!scope.nodeId.equals(node))return null;
        JSONObject currentPin=store.pinFor(address);
        if(currentPin==null||!address.equals(currentPin.getString("address"))||!identity.equals(currentPin.getString("identity"))||!root.equals(currentPin.getString("publicKey"))||!node.equals(currentPin.getString("node"))){invalidate(address);return null;}
        JSONObject r=read(),row=r.getJSONObject("peers").optJSONObject(address);if(row==null)return null;
        if(!fresh(row,time.wall(),time.monotonic())||row.length()!=7||!address.equals(row.getString("address"))||!identity.equals(row.getString("identity"))||!root.equals(row.getString("root"))||!node.equals(row.getString("node"))){invalidate(address);return null;}
        JSONArray bundles=row.getJSONArray("bundles");if(bundles.length()<1||bundles.length()>MAX_DEVICES)throw new SecurityException("Invalid device observation bounds");
        VerifiedDevice result=null;HashSet<String> seen=new HashSet<>();for(int i=0;i<bundles.length();i++){VerifiedDevice d=VerifiedDevice.verify(bundles.getJSONObject(i),identity,root);if(!seen.add(d.deviceId))throw new SecurityException("Restored duplicate device");if(device.equals(d.deviceId))result=d;}
        requireScope();return result;
    }
}
