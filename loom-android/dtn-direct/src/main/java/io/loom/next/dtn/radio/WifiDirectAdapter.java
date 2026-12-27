/* Adapted from LoomWifiDirectBridge.kt 31942fca8b653e0bab7748feba9cc344e4d85e63,
 * original Loom GPL-3.0, exact source and license in dtn-aware/reference-original.
 * Actual Wi-Fi P2P DNS-SD, one explicitly owned group/session, no Flutter. */
package io.loom.next.dtn.radio;

import android.annotation.TargetApi;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.wifi.p2p.*;
import android.net.wifi.p2p.nsd.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** Actual original Wi-Fi Direct DTN exchange bearer, API29+ first slice.
 * Own one P2P group only after observing no existing group; do not remove a
 * group not confirmed as this operation's. One role per instance. */
@TargetApi(29)
public final class WifiDirectAdapter implements AutoCloseable {
    public interface Authority { boolean active(); }
    public static final long CANDIDATE_TTL_MS=30_000,CONNECT_TIMEOUT_MS=15_000,ADVERTISEMENT_MAX_MS=60_000;
    private static final int CANDIDATE_LIMIT=16,QUEUE_LIMIT=12;
    public static final class Candidate {
        public final String handle,rendezvousId;public final long expiresAtElapsedMillis;
        private Candidate(String r,long at){handle=UUID.randomUUID().toString();rendezvousId=r;expiresAtElapsedMillis=at;}
        public boolean expired(){return SystemClock.elapsedRealtime()>=expiresAtElapsedMillis;}
    }
    private static final class Found {final Candidate value;final String device;final DirectDiscovery.Info info;
        Found(Candidate v,String device,DirectDiscovery.Info i){value=v;this.device=device;info=i;}}
    private static final class OwnedGroup {
        final String iface,name,ownerAddress;final boolean ownerRole;
        private OwnedGroup(WifiP2pGroup g){iface=g.getInterface();name=g.getNetworkName();ownerRole=g.isGroupOwner();ownerAddress=g.getOwner()==null?null:g.getOwner().deviceAddress;}
        static OwnedGroup capture(WifiP2pGroup g){if(g==null)return null;OwnedGroup id=new OwnedGroup(g);return id.iface==null||id.iface.isEmpty()||id.name==null||id.name.isEmpty()||id.ownerAddress==null?null:id;}
        boolean matches(WifiP2pGroup g){return g!=null&&ownerRole==g.isGroupOwner()&&iface.equals(g.getInterface())&&name.equals(g.getNetworkName())&&g.getOwner()!=null&&ownerAddress.equalsIgnoreCase(g.getOwner().deviceAddress);}
    }
    private enum Phase { IDLE,SCANNING,SCANNED,FORMING_PUBLISH,FORMING_SUB,SOCKET_CONNECT,ADVERTISING,CONNECTED,STOPPING }
    private final Context app;private final Authority authority;private final WifiP2pManager p2p;private final ConnectivityManager connectivity;
    private final HandlerThread thread;private final Handler handler;private WifiP2pManager.Channel channel;
    private final AtomicBoolean closing=new AtomicBoolean();private final AtomicInteger queued=new AtomicInteger();private final CompletableFuture<Void> closed=new CompletableFuture<>();
    private final ThreadPoolExecutor io=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(1),r->{Thread t=new Thread(r,"Loom Direct socket worker");t.setDaemon(true);return t;});
    private final ScheduledThreadPoolExecutor deadlines=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"Loom Direct frame deadline");t.setDaemon(true);return t;});
    private final SecureRandom rng=new SecureRandom();private final LinkedHashMap<String,Found> found=new LinkedHashMap<>();
    private Phase phase=Phase.IDLE;private int pendingCallbacks;
    private CompletableFuture<List<Candidate>> scanResult;private CompletableFuture<Void> advertiseResult;private CompletableFuture<RawLink> connectResult,acceptResult;
    private WifiP2pDnsSdServiceRequest serviceRequest;private boolean requestAdded,requestRemovalPending,discoveryStarted,discoveryStopPending,discoveryStartPending,scanCleanupRunning;
    private WifiP2pDnsSdServiceInfo serviceInfo;private boolean localServiceAdded,serviceRemovalPending;
    private boolean formationAttempted,formationActionDone,formationAccepted,ownerRole,groupQueryPending,cleanupGroupDone,removeGroupPending,cancelRequested,cancelAcknowledged;
    private boolean removeAttempted,rejectedGroupChecked;private long formationDeadline,advertisementDeadline,closeDeadline,cancelAt;
    private String expectedPeer,expectedOwnerNetwork;private Found selected;private OwnedGroup ownedGroup;private P2pScope scope;
    private volatile ServerSocket listener;private volatile Socket openingSocket;private FramedRawLink link;private boolean delivered,cleanupFailed;private volatile boolean workerCleanupFailed;
    private final Runnable watchdog=this::watchdogTick;

    public static DirectCapability.Status capability(Context context){return DirectCapability.inspect(context);}
    public static WifiDirectAdapter open(Context context,Authority authority){
        if(context==null||authority==null||!authority.active())throw new SecurityException("Explicit nearby authorization required");
        if(capability(context)!=DirectCapability.Status.READY)throw new IllegalStateException("Wi-Fi Direct not ready");
        return new WifiDirectAdapter(context.getApplicationContext(),authority);
    }
    private WifiDirectAdapter(Context app,Authority authority){
        this.app=app;this.authority=authority;p2p=(WifiP2pManager)app.getSystemService(Context.WIFI_P2P_SERVICE);connectivity=(ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE);
        if(p2p==null||connectivity==null)throw new IllegalStateException("Wi-Fi Direct unavailable");
        deadlines.setRemoveOnCancelPolicy(true);thread=new HandlerThread("Loom Direct control");thread.start();handler=new Handler(thread.getLooper());
        try{channel=p2p.initialize(app,thread.getLooper(),()->{if(!closing.get()){cleanupFailed=true;close();}});if(channel==null)throw new IllegalStateException("Wi-Fi Direct channel unavailable");}
        catch(RuntimeException failure){io.shutdownNow();deadlines.shutdownNow();thread.quitSafely();throw new IllegalStateException("Wi-Fi Direct channel unavailable");}
        handler.postDelayed(watchdog,200);
    }
    private long now(){return SystemClock.elapsedRealtime();}
    private boolean authorized(){try{return !closing.get()&&authority.active()&&capability(app)==DirectCapability.Status.READY;}catch(RuntimeException failure){return false;}}
    private long bounded(long value,long max){if(value<100||value>max)throw new IllegalArgumentException("Nearby timeout out of bounds");return value;}
    private void post(CompletableFuture<?> result,Runnable task){
        if(closing.get()){result.completeExceptionally(error("Wi-Fi Direct closed"));return;}
        if(queued.incrementAndGet()>QUEUE_LIMIT){queued.decrementAndGet();result.completeExceptionally(error("Wi-Fi Direct busy"));return;}
        if(!handler.post(()->{try{if(!authorized()){result.completeExceptionally(error("Nearby authorization unavailable"));close();}else task.run();}catch(RuntimeException failure){result.completeExceptionally(error("Wi-Fi Direct operation failed"));close();}finally{queued.decrementAndGet();}})){queued.decrementAndGet();result.completeExceptionally(error("Nearby control unavailable"));}
    }
    private IOException error(String safe){return new IOException(safe);}
    private void fail(String safe){IOException failure=error(safe);if(scanResult!=null)scanResult.completeExceptionally(failure);if(advertiseResult!=null)advertiseResult.completeExceptionally(failure);if(connectResult!=null)connectResult.completeExceptionally(failure);if(acceptResult!=null)acceptResult.completeExceptionally(failure);close();}
    private void watchdogTick(){
        if(!authorized()){close();return;}
        if(ownedGroup!=null&&(phase==Phase.ADVERTISING||phase==Phase.CONNECTED||phase==Phase.SOCKET_CONNECT)&&!groupQueryPending){
            // Real group/interface is not inferred from a live TCP socket.
            groupQueryPending=true;group(g->{groupQueryPending=false;if(closing.get())return;if(!ownedGroup.matches(g)){fail("Wi-Fi Direct group changed");return;}
                if(ownerRole&&g.getClientList()!=null&&g.getClientList().size()>1){fail("More than one Wi-Fi Direct peer");return;}
                if(!ownerRole&&scope!=null&&scope.network!=null&&connectivity.getLinkProperties(scope.network)==null)fail("Wi-Fi Direct network lost");
            },()->{groupQueryPending=false;fail("Wi-Fi Direct group state unavailable");});
        }
        handler.postDelayed(watchdog,500);
    }
    private interface Command {void invoke(WifiP2pManager.ActionListener listener);}
    private void action(Command command,Runnable success,Runnable failure){
        pendingCallbacks++;AtomicBoolean once=new AtomicBoolean();WifiP2pManager.ActionListener callback=new WifiP2pManager.ActionListener(){
            @Override public void onSuccess(){finish(true);} @Override public void onFailure(int reason){finish(false);}
            private void finish(boolean ok){if(!once.compareAndSet(false,true))return;pendingCallbacks--;try{if(ok)success.run();else failure.run();}catch(RuntimeException error){cleanupFailed=true;fail("Wi-Fi Direct callback failed");}}
        };
        try{command.invoke(callback);}catch(RuntimeException e){if(once.compareAndSet(false,true)){pendingCallbacks--;failure.run();}}
    }
    private void group(Consumer<WifiP2pGroup> success,Runnable failure){
        pendingCallbacks++;AtomicBoolean once=new AtomicBoolean();try{p2p.requestGroupInfo(channel,g->{if(once.compareAndSet(false,true)){pendingCallbacks--;try{success.accept(g);}catch(RuntimeException error){cleanupFailed=true;fail("Wi-Fi Direct group callback failed");}}});}catch(RuntimeException e){if(once.compareAndSet(false,true)){pendingCallbacks--;failure.run();}}
    }
    private void connection(Consumer<WifiP2pInfo> success,Runnable failure){
        pendingCallbacks++;AtomicBoolean once=new AtomicBoolean();try{p2p.requestConnectionInfo(channel,i->{if(once.compareAndSet(false,true)){pendingCallbacks--;try{success.accept(i);}catch(RuntimeException error){cleanupFailed=true;fail("Wi-Fi Direct connection callback failed");}}});}catch(RuntimeException e){if(once.compareAndSet(false,true)){pendingCallbacks--;failure.run();}}
    }
    private void requireNoGroup(Runnable next){group(g->{if(closing.get())return;if(g!=null){fail("Existing Wi-Fi Direct group is not owned by Loom");return;}next.run();},()->fail("Wi-Fi Direct group status unavailable"));}

    /** Single discovery round; result only after actual DNS-SD discovery and removal of this request. */
    public CompletableFuture<List<Candidate>> scan(long timeoutMillis){
        long timeout=bounded(timeoutMillis,30_000);CompletableFuture<List<Candidate>> result=new CompletableFuture<>();post(result,()->{
            if(phase!=Phase.IDLE){result.completeExceptionally(error("Wi-Fi Direct round already active"));return;}
            phase=Phase.SCANNING;scanResult=result;found.clear();long deadline=now()+timeout;requireNoGroup(()->startScan(deadline));
            handler.postDelayed(()->{if(phase==Phase.SCANNING&&!closing.get()){if(!discoveryStarted)fail("Wi-Fi Direct discovery did not start");else finishScan();}},timeout);
        });return result;
    }
    private void startScan(long deadline){
        if(closing.get()||now()>=deadline){fail("Wi-Fi Direct discovery expired");return;}
        serviceRequest=WifiP2pDnsSdServiceRequest.newInstance();
        p2p.setDnsSdResponseListeners(channel,(instance,type,device)->{},(domain,txt,device)->{
            if(closing.get()||phase!=Phase.SCANNING||scanCleanupRunning||now()>=deadline||!authorized()||device==null||found.size()>=CANDIDATE_LIMIT)return;
            DirectDiscovery.Info info=DirectDiscovery.parse(domain,txt);String address=device.deviceAddress;if(info==null||!DirectDiscovery.expectedPeerAddress(address))return;
            String key=address.toLowerCase(Locale.ROOT);if(!found.containsKey(key))found.put(key,new Found(new Candidate(info.rendezvous(),now()+CANDIDATE_TTL_MS),address,info));
        });
        WifiP2pDnsSdServiceRequest request=serviceRequest;
        action(cb->p2p.addServiceRequest(channel,request,cb),()->{requestAdded=true;if(closing.get()||phase!=Phase.SCANNING){cleanupDiscovery();return;}
            discoveryStartPending=true;action(cb->p2p.discoverServices(channel,cb),()->{discoveryStartPending=false;discoveryStarted=true;if(closing.get()||phase!=Phase.SCANNING)cleanupDiscovery();},()->{discoveryStartPending=false;fail("Wi-Fi Direct DNS-SD discovery failed");});
        },()->fail("Wi-Fi Direct service request failed"));
    }
    private void finishScan(){if(scanCleanupRunning)return;scanCleanupRunning=true;cleanupDiscovery();checkScanCleanup();}
    private void cleanupDiscovery(){
        if(requestAdded&&!requestRemovalPending){requestRemovalPending=true;WifiP2pDnsSdServiceRequest request=serviceRequest;
            action(cb->p2p.removeServiceRequest(channel,request,cb),()->{requestRemovalPending=false;requestAdded=false;serviceRequest=null;checkScanCleanup();},()->{requestRemovalPending=false;requestAdded=false;cleanupFailed=true;fail("Wi-Fi Direct discovery request cleanup failed");});}
        if(discoveryStarted&&!discoveryStopPending){discoveryStopPending=true;
            action(cb->p2p.stopPeerDiscovery(channel,cb),()->{discoveryStopPending=false;discoveryStarted=false;checkScanCleanup();},()->{discoveryStopPending=false;discoveryStarted=false;cleanupFailed=true;fail("Wi-Fi Direct peer discovery cleanup failed");});}
    }
    private void checkScanCleanup(){if(!scanCleanupRunning||closing.get()||requestAdded||requestRemovalPending||discoveryStarted||discoveryStartPending||discoveryStopPending)return;phase=Phase.SCANNED;ArrayList<Candidate> list=new ArrayList<>();for(Found entry:found.values())if(!entry.value.expired())list.add(entry.value);scanResult.complete(Collections.unmodifiableList(list));}
    /** Single-use adapter. Cancelling discovery drains this instance. */
    public CompletableFuture<Void> stopScan(){close();return closed();}

    public CompletableFuture<Void> advertise(long durationMillis){
        long duration=bounded(durationMillis,ADVERTISEMENT_MAX_MS);CompletableFuture<Void> result=new CompletableFuture<>();post(result,()->{
            if(phase!=Phase.IDLE){result.completeExceptionally(error("Wi-Fi Direct round already active"));return;}
            phase=Phase.FORMING_PUBLISH;advertiseResult=result;ownerRole=true;advertisementDeadline=now()+duration;formationDeadline=Math.min(advertisementDeadline,now()+CONNECT_TIMEOUT_MS);
            // Exact per-round random SSID gives owned publisher identity, not a stable account/device name.
            byte[] random=new byte[18],pass=new byte[24];rng.nextBytes(random);rng.nextBytes(pass);
            String suffix=Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            // Android requires DIRECT-xy prefix (two letters/digits); avoid '-'/'_' in those two slots.
            expectedOwnerNetwork="DIRECT-"+Integer.toHexString((random[0]&255)|0x100).substring(1)+"-"+suffix.substring(0,18);
            String psk=Base64.getUrlEncoder().withoutPadding().encodeToString(pass);Arrays.fill(random,(byte)0);Arrays.fill(pass,(byte)0);
            WifiP2pConfig config=new WifiP2pConfig.Builder().setNetworkName(expectedOwnerNetwork).setPassphrase(psk).enablePersistentMode(false).build();
            requireNoGroup(()->formGroup(config));handler.postDelayed(()->{if(!closing.get())close();},duration);
            handler.postDelayed(()->{if(phase==Phase.FORMING_PUBLISH&&!closing.get())fail("Wi-Fi Direct group formation timed out");},Math.min(duration,CONNECT_TIMEOUT_MS));
        });return result;
    }
    public CompletableFuture<RawLink> connect(Candidate candidate){
        if(candidate==null)throw new IllegalArgumentException("Missing ephemeral candidate");CompletableFuture<RawLink> result=new CompletableFuture<>();post(result,()->{
            if(phase!=Phase.SCANNED||candidate.expired()){result.completeExceptionally(error("Nearby candidate unavailable"));return;}
            Found match=null;for(Found item:found.values())if(item.value==candidate){match=item;break;}
            if(match==null){result.completeExceptionally(error("Nearby candidate expired or foreign"));return;}
            found.clear();selected=match;expectedPeer=match.device;ownerRole=false;phase=Phase.FORMING_SUB;connectResult=result;formationDeadline=now()+CONNECT_TIMEOUT_MS;
            WifiP2pConfig config=new WifiP2pConfig();config.deviceAddress=match.device;config.groupOwnerIntent=0;
            requireNoGroup(()->formGroup(config));handler.postDelayed(()->{if(phase==Phase.FORMING_SUB&&!closing.get())fail("Wi-Fi Direct connection timed out");},CONNECT_TIMEOUT_MS);
        });return result;
    }
    private void formGroup(WifiP2pConfig config){
        if(closing.get()||now()>=formationDeadline){fail("Wi-Fi Direct group request expired");return;}formationAttempted=true;
        action(cb->{if(ownerRole)p2p.createGroup(channel,config,cb);else p2p.connect(channel,config,cb);},()->{formationActionDone=true;formationAccepted=true;if(!closing.get())pollFormation();},()->{formationActionDone=true;formationAccepted=false;fail("Wi-Fi Direct group request failed");});
    }
    private boolean expectedGroup(WifiP2pGroup g){return g!=null&&g.isGroupOwner()==ownerRole&&g.getOwner()!=null&&(ownerRole?expectedOwnerNetwork!=null&&expectedOwnerNetwork.equals(g.getNetworkName()):expectedPeer!=null&&expectedPeer.equalsIgnoreCase(g.getOwner().deviceAddress));}
    private void pollFormation(){
        if(closing.get())return;if(now()>=formationDeadline){fail("Wi-Fi Direct group formation timed out");return;}
        group(g->{if(closing.get())return;if(g==null){handler.postDelayed(this::pollFormation,200);return;}
            if(!expectedGroup(g)){cleanupFailed=true;fail("Unrelated Wi-Fi Direct group refused");return;}
            connection(info->{if(closing.get())return;if(info==null||!info.groupFormed){handler.postDelayed(this::pollFormation,200);return;}
                if(info.isGroupOwner!=ownerRole){cleanupFailed=true;fail("Unexpected Wi-Fi Direct role");return;}
                OwnedGroup id=OwnedGroup.capture(g);if(id==null){handler.postDelayed(this::pollFormation,200);return;}
                if(ownedGroup!=null&&!ownedGroup.matches(g)){cleanupFailed=true;fail("Wi-Fi Direct group changed");return;}ownedGroup=id;
                try{scope=P2pScope.locate(g,info,connectivity,ownerRole);}catch(IOException|RuntimeException e){scope=null;}
                if(scope==null){handler.postDelayed(this::pollFormation,200);return;}
                if(ownerRole)startOwnedListener();else startOwnedClient();
            },()->fail("Wi-Fi Direct connection info unavailable"));
        },()->fail("Wi-Fi Direct group info unavailable"));
    }
    private void startOwnedListener(){
        if(closing.get()||ownedGroup==null||scope==null||listener!=null)return;
        try{
            // Actual fresh group owner interface address, never ServerSocket(0) wildcard.
            ServerSocket server=new ServerSocket();listener=server;server.bind(new InetSocketAddress(scope.local,0),1);server.setSoTimeout(1000);
            DirectDiscovery.Info info=DirectDiscovery.fresh(server.getLocalPort(),rng);
            serviceInfo=WifiP2pDnsSdServiceInfo.newInstance(DirectDiscovery.INSTANCE,DirectDiscovery.TYPE,info.txt());
            WifiP2pDnsSdServiceInfo service=serviceInfo;
            action(cb->p2p.addLocalService(channel,service,cb),()->{localServiceAdded=true;if(closing.get()){cleanupService();return;}
                phase=Phase.ADVERTISING;advertiseResult.complete(null);startAcceptLoop(server,scope);
            },()->fail("Wi-Fi Direct DNS-SD advertisement failed"));
        }catch(IOException|RuntimeException failure){fail("Wi-Fi Direct scoped listener unavailable");}
    }
    public CompletableFuture<RawLink> accept(long timeoutMillis){
        long timeout=bounded(timeoutMillis,60_000);CompletableFuture<RawLink> result=new CompletableFuture<>();post(result,()->{
            if(!ownerRole||!(phase==Phase.ADVERTISING||phase==Phase.CONNECTED)||acceptResult!=null&&!acceptResult.isDone()||delivered){result.completeExceptionally(error("Wi-Fi Direct accept unavailable/busy"));return;}
            if(link!=null&&!link.isClosed()){delivered=true;result.complete(link);return;}
            acceptResult=result;handler.postDelayed(()->{if(acceptResult==result&&!result.isDone()){acceptResult=null;result.completeExceptionally(error("Wi-Fi Direct accept timed out"));}},timeout);
        });return result;
    }
    private void startAcceptLoop(ServerSocket server,P2pScope expected){
        try{io.execute(()->{Socket socket=null;try{
            while(authorized()&&now()<advertisementDeadline){try{socket=server.accept();}catch(SocketTimeoutException timeout){continue;}
                openingSocket=socket;if(expected.accepts(socket))break;workerClose(socket);openingSocket=null;socket=null;
            }
            if(socket==null||!authorized())throw new IOException("Scoped P2P peer unavailable");Socket accepted=socket;
            if(!handler.post(()->verifyPublisherPeer(accepted,now()+2000)))workerClose(accepted);socket=null;
        }catch(IOException|RuntimeException failure){workerClose(socket);handler.post(()->{if(!closing.get())fail("Wi-Fi Direct listener ended");});}
        finally{workerClose(server);}});}catch(RejectedExecutionException failure){fail("Wi-Fi Direct socket worker unavailable");}
    }
    private void verifyPublisherPeer(Socket socket,long until){
        if(closing.get()||ownedGroup==null||scope==null||!scope.accepts(socket)||now()>=until){verifiedClose(socket);if(!closing.get())fail("Wi-Fi Direct peer scope unavailable");return;}
        group(g->{if(closing.get()){verifiedClose(socket);return;}if(!ownedGroup.matches(g)){verifiedClose(socket);fail("Wi-Fi Direct group changed");return;}
            int clients=g.getClientList()==null?0:g.getClientList().size();
            if(clients==1){registerRawLink(socket);return;}if(clients>1){verifiedClose(socket);fail("More than one Wi-Fi Direct peer");return;}
            handler.postDelayed(()->verifyPublisherPeer(socket,until),150);
        },()->{verifiedClose(socket);fail("Wi-Fi Direct peer membership unavailable");});
    }
    private void startOwnedClient(){
        if(closing.get()||ownedGroup==null||scope==null||scope.network==null||selected==null)return;
        phase=Phase.SOCKET_CONNECT;P2pScope expected=scope;int port=selected.info.port;long until=now()+10_000;
        try{io.execute(()->{Socket socket=null;try{
            while(authorized()&&now()<until){
                socket=expected.network.getSocketFactory().createSocket();openingSocket=socket;if(!authorized())throw new IOException("P2P authorization expired");
                try{socket.bind(new InetSocketAddress(expected.local,0));socket.connect(new InetSocketAddress(expected.owner,port),(int)Math.max(1,Math.min(1500,until-now())));break;}
                catch(IOException unavailable){workerClose(socket);openingSocket=null;socket=null;if(now()<until)Thread.sleep(150);}
            }
            if(socket==null||!expected.connectedToOwner(socket)||!authorized())throw new IOException("Scoped P2P connection unavailable");Socket connected=socket;
            if(!handler.post(()->registerRawLink(connected)))workerClose(connected);socket=null;
        }catch(Exception failure){workerClose(socket);handler.post(()->{if(!closing.get())fail("Wi-Fi Direct scoped TCP connection failed");});}});}catch(RejectedExecutionException failure){fail("Wi-Fi Direct socket worker unavailable");}
        handler.postDelayed(()->{if(phase==Phase.SOCKET_CONNECT&&!closing.get())fail("Wi-Fi Direct TCP connection timed out");},10_000);
    }
    private void registerRawLink(Socket socket){
        if(closing.get()||!authorized()||link!=null||scope==null||!(ownerRole?scope.accepts(socket):scope.connectedToOwner(socket))){verifiedClose(socket);if(!closing.get())fail("Wi-Fi Direct socket scope rejected");return;}
        try{link=new FramedRawLink(socket,this::authorized,this::close,deadlines);openingSocket=null;phase=Phase.CONNECTED;
            if(ownerRole){if(acceptResult!=null&&!acceptResult.isDone()){delivered=true;acceptResult.complete(link);}}
            else connectResult.complete(link);
        }catch(IOException|RuntimeException failure){verifiedClose(socket);fail("Raw Wi-Fi Direct link unavailable");}
    }
    private void cleanupService(){if(!localServiceAdded||serviceRemovalPending)return;serviceRemovalPending=true;WifiP2pDnsSdServiceInfo service=serviceInfo;
        action(cb->p2p.removeLocalService(channel,service,cb),()->{serviceRemovalPending=false;localServiceAdded=false;serviceInfo=null;},()->{serviceRemovalPending=false;localServiceAdded=false;cleanupFailed=true;});}
    public CompletableFuture<Void> stopAdvertising(){close();return closed();}
    public CompletableFuture<Void> closed(){return closed;}
    @Override public void close(){if(!closing.compareAndSet(false,true))return;if(!handler.post(this::beginClose)){io.shutdownNow();deadlines.shutdownNow();closed.completeExceptionally(error("Wi-Fi Direct cleanup unavailable"));}}
    private void beginClose(){
        phase=Phase.STOPPING;handler.removeCallbacks(watchdog);IOException failure=error("Wi-Fi Direct round closed");found.clear();
        if(scanResult!=null)scanResult.completeExceptionally(failure);if(advertiseResult!=null)advertiseResult.completeExceptionally(failure);if(connectResult!=null)connectResult.completeExceptionally(failure);if(acceptResult!=null)acceptResult.completeExceptionally(failure);
        if(link!=null){link.close();if(!link.transportClosed())cleanupFailed=true;}verifiedClose(openingSocket);verifiedClose(listener);io.shutdownNow();deadlines.shutdownNow();
        cleanupDiscovery();cleanupService();closeDeadline=now()+25_000;cleanupTick();
    }
    private boolean cleanupQuery;
    private void cleanupTick(){
        if(!cleanupGroupDone)cleanupGroup();
        if(cleanupGroupDone&&pendingCallbacks==0&&io.isTerminated()&&deadlines.isTerminated()&&(link==null||link.drained())){
            try{channel.close();}catch(RuntimeException failure){cleanupFailed=true;}
            if(cleanupFailed||workerCleanupFailed)closed.completeExceptionally(error("Wi-Fi Direct cleanup not fully confirmed"));else closed.complete(null);thread.quitSafely();return;
        }
        if(now()>=closeDeadline){try{channel.close();}catch(RuntimeException ignored){}closed.completeExceptionally(error("Wi-Fi Direct cleanup timed out"));thread.quitSafely();return;}
        handler.postDelayed(this::cleanupTick,150);
    }
    private void cleanupGroup(){
        if(cleanupQuery||removeGroupPending)return;
        if(!formationAttempted){cleanupGroupDone=true;return;}
        // If a formation request was submitted, wait for its callback rather than
        // treating an undispatched/late platform result as proof of absence.
        if(!formationActionDone)return;
        if(!formationAccepted&&ownedGroup==null){
            // A rejected formation is not authorization to remove any group.
            // Check absence, and fail the barrier if platform state is ambiguous.
            if(rejectedGroupChecked){cleanupGroupDone=true;return;}cleanupQuery=true;
            group(g->{cleanupQuery=false;rejectedGroupChecked=true;if(g!=null)cleanupFailed=true;cleanupGroupDone=true;},()->{cleanupQuery=false;cleanupFailed=true;cleanupGroupDone=true;});return;
        }
        if(!ownerRole&&ownedGroup==null&&!cancelRequested){cancelRequested=true;
            action(cb->p2p.cancelConnect(channel,cb),()->{cancelAcknowledged=true;cancelAt=now();},()->{});
        }
        cleanupQuery=true;
        group(g->{cleanupQuery=false;
            if(g==null){
                if(ownedGroup!=null||removeAttempted||cancelAcknowledged&&now()>=Math.max(cancelAt+700,formationDeadline+1000)){cleanupGroupDone=true;return;}
                if(now()>=formationDeadline+2000){cleanupFailed=true;cleanupGroupDone=true;}return;
            }
            if(ownedGroup!=null){
                if(!ownedGroup.matches(g)){cleanupFailed=true;cleanupGroupDone=true;return;} // do not remove a changed/unrelated group
                if(removeAttempted){return;}removeOwnedGroup();return;
            }
            if(!formationAccepted||!expectedGroup(g)){cleanupFailed=true;cleanupGroupDone=true;return;}
            // Formation completed during cancellation; verify exact role/peer, with the original no-group preflight.
            cleanupQuery=true;connection(info->{cleanupQuery=false;
                if(info==null||!info.groupFormed)return;if(info.isGroupOwner!=ownerRole){cleanupFailed=true;cleanupGroupDone=true;return;}
                ownedGroup=OwnedGroup.capture(g);if(ownedGroup==null){cleanupFailed=true;cleanupGroupDone=true;return;}removeOwnedGroup();
            },()->{cleanupQuery=false;cleanupFailed=true;cleanupGroupDone=true;});
        },()->{cleanupQuery=false;cleanupFailed=true;cleanupGroupDone=true;});
    }
    private void removeOwnedGroup(){
        if(ownedGroup==null||removeAttempted)return;removeAttempted=true;removeGroupPending=true;
        action(cb->p2p.removeGroup(channel,cb),()->removeGroupPending=false,()->{removeGroupPending=false;cleanupFailed=true;});
        // Actual subsequent requestGroupInfo == null is required; callback success is not enough.
    }
    private static void closeSocket(Closeable socket){if(socket!=null)try{socket.close();}catch(IOException ignored){}}
    private void verifiedClose(Socket socket){closeSocket(socket);if(socket!=null&&!socket.isClosed())cleanupFailed=true;}
    private void verifiedClose(ServerSocket socket){closeSocket(socket);if(socket!=null&&!socket.isClosed())cleanupFailed=true;}
    private void workerClose(Socket socket){closeSocket(socket);if(socket!=null&&!socket.isClosed())workerCleanupFailed=true;}
    private void workerClose(ServerSocket socket){closeSocket(socket);if(socket!=null&&!socket.isClosed())workerCleanupFailed=true;}
}
