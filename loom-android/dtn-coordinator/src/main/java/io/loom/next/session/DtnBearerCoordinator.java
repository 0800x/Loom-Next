/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.content.Context;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.dtn.DtnCustody;
import io.loom.next.dtn.DtnEncounterWorker;
import io.loom.next.dtn.DtnNearbySession;
import io.loom.next.dtn.radio.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Explicit isolated one-round nearby DTN coordinator. Owns actual enrolled
 * local device lease, custody and one real bearer; never auto-starts or
 * asserts recipient/gateway delivery. Host must await stopAndDrain before
 * enrollment mutation. No account data enters radio discovery. */
public final class DtnBearerCoordinator implements AutoCloseable {
    public enum Bearer { WIFI_AWARE, WIFI_DIRECT, BLE }
    public enum Role { SEEK, OFFER }
    public enum Phase { IDLE, PREPARING, SCANNING, ADVERTISING, WAITING_PEER, CONNECTING, AUTHENTICATING, EXCHANGING, COMPLETE, NO_PEER, FAILED, STOPPING, STOPPED }
    public enum Failure { NONE, AUTHORIZATION, CAPABILITY, RADIO, PROTOCOL, CUSTODY, STORAGE_FULL, CLEANUP }
    public enum Capability { UNSUPPORTED, PERMISSION_REQUIRED, UNAVAILABLE, READY }
    public static final class Availability {
        public final Capability capability;public final boolean canSeek,canOffer;
        private Availability(Capability capability,boolean seek,boolean offer){this.capability=capability;canSeek=seek;canOffer=offer;}
    }
    public static final class Snapshot {
        public final long generation,revision;public final Bearer bearer;public final Role role;public final Phase phase;public final Failure failure;public final boolean localCanStoreCarry;
        public final Map<Bearer,Availability> capabilities;
        public final int discovered,connected,authenticated,outboundHopAccepted,inboundStored,inboundDuplicates,negativeProbes,expired,failedEncounters;
        public final DtnCustody.Summary custody; // null until actual authenticated local custody opened
        private Snapshot(long generation,long revision,Bearer bearer,Role role,Phase phase,Failure failure,boolean carry,Map<Bearer,Availability> capabilities,
                         int discovered,int connected,int authenticated,int outbound,int inbound,int duplicates,int probes,int expired,int failed,DtnCustody.Summary custody){
            this.generation=generation;this.revision=revision;this.bearer=bearer;this.role=role;this.phase=phase;this.failure=failure;localCanStoreCarry=carry;
            this.capabilities=Collections.unmodifiableMap(new EnumMap<>(capabilities));this.discovered=discovered;this.connected=connected;this.authenticated=authenticated;
            outboundHopAccepted=outbound;inboundStored=inbound;inboundDuplicates=duplicates;negativeProbes=probes;this.expired=expired;failedEncounters=failed;this.custody=custody;
        }
        public boolean recipientDeliveryConfirmed(){return false;}
    }
    public interface Port {void onDtnSnapshot(Snapshot snapshot);}
    private static final long SCAN_MS=8_000,ADVERTISEMENT_MS=60_000,ACCEPT_MS=20_000;
    private final Context app;private final AccountEnrollment enrollment;private final DtnCustody.Scope expectedScope;
    private final Executor callbacks;private final Port port;private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Loom DTN encounter worker");t.setDaemon(true);return t;});
    private final AtomicLong generation=new AtomicLong(),revision=new AtomicLong();private final AtomicBoolean closed=new AtomicBoolean();
    private volatile Run current;private volatile Snapshot last;private volatile CompletableFuture<Void> lastDrain=CompletableFuture.completedFuture(null);private boolean cleanupBlocked;
    private static final class Candidate {final Object value;Candidate(Object value){this.value=value;}}
    private interface Radio extends AutoCloseable {
        CompletableFuture<List<Candidate>> scan();CompletableFuture<Void> advertise();CompletableFuture<RawLink> connect(Candidate candidate);CompletableFuture<RawLink> accept();CompletableFuture<Void> closed();@Override void close();
    }
    private final class Run {
        final long id;final Bearer bearer;final Role role;final boolean carry;final AtomicBoolean retired=new AtomicBoolean();final CompletableFuture<Void> drained=new CompletableFuture<>();volatile Radio radio;
        Map<Bearer,Availability> capabilities=new EnumMap<>(Bearer.class);int discovered,connected,authenticated,outbound,inbound,duplicates,probes,expired,failures;DtnCustody.Summary custody;
        Run(long id,Bearer bearer,Role role,boolean carry){this.id=id;this.bearer=bearer;this.role=role;this.carry=carry;}
        boolean active(){return current==this&&!retired.get()&&!closed.get();}
        void requireCurrent(){if(!active())throw new SecurityException("DTN authorization retired");}
    }
    public DtnBearerCoordinator(Context context,AccountEnrollment enrollment,DtnCustody.Scope expectedScope,Executor callback,Port port){
        if(context==null||enrollment==null||expectedScope==null||callback==null||port==null)throw new IllegalArgumentException("Verified DTN scope required");
        app=context.getApplicationContext();this.enrollment=enrollment;this.expectedScope=expectedScope;callbacks=callback;this.port=port;
        last=new Snapshot(0,0,null,null,Phase.IDLE,Failure.NONE,false,new EnumMap<>(Bearer.class),0,0,0,0,0,0,0,0,0,null);
    }
    public Snapshot snapshot(){return last;}
    /** Explicit single bounded foreground round, no silent fallback or repetition. */
    public synchronized boolean startRound(Bearer bearer,Role role,boolean allowStoreCarry){
        if(bearer==null||role==null||closed.get()||cleanupBlocked||current!=null||!lastDrain.isDone())return false;
        Run run=new Run(generation.incrementAndGet(),bearer,role,allowStoreCarry);current=run;lastDrain=run.drained;
        try{worker.execute(()->execute(run));return true;}catch(RejectedExecutionException failure){current=null;run.drained.completeExceptionally(new IOException("DTN worker unavailable"));return false;}
    }
    private void publish(Run run,Phase phase,Failure failure){
        Snapshot s=new Snapshot(run.id,revision.incrementAndGet(),run.bearer,run.role,phase,failure,run.carry,run.capabilities,run.discovered,run.connected,run.authenticated,run.outbound,run.inbound,run.duplicates,run.probes,run.expired,run.failures,run.custody);
        last=s;try{callbacks.execute(()->{if(last==s)try{port.onDtnSnapshot(s);}catch(RuntimeException ignored){}});}catch(RuntimeException ignored){}
    }
    private Map<Bearer,Availability> inspect(){
        EnumMap<Bearer,Availability> caps=new EnumMap<>(Bearer.class);
        Capability aware=Capability.valueOf(AwareCapability.inspect(app).name()),direct=Capability.valueOf(DirectCapability.inspect(app).name());BleCapability.Snapshot ble=BleCapability.inspect(app);
        caps.put(Bearer.WIFI_AWARE,new Availability(aware,aware==Capability.READY,aware==Capability.READY));caps.put(Bearer.WIFI_DIRECT,new Availability(direct,direct==Capability.READY,direct==Capability.READY));
        caps.put(Bearer.BLE,new Availability(Capability.valueOf(ble.status.name()),ble.canScan,ble.canAdvertise));return caps;
    }
    private void verifyScope(AccountEnrollment.GroupDeviceContext lease,Run run){
        run.requireCurrent();lease.requireCurrent();AccountApi.Session s=lease.device.session;DtnCustody.Scope actual=new DtnCustody.Scope(s.nodeId,s.accountId,s.identityId,s.deviceId);
        if(!expectedScope.equals(actual)||!lease.device.local.deviceId.equals(s.deviceId)||!lease.device.local.identityId.equals(s.identityId))throw new SecurityException("DTN enrollment scope mismatch");
    }
    private DtnCustody openCustody(AccountEnrollment.GroupDeviceContext lease,Run run)throws Exception{
        verifyScope(lease,run);return DtnCustody.open(app,expectedScope,scope->expectedScope.equals(scope)&&run.active()&&lease.current());
    }
    private DtnNearbySession.Signer signer(AccountEnrollment.GroupDeviceContext lease,Run run){
        verifyScope(lease,run);String signingKey=lease.device.local.signingPublicKey;
        if(!AccountIdentity.fromEntropy(lease.device.signingSeed).publicKey.equals(signingKey))throw new SecurityException("DTN local signing key mismatch");
        byte[] publicKey=java.util.Base64.getDecoder().decode(signingKey);if(publicKey.length!=32)throw new SecurityException("Invalid enrolled DTN device key");
        return new DtnNearbySession.Signer(){public byte[] devicePublicKey(){verifyScope(lease,run);return publicKey.clone();}
            public byte[] sign(byte[] data){verifyScope(lease,run);byte[] signature=AccountIdentity.sign(lease.device.signingSeed,data);verifyScope(lease,run);return signature;}};
    }
    private static <T>T await(CompletableFuture<T> result,long timeout)throws Exception{return result.get(timeout,TimeUnit.MILLISECONDS);}
    private Radio openRadio(Run run){
        switch(run.bearer){
            case WIFI_AWARE:{WifiAwareAdapter radio=WifiAwareAdapter.open(app,run::active);return new Radio(){
                public CompletableFuture<List<Candidate>> scan(){return radio.scan(SCAN_MS).thenApply(values->{List<Candidate> c=new ArrayList<>();for(WifiAwareAdapter.Candidate v:values)c.add(new Candidate(v));return c;});}
                public CompletableFuture<Void> advertise(){return radio.advertise(ADVERTISEMENT_MS);}public CompletableFuture<RawLink> connect(Candidate c){return radio.connect((WifiAwareAdapter.Candidate)c.value);}public CompletableFuture<RawLink> accept(){return radio.accept(ACCEPT_MS);}public CompletableFuture<Void> closed(){return radio.closed();}public void close(){radio.close();}};}
            case WIFI_DIRECT:{WifiDirectAdapter radio=WifiDirectAdapter.open(app,run::active);return new Radio(){
                public CompletableFuture<List<Candidate>> scan(){return radio.scan(SCAN_MS).thenApply(values->{List<Candidate> c=new ArrayList<>();for(WifiDirectAdapter.Candidate v:values)c.add(new Candidate(v));return c;});}
                public CompletableFuture<Void> advertise(){return radio.advertise(ADVERTISEMENT_MS);}public CompletableFuture<RawLink> connect(Candidate c){return radio.connect((WifiDirectAdapter.Candidate)c.value);}public CompletableFuture<RawLink> accept(){return radio.accept(ACCEPT_MS);}public CompletableFuture<Void> closed(){return radio.closed();}public void close(){radio.close();}};}
            case BLE:{BleCocAdapter radio=BleCocAdapter.open(app,run::active);return new Radio(){
                public CompletableFuture<List<Candidate>> scan(){return radio.scan(SCAN_MS).thenApply(values->{List<Candidate> c=new ArrayList<>();for(BleCocAdapter.Candidate v:values)c.add(new Candidate(v));return c;});}
                public CompletableFuture<Void> advertise(){return radio.advertise(ADVERTISEMENT_MS);}public CompletableFuture<RawLink> connect(Candidate c){return radio.connect((BleCocAdapter.Candidate)c.value);}public CompletableFuture<RawLink> accept(){return radio.accept(ACCEPT_MS);}public CompletableFuture<Void> closed(){return radio.closed();}public void close(){radio.close();}};}
            default:throw new IllegalArgumentException("Unsupported DTN bearer");
        }
    }
    private void execute(Run run){
        Phase finalPhase=Phase.COMPLETE;Failure failure=Failure.NONE;Radio radio=null;RawLink raw=null;boolean radioDrained=false;boolean cleanupFailure=false;
        try{
            run.requireCurrent();run.capabilities=inspect();publish(run,Phase.PREPARING,Failure.NONE);Availability availability=run.capabilities.get(run.bearer);
            if(availability==null||availability.capability!=Capability.READY||run.role==Role.SEEK&&!availability.canSeek||run.role==Role.OFFER&&!availability.canOffer){failure=Failure.CAPABILITY;finalPhase=Phase.FAILED;return;}
            // Short offline local lease for actual queue status. No Node/session refresh or radio until exact scope verified.
            try(AccountEnrollment.GroupDeviceContext lease=enrollment.openLocalDtnDeviceContext();DtnCustody custody=openCustody(lease,run)){
                run.expired+=custody.expireDue(System.currentTimeMillis());run.custody=custody.summary();
            }
            run.requireCurrent();radio=openRadio(run);run.radio=radio;run.requireCurrent();
            if(run.role==Role.SEEK){publish(run,Phase.SCANNING,Failure.NONE);List<Candidate> found=await(radio.scan(),12_000);run.requireCurrent();run.discovered=found.size();
                if(found.isEmpty()){finalPhase=Phase.NO_PEER;return;}publish(run,Phase.CONNECTING,Failure.NONE);raw=await(radio.connect(found.get(0)),28_000);
            }else{publish(run,Phase.PREPARING,Failure.NONE);await(radio.advertise(),22_000);run.requireCurrent();publish(run,Phase.ADVERTISING,Failure.NONE);publish(run,Phase.WAITING_PEER,Failure.NONE);raw=await(radio.accept(),24_000);}
            if(raw==null||raw.isClosed())throw new IOException("No actual DTN raw link");run.connected=1;run.requireCurrent();publish(run,Phase.AUTHENTICATING,Failure.NONE);
            // Reacquire exact local identity after discovery. Hold the same actual shared enrollment
            // lease throughout mutual proof, custody and radio/link teardown; no stale signing.
            try(AccountEnrollment.GroupDeviceContext lease=enrollment.openLocalDtnDeviceContext();DtnCustody custody=openCustody(lease,run)){
                try{
                    DtnEncounterWorker.Result result=DtnEncounterWorker.run(run.role==Role.SEEK?DtnEncounterWorker.Role.INITIATOR:DtnEncounterWorker.Role.RESPONDER,raw,custody,signer(lease,run),run.carry,8,()->run.active()&&lease.current(),System::currentTimeMillis,()->{run.authenticated=1;publish(run,Phase.EXCHANGING,Failure.NONE);});
                    run.authenticated=result.authenticated?1:0;run.outbound=result.outboundHopAccepted;run.inbound=result.inboundStored;run.duplicates=result.inboundDuplicates;run.probes=result.negativeProbes;run.expired+=result.expired;
                    if(result.failure!=DtnEncounterWorker.Failure.NONE){failure=mapFailure(result.failure);finalPhase=Phase.FAILED;run.failures++;}
                    if(run.active()&&lease.current())run.custody=custody.summary();
                }finally{
                    // Do not release lease while a raw frame or radio callback can still act.
                    try{raw.close();radio.close();await(radio.closed(),35_000);radioDrained=true;}catch(Exception cleanup){cleanupFailure=true;throw new IOException("DTN radio cleanup unconfirmed");}
                }
            }
        }catch(SecurityException retired){failure=Failure.AUTHORIZATION;finalPhase=Phase.FAILED;}
        catch(DtnCustody.Full full){failure=Failure.STORAGE_FULL;finalPhase=Phase.FAILED;}
        catch(Exception failureException){failure=cleanupFailure?Failure.CLEANUP:run.active()?(run.connected>0?Failure.CUSTODY:radio==null?Failure.CUSTODY:Failure.RADIO):Failure.AUTHORIZATION;finalPhase=Phase.FAILED;}
        finally{
            if(raw!=null)try{raw.close();}catch(RuntimeException cleanup){cleanupFailure=true;}if(radio!=null&&!radioDrained){try{radio.close();if(!cleanupFailure)await(radio.closed(),35_000);}catch(Exception cleanup){cleanupFailure=true;}}
            if(cleanupFailure){failure=Failure.CLEANUP;finalPhase=Phase.FAILED;}
            else if(run.retired.get()||closed.get()){finalPhase=Phase.STOPPED;failure=Failure.NONE;}
            if(finalPhase==Phase.FAILED&&run.failures==0)run.failures=1;
            publish(run,finalPhase,failure);
            synchronized(this){if(current==run)current=null;if(cleanupFailure)cleanupBlocked=true;}
            if(cleanupFailure)run.drained.completeExceptionally(new IOException("DTN cleanup not fully confirmed"));else run.drained.complete(null);
        }
    }
    private static Failure mapFailure(DtnEncounterWorker.Failure failure){switch(failure){case AUTHORIZATION:return Failure.AUTHORIZATION;case STORAGE_FULL:return Failure.STORAGE_FULL;case CUSTODY:return Failure.CUSTODY;case LINK_OR_PROTOCOL:return Failure.PROTOCOL;default:return Failure.NONE;}}
    /** Nonblocking request; actual socket/advertisement closes on its radio control handler. */
    public synchronized CompletableFuture<Void> stopAndDrain(){Run run=current;if(run==null)return lastDrain;run.retired.set(true);Radio radio=run.radio;if(radio!=null)try{radio.close();}catch(RuntimeException ignored){/* Worker owns final cleanup and fails the drain if unconfirmed. */}return run.drained;}
    @Override public void close(){if(!closed.compareAndSet(false,true))return;stopAndDrain().whenComplete((ignored,failure)->worker.shutdown());}
}
