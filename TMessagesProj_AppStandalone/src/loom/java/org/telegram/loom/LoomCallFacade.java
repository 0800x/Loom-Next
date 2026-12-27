/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;

import android.app.Activity;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountEnrollment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Always-compiled neutral call boundary. Default genuine Loom has no RTC
 * dependency or optional implementation; absence means unavailable. No native
 * loading, permission request, signaling or external ICE happens here. */
interface LoomCallFacade extends AutoCloseable {
    enum Phase { IDLE, INCOMING, DIALING, RINGING, CONNECTING, CONNECTED, DISCONNECTED, ENDING, ENDED, FAILED }
    enum Failure { NONE, UNTRUSTED_PEER, MULTIPLE_DEVICES, ICE_NOT_APPROVED, UNSUPPORTED_VIDEO, SIGNALING, TIMEOUT, NATIVE, NEGOTIATION, MEDIA_PERMISSION, MEDIA, AUTHORIZATION, CLEANUP_INCOMPLETE, DECLINED, BUSY, REMOTE_ENDED }
    final class IceReview {
        final long token;final String nodeId,authority;final List<String> urls;
        IceReview(long token,String nodeId,String authority,List<String> urls){this.token=token;this.nodeId=nodeId;this.authority=authority;this.urls=Collections.unmodifiableList(new ArrayList<>(urls));}
    }
    final class Snapshot {
        final long generation,revision,connectedAtMillis;final String conversationId,peerAddress,displayName,verificationDigits;final List<String> verificationEmoji;
        final boolean incoming,video,microphone,camera,playout,microphoneAvailable,cameraAvailable,playoutAvailable,videoAvailable;
        final Phase phase;final Failure failure;
        Snapshot(long generation,long revision,long connectedAtMillis,String conversationId,String peerAddress,String displayName,String verificationDigits,List<String> verificationEmoji,
                 boolean incoming,boolean video,boolean microphone,boolean camera,boolean playout,boolean microphoneAvailable,boolean cameraAvailable,boolean playoutAvailable,boolean videoAvailable,Phase phase,Failure failure){
            this.generation=generation;this.revision=revision;this.connectedAtMillis=connectedAtMillis;this.conversationId=conversationId;this.peerAddress=peerAddress;this.displayName=displayName;this.verificationDigits=verificationDigits;
            this.verificationEmoji=Collections.unmodifiableList(new ArrayList<>(verificationEmoji));this.incoming=incoming;this.video=video;this.microphone=microphone;this.camera=camera;this.playout=playout;
            this.microphoneAvailable=microphoneAvailable;this.cameraAvailable=cameraAvailable;this.playoutAvailable=playoutAvailable;this.videoAvailable=videoAvailable;this.phase=phase;this.failure=failure;
        }
    }
    interface Port {
        /** review null on failure. URLs and public node identity only, no credentials. */
        void iceReview(long token,IceReview review,Failure failure);
        void iceApproval(long token,boolean accepted,Failure failure);
        void callSnapshot(Snapshot snapshot);
        void callUnavailable(Failure failure);
    }
    static LoomCallFacade openIfPackaged(Activity activity,DiscoveryVerifier.Verified node,String pin,AccountEnrollment enrollment,Port port){
        try{
            Class<?> type=Class.forName("org.telegram.loom.LoomCallBackend",false,LoomCallFacade.class.getClassLoader());
            if(!LoomCallFacade.class.isAssignableFrom(type))throw new SecurityException("Invalid local call backend");
            return (LoomCallFacade)type.getDeclaredConstructor(Activity.class,DiscoveryVerifier.Verified.class,String.class,AccountEnrollment.class,Port.class).newInstance(activity,node,pin,enrollment,port);
        }catch(ClassNotFoundException absent){return null;}
        catch(ReflectiveOperationException|LinkageError failure){throw new IllegalStateException("Packaged call backend unavailable",failure);}
    }
    /** User taps call capability/review; no automatic inspection from foreground. */
    long inspectIce();
    /** Must be called only after user explicitly confirmed every displayed URL. */
    void approveIce(long token,List<String> exactlyDisplayedUrls);
    void cancelIce(long token);
    boolean approved();
    Snapshot snapshot();
    void foreground();
    void startOutgoing(String conversationId,boolean video);
    void accept(long generation);
    void reject(long generation);
    void end(long generation);
    void setMicrophone(long generation,boolean enabled);
    void setCamera(long generation,boolean enabled);
    void setPlayout(long generation,boolean enabled);
    /** Immediate revocation; await success before credential mutation or replacement. */
    CompletableFuture<Void> stopAndDrain();
    @Override void close();
}
