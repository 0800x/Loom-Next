/* Adapted from LoomWifiAwareBridge.kt (a1fa8096d1e1aaadbae063dbedd0a20485a31cb7)
 * and NearbyDiscoveryProtocol.kt, original Loom GPL-3.0, reference-original/LICENSE.
 * Java Android platform port: no Flutter MethodChannel, no foreground service,
 * no account identity/keys or automatic advertising. */
package io.loom.next.dtn.radio;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.aware.*;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.annotation.TargetApi;
import java.io.IOException;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Actual Android Wi-Fi Aware (NAN) data path. Supports only original kind-4
 * rotating DTN exchange discovery. A raw link is not authenticated. One
 * publisher and one subscriber path at most; no Internet/other-radio fallback. */
@TargetApi(29)
public final class WifiAwareAdapter implements AutoCloseable {
    public enum Capability { UNSUPPORTED, PERMISSION_REQUIRED, UNAVAILABLE, READY }
    public interface Authority { /** Explicit current user/foreground/enrollment generation. */ boolean active(); }
    public static final long CANDIDATE_TTL_MS=30_000,NETWORK_TIMEOUT_MS=20_000,ADVERTISEMENT_MAX_MS=60_000;
    private static final int CANDIDATE_LIMIT=16,CONTROL_QUEUE_LIMIT=16;
    public static final class Candidate {
        public final String handle,rendezvousId;public final long expiresAtElapsedMillis;
        private Candidate(String id,String rendezvous,long expires){handle=id;rendezvousId=rendezvous;expiresAtElapsedMillis=expires;}
        public boolean expired(){return SystemClock.elapsedRealtime()>=expiresAtElapsedMillis;}
    }
    private static final class CandidateState {
        final Candidate publicValue;final PeerHandle peer;final AwareDiscovery.Info info;
        CandidateState(Candidate c,PeerHandle p,AwareDiscovery.Info i){publicValue=c;peer=p;info=i;}
    }
    private static final class Scan {
        final CompletableFuture<List<Candidate>> result;final long deadline;WifiAwareSession attached;SubscribeDiscoverySession discovery;
        final LinkedHashMap<PeerHandle,CandidateState> candidates=new LinkedHashMap<>();boolean completed;
        Scan(CompletableFuture<List<Candidate>> r,long deadline){result=r;this.deadline=deadline;}
    }
    private static final class Advertisement {
        final AwareDiscovery.Info info;final CompletableFuture<Void> result;final long deadline;
        WifiAwareSession attached;PublishDiscoverySession discovery;
        Advertisement(AwareDiscovery.Info info,CompletableFuture<Void> result,long deadline){this.info=info;this.result=result;this.deadline=deadline;}
    }
    private abstract static class PathState {
        final long deadline;final PeerHandle peer;Network network;ConnectivityManager.NetworkCallback callback;
        LinkProperties properties;Inet6Address peerAddress;boolean started;final AtomicBoolean retired=new AtomicBoolean();
        volatile ServerSocket listener;volatile Socket openingSocket;FramedRawLink link;
        PathState(PeerHandle peer,long deadline){this.peer=peer;this.deadline=deadline;}
    }
    private static final class Subscriber extends PathState {
        final CandidateState candidate;final Scan owner;final CompletableFuture<RawLink> result;int remotePort;boolean networkRequested;
        Subscriber(CandidateState candidate,Scan owner,CompletableFuture<RawLink> result,long deadline){super(candidate.peer,deadline);this.candidate=candidate;this.owner=owner;this.result=result;}
    }
    private static final class Publisher extends PathState {
        final Advertisement owner;ServerSocket reservation;final int port;boolean delivered;
        Publisher(PeerHandle peer,Advertisement owner,ServerSocket reservation,long deadline){super(peer,deadline);this.owner=owner;this.reservation=reservation;port=reservation.getLocalPort();}
    }
    private final Context app;private final Authority authority;private final WifiAwareManager aware;private final ConnectivityManager connectivity;
    private final HandlerThread thread;private final Handler handler;
    private final AtomicBoolean closing=new AtomicBoolean();private final AtomicInteger queued=new AtomicInteger();
    private final CompletableFuture<Void> closed=new CompletableFuture<>();
    private final ThreadPoolExecutor io=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(2),r->{Thread t=new Thread(r,"Loom Aware socket worker");t.setDaemon(true);return t;});
    private final ScheduledThreadPoolExecutor deadlines=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"Loom Aware frame deadline");t.setDaemon(true);return t;});
    private final Set<ConnectivityManager.NetworkCallback> callbacks=new HashSet<>();
    private final Set<FramedRawLink> retiredLinks=new HashSet<>();
    private final SecureRandom rng=new SecureRandom();
    // All non-volatile state below belongs exclusively to the control handler.
    private Scan scan;private Advertisement advertisement;private Subscriber subscriber;private Publisher publisher;
    private CompletableFuture<RawLink> acceptWaiting;private int pendingPlatform;private long closeDeadline;private boolean closeCleanupFailed;private volatile boolean workerSocketCleanupFailed;
    private final Runnable watchdog=this::watchdogTick;

    public static String[] requiredRuntimePermissions(){return AwareCapability.requiredRuntimePermissions();}
    public static Capability capability(Context context){return Capability.valueOf(AwareCapability.inspect(context).name());}
    /** Opening itself does not scan or advertise. No permission prompts or settings changes. */
    public static WifiAwareAdapter open(Context context,Authority authority){
        if(context==null||authority==null||!authority.active())throw new SecurityException("Explicit nearby authorization required");
        if(capability(context)!=Capability.READY)throw new IllegalStateException("Wi-Fi Aware not ready");
        return new WifiAwareAdapter(context.getApplicationContext(),authority);
    }
    private WifiAwareAdapter(Context context,Authority authorized){
        app=context;authority=authorized;aware=(WifiAwareManager)app.getSystemService(Context.WIFI_AWARE_SERVICE);connectivity=(ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE);
        if(aware==null||connectivity==null)throw new IllegalStateException("Wi-Fi Aware unavailable");
        deadlines.setRemoveOnCancelPolicy(true);thread=new HandlerThread("Loom Aware control");thread.start();handler=new Handler(thread.getLooper());handler.postDelayed(watchdog,200);
    }
    private long now(){return SystemClock.elapsedRealtime();}
    private boolean authorized(){try{return !closing.get()&&authority.active()&&capability(app)==Capability.READY;}catch(RuntimeException e){return false;}}
    private boolean guard(CompletableFuture<?> result){if(authorized())return true;result.completeExceptionally(new IOException("Nearby authorization unavailable"));close();return false;}
    private long bounded(long value,long max){if(value<100||value>max)throw new IllegalArgumentException("Nearby timeout out of bounds");return value;}
    private void post(CompletableFuture<?> result,Runnable work){
        if(closing.get()){result.completeExceptionally(new IOException("Nearby adapter closed"));return;}
        if(queued.incrementAndGet()>CONTROL_QUEUE_LIMIT){queued.decrementAndGet();result.completeExceptionally(new IOException("Nearby adapter busy"));return;}
        if(!handler.post(()->{try{if(guard(result))work.run();}catch(RuntimeException e){result.completeExceptionally(new IOException("Nearby operation failed"));}finally{queued.decrementAndGet();}})){
            queued.decrementAndGet();result.completeExceptionally(new IOException("Nearby control unavailable"));
        }
    }
    private boolean rawLinksDrained(){retiredLinks.removeIf(FramedRawLink::drained);return retiredLinks.isEmpty();}
    private void watchdogTick(){if(!authorized()){close();return;}rawLinksDrained();handler.postDelayed(watchdog,200);}
    /** Ticket tracks Android attach/config callbacks so close cannot falsely report cleanup before a late session arrives. */
    private final class Ticket {boolean done;Ticket(){pendingPlatform++;}void finish(){if(!done){done=true;pendingPlatform--;}}}

    public CompletableFuture<List<Candidate>> scan(long timeoutMillis){
        long timeout=bounded(timeoutMillis,30_000);CompletableFuture<List<Candidate>> result=new CompletableFuture<>();
        post(result,()->{
            if(!rawLinksDrained()||subscriber!=null||scan!=null&&!scan.completed){result.completeExceptionally(new IOException("Nearby scan busy"));return;}
            stopScanInternal(new IOException("Previous discovery expired"));Scan s=new Scan(result,now()+timeout);scan=s;
            Ticket attach=new Ticket();
            try{aware.attach(new AttachCallback(){
                @Override public void onAttached(WifiAwareSession session){attach.finish();if(scan!=s||!authorized()){closeSession(session);return;}s.attached=session;
                    Ticket config=new Ticket();try{session.subscribe(new SubscribeConfig.Builder().setServiceName(AwareDiscovery.SERVICE).setSubscribeType(SubscribeConfig.SUBSCRIBE_TYPE_PASSIVE).build(),new DiscoverySessionCallback(){
                        @Override public void onSubscribeStarted(SubscribeDiscoverySession discovery){config.finish();if(scan!=s||!authorized()){closeDiscovery(discovery);return;}s.discovery=discovery;}
                        @Override public void onServiceDiscovered(PeerHandle peer,byte[] bytes,List<byte[]> match){
                            if(scan!=s||s.completed||now()>=s.deadline||!authorized()||peer==null||s.candidates.size()>=CANDIDATE_LIMIT||s.candidates.containsKey(peer))return;
                            AwareDiscovery.Info info=AwareDiscovery.parse(bytes);if(info==null)return;
                            Candidate c=new Candidate(UUID.randomUUID().toString(),info.rendezvous(),now()+CANDIDATE_TTL_MS);s.candidates.put(peer,new CandidateState(c,peer,info));
                        }
                        @Override public void onMessageReceived(PeerHandle peer,byte[] message){Subscriber p=subscriber;if(scan==s&&p!=null&&p.owner==s&&peer.equals(p.peer)&&Arrays.equals(message,AwareDiscovery.ACK))requestSubscriberNetwork(p);}
                        @Override public void onSessionConfigFailed(){config.finish();if(scan==s)stopScanInternal(new IOException("Wi-Fi Aware subscribe failed"));}
                        @Override public void onSessionTerminated(){config.finish();if(scan==s)stopScanInternal(new IOException("Wi-Fi Aware discovery ended"));}
                    },handler);}catch(RuntimeException e){config.finish();if(scan==s)stopScanInternal(new IOException("Wi-Fi Aware subscribe unavailable"));}
                }
                @Override public void onAttachFailed(){attach.finish();if(scan==s)stopScanInternal(new IOException("Wi-Fi Aware attach failed"));}
            },handler);}catch(RuntimeException e){attach.finish();stopScanInternal(new IOException("Wi-Fi Aware attach unavailable"));return;}
            handler.postDelayed(()->{if(scan!=s||s.completed)return;if(!authorized()||s.discovery==null){stopScanInternal(new IOException("Wi-Fi Aware scan timed out before discovery"));return;}
                s.completed=true;ArrayList<Candidate> found=new ArrayList<>();for(CandidateState c:s.candidates.values())if(!c.publicValue.expired())found.add(c.publicValue);
                result.complete(Collections.unmodifiableList(found));handler.postDelayed(()->{if(scan==s&&subscriber==null)stopScanInternal(new IOException("Nearby candidates expired"));},CANDIDATE_TTL_MS);
            },timeout);
        });return result;
    }
    public CompletableFuture<Void> stopScan(){CompletableFuture<Void> result=new CompletableFuture<>();post(result,()->{stopScanInternal(new IOException("Nearby discovery stopped"));result.complete(null);});return result;}
    private void stopScanInternal(IOException reason){Scan s=scan;scan=null;if(subscriber!=null)stopSubscriber(subscriber,reason);if(s==null)return;s.candidates.clear();closeDiscovery(s.discovery);closeSession(s.attached);if(!s.result.isDone())s.result.completeExceptionally(reason);}

    /** Explicit single ephemeral kind-4 advertisement. No identity/address/node/key argument. */
    public CompletableFuture<Void> advertise(long durationMillis){
        long duration=bounded(durationMillis,ADVERTISEMENT_MAX_MS);CompletableFuture<Void> result=new CompletableFuture<>();
        post(result,()->{
            if(!rawLinksDrained()||advertisement!=null){result.completeExceptionally(new IOException("Nearby advertisement busy"));return;}
            Advertisement ad=new Advertisement(AwareDiscovery.fresh(rng),result,now()+duration);advertisement=ad;Ticket attach=new Ticket();
            try{aware.attach(new AttachCallback(){
                @Override public void onAttached(WifiAwareSession session){attach.finish();if(advertisement!=ad||!authorized()){closeSession(session);return;}ad.attached=session;Ticket config=new Ticket();
                    try{session.publish(new PublishConfig.Builder().setServiceName(AwareDiscovery.SERVICE).setServiceSpecificInfo(ad.info.wire()).setPublishType(PublishConfig.PUBLISH_TYPE_UNSOLICITED).build(),new DiscoverySessionCallback(){
                        @Override public void onPublishStarted(PublishDiscoverySession discovery){config.finish();if(advertisement!=ad||!authorized()){closeDiscovery(discovery);return;}ad.discovery=discovery;result.complete(null);}
                        @Override public void onMessageReceived(PeerHandle peer,byte[] message){if(advertisement==ad&&peer!=null&&Arrays.equals(message,AwareDiscovery.REQUEST)&&authorized())requestPublisherNetwork(ad,peer);}
                        @Override public void onSessionConfigFailed(){config.finish();if(advertisement==ad)stopAdvertisingInternal(new IOException("Wi-Fi Aware publish failed"));}
                        @Override public void onSessionTerminated(){config.finish();if(advertisement==ad)stopAdvertisingInternal(new IOException("Wi-Fi Aware advertisement ended"));}
                    },handler);}catch(RuntimeException e){config.finish();if(advertisement==ad)stopAdvertisingInternal(new IOException("Wi-Fi Aware publish unavailable"));}
                }
                @Override public void onAttachFailed(){attach.finish();if(advertisement==ad)stopAdvertisingInternal(new IOException("Wi-Fi Aware attach failed"));}
            },handler);}catch(RuntimeException failure){attach.finish();stopAdvertisingInternal(new IOException("Wi-Fi Aware attach unavailable"));return;}
            handler.postDelayed(()->{if(advertisement==ad&&!result.isDone())stopAdvertisingInternal(new IOException("Wi-Fi Aware advertise startup timed out"));},Math.min(duration,15_000));
            handler.postDelayed(()->{if(advertisement==ad)stopAdvertisingInternal(new IOException("Ephemeral advertisement expired"));},duration);
        });return result;
    }
    public CompletableFuture<Void> stopAdvertising(){CompletableFuture<Void> result=new CompletableFuture<>();post(result,()->{stopAdvertisingInternal(new IOException("Nearby advertisement stopped"));result.complete(null);});return result;}
    private void stopAdvertisingInternal(IOException reason){Advertisement ad=advertisement;advertisement=null;if(publisher!=null)stopPublisher(publisher,reason);if(acceptWaiting!=null){acceptWaiting.completeExceptionally(reason);acceptWaiting=null;}if(ad!=null){closeDiscovery(ad.discovery);closeSession(ad.attached);if(!ad.result.isDone())ad.result.completeExceptionally(reason);}}
    public CompletableFuture<RawLink> accept(long timeoutMillis){
        long timeout=bounded(timeoutMillis,60_000);CompletableFuture<RawLink> result=new CompletableFuture<>();post(result,()->{
            if(advertisement==null||acceptWaiting!=null){result.completeExceptionally(new IOException("Nearby accept unavailable/busy"));return;}
            if(publisher!=null&&publisher.link!=null&&!publisher.link.isClosed()&&!publisher.delivered){publisher.delivered=true;result.complete(publisher.link);return;}
            acceptWaiting=result;handler.postDelayed(()->{if(acceptWaiting==result){acceptWaiting=null;result.completeExceptionally(new IOException("Nearby accept timed out"));}},timeout);
        });return result;
    }
    public CompletableFuture<RawLink> connect(Candidate candidate){
        if(candidate==null)throw new IllegalArgumentException("Missing ephemeral candidate");CompletableFuture<RawLink> result=new CompletableFuture<>();post(result,()->{
            Scan s=scan;if(!rawLinksDrained()||s==null||!s.completed||s.discovery==null||subscriber!=null||candidate.expired()){result.completeExceptionally(new IOException("Nearby candidate unavailable"));return;}
            CandidateState match=null;for(CandidateState c:s.candidates.values())if(c.publicValue==candidate){match=c;break;}
            if(match==null){result.completeExceptionally(new IOException("Nearby candidate expired or foreign"));return;}s.candidates.remove(match.peer);
            Subscriber p=new Subscriber(match,s,result,now()+NETWORK_TIMEOUT_MS);subscriber=p;
            try{s.discovery.sendMessage(p.peer,AwareDiscovery.REQUEST_ID,AwareDiscovery.REQUEST.clone());}catch(RuntimeException failure){stopSubscriber(p,new IOException("Wi-Fi Aware request failed"));return;}
            handler.postDelayed(()->{if(subscriber==p&&p.link==null)stopSubscriber(p,new IOException("Wi-Fi Aware connection timed out"));},NETWORK_TIMEOUT_MS);
        });return result;
    }

    private NetworkRequest request(WifiAwareNetworkSpecifier specifier){return new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(specifier).build();}
    private void requestSubscriberNetwork(Subscriber p){
        if(subscriber!=p||p.networkRequested||!authorized()||now()>=p.deadline)return;p.networkRequested=true;
        try{WifiAwareNetworkSpecifier specifier=new WifiAwareNetworkSpecifier.Builder(p.owner.discovery,p.peer).setPskPassphrase(p.candidate.info.passphrase).build();
            registerNetwork(p,request(specifier));
        }catch(RuntimeException e){stopSubscriber(p,new IOException("Wi-Fi Aware data path failed"));}
    }
    private void requestPublisherNetwork(Advertisement ad,PeerHandle peer){
        if(publisher!=null||ad.discovery==null||!authorized()||now()>=ad.deadline)return;
        ServerSocket reserve=null;try{
            // Reserve ephemeral port on LOOPBACK only until the actual Aware IPv6 address exists.
            reserve=new ServerSocket();reserve.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),0),1);
            Publisher p=new Publisher(peer,ad,reserve,Math.min(ad.deadline,now()+NETWORK_TIMEOUT_MS));publisher=p;
            WifiAwareNetworkSpecifier specifier=new WifiAwareNetworkSpecifier.Builder(ad.discovery,peer).setPskPassphrase(ad.info.passphrase).setPort(p.port).build();
            registerNetwork(p,request(specifier));ad.discovery.sendMessage(peer,AwareDiscovery.ACK_ID,AwareDiscovery.ACK.clone());
            handler.postDelayed(()->{if(publisher==p&&p.link==null)stopPublisher(p,new IOException("Wi-Fi Aware peer timed out"));},Math.max(1,p.deadline-now()));
        }catch(IOException|RuntimeException failure){if(publisher!=null)stopPublisher(publisher,new IOException("Wi-Fi Aware publish data path failed"));else closeSocket(reserve);}
    }
    private boolean current(PathState p){return !p.retired.get()&&(p instanceof Subscriber?subscriber==p:publisher==p&&advertisement==((Publisher)p).owner);}
    private void registerNetwork(PathState p,NetworkRequest request){
        ConnectivityManager.NetworkCallback callback=new ConnectivityManager.NetworkCallback(){
            @Override public void onAvailable(Network n){if(current(p)&&authorized()){p.network=n;maybeStartSocket(p);}else unregister(this);}
            @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){
                if(!current(p)||!authorized()||!n.equals(p.network))return;
                if(!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE)||!(caps.getTransportInfo() instanceof WifiAwareNetworkInfo))return;
                WifiAwareNetworkInfo info=(WifiAwareNetworkInfo)caps.getTransportInfo();p.peerAddress=info.getPeerIpv6Addr();if(p instanceof Subscriber)((Subscriber)p).remotePort=info.getPort();maybeStartSocket(p);
            }
            @Override public void onLinkPropertiesChanged(Network n,LinkProperties properties){if(current(p)&&authorized()&&n.equals(p.network)){p.properties=properties;maybeStartSocket(p);}}
            @Override public void onLost(Network n){if(current(p))stopPath(p,new IOException("Wi-Fi Aware network lost"));else unregister(this);}
            @Override public void onUnavailable(){
                // Android has already removed a timed-out request.
                callbacks.remove(this);if(p.callback==this)p.callback=null;
                if(current(p))stopPath(p,new IOException("Wi-Fi Aware network unavailable"));
            }
        };p.callback=callback;callbacks.add(callback);try{connectivity.requestNetwork(request,callback,handler,(int)Math.max(1,p.deadline-now()));}catch(RuntimeException e){unregister(callback);throw e;}
    }
    private static Inet6Address scoped(Inet6Address address,NetworkInterface iface)throws UnknownHostException{
        if(address==null||!address.isLinkLocalAddress()||iface==null)throw new UnknownHostException("Expected Aware link-local IPv6");return Inet6Address.getByAddress(null,address.getAddress(),iface);
    }
    private void maybeStartSocket(PathState p){
        if(!current(p)||p.started||!authorized()||p.network==null||p.properties==null||p.peerAddress==null)return;
        if(p instanceof Subscriber&&(((Subscriber)p).remotePort<1||((Subscriber)p).remotePort>65535))return;
        try{
            NetworkInterface iface=NetworkInterface.getByName(p.properties.getInterfaceName());if(iface==null)throw new IOException("Aware interface unavailable");
            Inet6Address local=null;for(LinkAddress a:p.properties.getLinkAddresses())if(a.getAddress() instanceof Inet6Address&&a.getAddress().isLinkLocalAddress()){local=scoped((Inet6Address)a.getAddress(),iface);break;}
            if(local==null)return;Inet6Address peer=scoped(p.peerAddress,iface);if(local.equals(peer))throw new IOException("Invalid Aware peer address");
            p.started=true;if(p instanceof Subscriber)startSubscriberSocket((Subscriber)p,p.network,local,peer);else startPublisherSocket((Publisher)p,local,peer);
        }catch(IOException|RuntimeException e){stopPath(p,new IOException("Wi-Fi Aware link scope unavailable"));}
    }
    private void startSubscriberSocket(Subscriber p,Network network,Inet6Address local,Inet6Address peer){
        try{io.execute(()->{
            Socket socket=null;try{
                while(authorized()&&!p.retired.get()&&now()<p.deadline){
                    socket=network.getSocketFactory().createSocket();p.openingSocket=socket;if(!authorized()||p.retired.get())throw new IOException("Nearby scope closed");
                    try{socket.connect(new InetSocketAddress(peer,p.remotePort),(int)Math.max(1,Math.min(1500,p.deadline-now())));break;}
                    catch(IOException unavailable){workerClose(socket);p.openingSocket=null;socket=null;if(now()<p.deadline)Thread.sleep(150);}
                }
                if(socket==null||!socket.isConnected()||!validSocket(socket,local,peer)||!authorized()||p.retired.get())throw new IOException("Wi-Fi Aware socket scope rejected");
                final Socket connected=socket;
                if(!handler.post(()->registerRawLink(p,connected))){workerClose(connected);}socket=null;
            }catch(Exception e){workerClose(socket);handler.post(()->{if(current(p))stopPath(p,new IOException("Wi-Fi Aware client connection failed"));});}
        });}catch(RejectedExecutionException e){stopSubscriber(p,new IOException("Nearby socket worker unavailable"));}
    }
    private void startPublisherSocket(Publisher p,Inet6Address local,Inet6Address peer)throws IOException{
        // Never expose the announced port on non-Aware interfaces. The peer may
        // retry briefly while its matching NDP and our scoped listener settle.
        verifiedClose(p.reservation);p.reservation=null;
        ServerSocket server=new ServerSocket();p.listener=server;server.bind(new InetSocketAddress(local,p.port),1);
        server.setSoTimeout((int)Math.max(1,Math.min(2000,p.deadline-now())));
        try{io.execute(()->{
            Socket socket=null;try{
                while(authorized()&&!p.retired.get()&&now()<p.deadline){try{socket=server.accept();}catch(SocketTimeoutException timeout){continue;}
                    p.openingSocket=socket;if(validSocket(socket,local,peer))break;workerClose(socket);p.openingSocket=null;socket=null;
                }
                if(socket==null||!authorized()||p.retired.get())throw new IOException("Wi-Fi Aware peer unavailable");
                Socket connected=socket;if(!handler.post(()->registerRawLink(p,connected)))workerClose(connected);socket=null;
            }catch(Exception failure){workerClose(socket);handler.post(()->{if(current(p))stopPath(p,new IOException("Wi-Fi Aware listener failed"));});}
            finally{workerClose(server);}
        });}catch(RejectedExecutionException failure){stopPublisher(p,new IOException("Nearby socket worker unavailable"));}
    }
    private static boolean validSocket(Socket socket,Inet6Address local,Inet6Address peer){return socket.isConnected()&&local.equals(socket.getLocalAddress())&&peer.equals(socket.getInetAddress());}
    private void registerRawLink(PathState p,Socket socket){
        if(!current(p)||!authorized()||now()>=p.deadline||p.link!=null){closeSocket(socket);return;}
        try{p.link=new FramedRawLink(socket,this::authorized,()->handler.post(()->{if(current(p))stopPath(p,new IOException("Nearby link closed"));}),deadlines);p.openingSocket=null;
            if(p instanceof Subscriber)((Subscriber)p).result.complete(p.link);
            else if(acceptWaiting!=null){CompletableFuture<RawLink> accept=acceptWaiting;acceptWaiting=null;((Publisher)p).delivered=true;accept.complete(p.link);}
        }catch(IOException|RuntimeException failure){closeSocket(socket);stopPath(p,new IOException("Nearby raw link unavailable"));}
    }
    private void stopPath(PathState p,IOException reason){if(p instanceof Subscriber)stopSubscriber((Subscriber)p,reason);else stopPublisher((Publisher)p,reason);}
    private void stopSubscriber(Subscriber p,IOException reason){if(subscriber!=p)return;subscriber=null;releasePath(p);p.result.completeExceptionally(reason);if(scan==p.owner&&scan.completed)handler.postDelayed(()->{if(scan==p.owner&&subscriber==null)stopScanInternal(new IOException("Nearby discovery expired"));},CANDIDATE_TTL_MS);}
    private void stopPublisher(Publisher p,IOException reason){if(publisher!=p)return;publisher=null;verifiedClose(p.reservation);p.reservation=null;releasePath(p);if(acceptWaiting!=null){acceptWaiting.completeExceptionally(reason);acceptWaiting=null;}}
    private void releasePath(PathState p){p.retired.set(true);if(p.link!=null){p.link.close();if(!p.link.transportClosed())closeCleanupFailed=true;if(!p.link.drained())retiredLinks.add(p.link);}verifiedClose(p.openingSocket);verifiedClose(p.listener);unregister(p.callback);}
    private void verifiedClose(Socket socket){closeSocket(socket);if(socket!=null&&!socket.isClosed())closeCleanupFailed=true;}
    private void verifiedClose(ServerSocket socket){closeSocket(socket);if(socket!=null&&!socket.isClosed())closeCleanupFailed=true;}
    private void unregister(ConnectivityManager.NetworkCallback callback){if(callback!=null&&callbacks.remove(callback))try{connectivity.unregisterNetworkCallback(callback);}catch(RuntimeException failure){closeCleanupFailed=true;}}
    private void closeSession(WifiAwareSession session){if(session!=null)try{session.close();}catch(RuntimeException failure){closeCleanupFailed=true;}}
    private void closeDiscovery(DiscoverySession session){if(session!=null)try{session.close();}catch(RuntimeException failure){closeCleanupFailed=true;}}
    private static void closeSocket(java.io.Closeable socket){if(socket!=null)try{socket.close();}catch(IOException ignored){}}
    private void workerClose(Socket socket){closeSocket(socket);if(socket!=null&&!socket.isClosed())workerSocketCleanupFailed=true;}
    private void workerClose(ServerSocket socket){closeSocket(socket);if(socket!=null&&!socket.isClosed())workerSocketCleanupFailed=true;}

    /** User/session owner must await closed() before replacing authorization. */
    @Override public void close(){if(!closing.compareAndSet(false,true))return;if(!handler.post(this::beginClose)){io.shutdownNow();deadlines.shutdownNow();closed.completeExceptionally(new IOException("Nearby cleanup unavailable"));}}
    public CompletableFuture<Void> closed(){return closed;}
    private void beginClose(){
        handler.removeCallbacks(watchdog);IOException reason=new IOException("Nearby adapter closed");stopScanInternal(reason);stopAdvertisingInternal(reason);
        for(ConnectivityManager.NetworkCallback callback:new ArrayList<>(callbacks))unregister(callback);
        io.shutdownNow();deadlines.shutdownNow();closeDeadline=now()+25_000;finishClose();
    }
    private void finishClose(){
        // A late Android attach/config result is closed by the guarded callback; wait for its ticket.
        if((pendingPlatform>0||!io.isTerminated()||!deadlines.isTerminated()||!rawLinksDrained())&&now()<closeDeadline){handler.postDelayed(this::finishClose,100);return;}
        if(pendingPlatform>0||!io.isTerminated()||!deadlines.isTerminated()||closeCleanupFailed||workerSocketCleanupFailed||!rawLinksDrained())closed.completeExceptionally(new IOException("Nearby cleanup not fully confirmed"));else closed.complete(null);
        thread.quitSafely();
    }
}
