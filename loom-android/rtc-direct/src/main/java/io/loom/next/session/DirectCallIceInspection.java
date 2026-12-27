/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import io.loom.next.identity.DiscoveryVerifier;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Review-only signed Home Node RTC configuration. No ICE sockets opened and
 * no TURN username/password, bearer, device secret, SDP or arbitrary URI
 * returned. Opaque private enrollment scope prevents reuse after recovery. */
public final class DirectCallIceInspection {
    public final String nodeId,authority;
    public final List<String> urls;
    private final String accountId,deviceId,identityId;
    private final long approvalExpiresAtMillis;
    private DirectCallIceInspection(DiscoveryVerifier.Verified node,AccountApi.Session session,List<String> urls,long expiry){
        this.nodeId=node.nodeId;this.authority=node.authority;this.urls=Collections.unmodifiableList(new ArrayList<>(urls));
        this.accountId=session.accountId;this.deviceId=session.deviceId;this.identityId=session.identityId;
        this.approvalExpiresAtMillis=Math.min(expiry,System.currentTimeMillis()+120000);
    }
    /** Worker-only, explicit user review request; verified device and Node
     * challenge precede actual signed HTTPS config access. */
    public static DirectCallIceInspection inspect(DiscoveryVerifier.Verified node,String pin,AccountEnrollment enrollment)throws Exception{
        if(node==null||enrollment==null||!DiscoveryVerifier.matchesPin(node,pin))throw new SecurityException("Pinned call node required");
        try(AccountEnrollment.GroupDeviceContext scoped=enrollment.openGroupDeviceContext()){
            scoped.requireCurrent();AccountEnrollment.DeviceContext d=scoped.device;
            try(ChatApi chat=new ChatApi(node,pin,d.session,d.signingSeed);DirectCallSignalApi api=new DirectCallSignalApi(node,pin,d.session,d.local,d.signingSeed)){
                ChatApi.Peer own=chat.resolvePeer(d.session.address);own.requirePin(d.session.identityId,d.identityPublicKey);
                if(own.devices.size()!=1||!d.local.fingerprint.equals(own.requireDevice(d.session.deviceId).fingerprint))throw new SecurityException("One current verified call device required");
                DirectCallSignalApi.RtcConfiguration config=api.rtcConfiguration();scoped.requireCurrent();
                Set<String> approved=new LinkedHashSet<>();for(DirectCallSignalApi.IceServer server:config.iceServers)approved.addAll(server.urls);
                if(approved.size()>256||config.expiresAtMillis<=System.currentTimeMillis())throw new IOException("Invalid ICE review");
                return new DirectCallIceInspection(node,d.session,new ArrayList<>(approved),config.expiresAtMillis);
            }
        }
    }
    void requireNodeAndFresh(DiscoveryVerifier.Verified node,String pin){
        if(node==null||!DiscoveryVerifier.matchesPin(node,pin)||!nodeId.equals(node.nodeId)||!authority.equals(node.authority)||System.currentTimeMillis()>=approvalExpiresAtMillis)
            throw new SecurityException("ICE review expired or node changed");
    }
    void requireScope(AccountApi.Session session){
        if(!nodeId.equals(session.nodeId)||!accountId.equals(session.accountId)||!deviceId.equals(session.deviceId)||!identityId.equals(session.identityId))
            throw new SecurityException("ICE approval belongs to a different enrollment");
    }
    Set<String> approvedUrls(){return new LinkedHashSet<>(urls);}
}
