package io.loom.next.session;

import android.content.Context;
import io.loom.next.dtn.DtnCustody;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** An actual accepted Direct-v1 packet transaction in scoped durable DTN
 * custody. This is not a recipient delivery or an offline send route.
 * Call only after explicit store/carry consent, while the actual HTTP receipt
 * capability remains in-process. No recovery of accepted proof from a local
 * status label, no automatic radio or gateway. */
public final class DtnAcceptedMirrorCustody {
    private DtnAcceptedMirrorCustody(){}
    public static final class Result {
        public final int newlyStored,existing;
        private Result(int n,int e){newlyStored=n;existing=e;}
    }
    public static Result stage(Context context,AccountEnrollment enrollment,boolean explicitStoreCarryConsent,
            ChatApi api,AccountApi.Session acceptedScope,ChatApi.PendingMessage pending,ChatApi.SendReceipt receipt,
            LegacyDtnBridge.Pin ownPin,LegacyDtnBridge.Pin peerPin,long now)throws Exception {
        if(!explicitStoreCarryConsent)throw new SecurityException("Explicit DTN store/carry consent required");
        Objects.requireNonNull(acceptedScope);Objects.requireNonNull(receipt);receipt.requireExactAccepted(pending,acceptedScope);
        try(AccountEnrollment.GroupDeviceContext lease=enrollment.openLocalDtnDeviceContext()){
            lease.requireCurrent();AccountApi.Session current=lease.device.session;
            DtnCustody.Scope scope=new DtnCustody.Scope(current.nodeId,current.accountId,current.identityId,current.deviceId);
            if(!scope.equals(new DtnCustody.Scope(acceptedScope.nodeId,acceptedScope.accountId,acceptedScope.identityId,acceptedScope.deviceId))||
                !current.address.equals(acceptedScope.address))throw new SecurityException("Accepted mirror enrollment has changed");
            try(DtnCustody custody=DtnCustody.open(context,scope,request->scope.equals(request)&&lease.current())){
                Result result=persistAccepted(custody,api,acceptedScope,pending,receipt,ownPin,peerPin,now);lease.requireCurrent();return result;
            }
        }
    }
    /** Internal seam with caller-owned live custody. Production enters through
     * the enrollment-bound stage() above. Existing terminal tombstones and
     * prepared reservations never restart or replenish source copy counts. */
    static Result persistAccepted(DtnCustody custody,ChatApi api,AccountApi.Session scope,ChatApi.PendingMessage pending,
            ChatApi.SendReceipt receipt,LegacyDtnBridge.Pin ownPin,LegacyDtnBridge.Pin peerPin,long now)throws Exception {
        int added=0,reused=0;
        List<LegacyDtnBridge.Outbound> mirrors=LegacyDtnBridge.mirrorAccepted(api,scope,pending,receipt,ownPin,peerPin,now,packetId->{
            DtnCustody.Packet packet=custody.read(packetId);if(packet==null)return null;
            byte[] exact=packet.exactSourceBytes();try{return new LegacyDtnBridge.ExistingPacket(packet.operationId,packet.messageId,
                    packet.origin==DtnCustody.Origin.LOCAL_OUTBOUND,packet.state==DtnCustody.State.QUEUED&&packet.expiresAtMillis>now,exact);}
            finally{Arrays.fill(exact,(byte)0);}
        });
        for(LegacyDtnBridge.Outbound mirror:mirrors){
            byte[] exact=mirror.exactOuter();try{
                DtnCustody.Packet packet=mirror.reused?custody.read(mirror.packetId):custody.putLocalOutbound(mirror.operationId,mirror.clientId,mirror.packetId,exact,now);
                if(packet==null||packet.origin!=DtnCustody.Origin.LOCAL_OUTBOUND||!mirror.operationId.equals(packet.operationId)||!mirror.clientId.equals(packet.messageId))throw new SecurityException("Accepted DTN mirror custody changed");
                byte[] stored=packet.exactSourceBytes();try{if(!MessageDigest.isEqual(stored,exact))throw new SecurityException("Accepted DTN mirror bytes changed");}finally{Arrays.fill(stored,(byte)0);}
                if(mirror.reused)reused++;else added++;
            }finally{Arrays.fill(exact,(byte)0);}
        }
        return new Result(added,reused);
    }
}
