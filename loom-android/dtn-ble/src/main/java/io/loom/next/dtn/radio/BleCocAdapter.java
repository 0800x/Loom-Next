/* Adapted from LoomBleBridge.kt (5c42a25faefcbda0b59c3ad77c32cba6e4e88b42),
 * original Loom GPL-3.0; exact source and license in dtn-aware/reference-original. */
package io.loom.next.dtn.radio;

import android.annotation.TargetApi;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.*;
import java.io.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Actual Android29+ BLE L2CAP CoC. Original insecure platform link is NOT
 * trust: mandatory original DtnNearbySession mutual bootstrap/protected frames. */
@TargetApi(29)
public final class BleCocAdapter implements AutoCloseable {
    public interface Authority { boolean active(); }
    public static final long CANDIDATE_TTL_MS=120_000,CONNECT_TIMEOUT_MS=20_000,ADVERTISEMENT_MAX_MS=60_000;
    private static final int CANDIDATE_LIMIT=16,EVENT_LIMIT=32,QUEUE_LIMIT=12;
    private static final ParcelUuid UUID=new ParcelUuid(BleDiscovery.SERVICE_UUID);
    public static final class Candidate {
        public final String handle,rendezvousId;public final long expiresAtElapsedMillis;public final int signalStrength;
        private Candidate(String r,long at,int rssi){handle=java.util.UUID.randomUUID().toString();rendezvousId=r;expiresAtElapsedMillis=at;signalStrength=rssi;}
        public boolean expired(){return SystemClock.elapsedRealtime()>=expiresAtElapsedMillis;}
    }
    private static final class Found {final Candidate value;final BluetoothDevice device;final int psm;final String address;
        Found(Candidate v,BluetoothDevice d,int psm,String address){value=v;device=d;this.psm=psm;this.address=address;}}
    private static final class Scan {
        final BluetoothLeScanner scanner;final CompletableFuture<List<Candidate>> result;final long deadline;ScanCallback callback;
        Scan(BluetoothLeScanner scanner,CompletableFuture<List<Candidate>> result,long deadline){this.scanner=scanner;this.result=result;this.deadline=deadline;}
    }
    private static final class Advertisement {
        final BluetoothLeAdvertiser advertiser;final BluetoothServerSocket server;final CompletableFuture<Void> result;final long deadline;
        AdvertiseCallback callback;boolean pending=true,stopIssued,serverClosed;volatile boolean stopped;CompletableFuture<Void> stopResult;
        Advertisement(BluetoothLeAdvertiser advertiser,BluetoothServerSocket server,CompletableFuture<Void> result,long deadline){this.advertiser=advertiser;this.server=server;this.result=result;this.deadline=deadline;}
    }
    private static final class Pending {
        final Found found;final CompletableFuture<RawLink> result;final long deadline;final AtomicBoolean retired=new AtomicBoolean();volatile BluetoothSocket socket;
        Pending(Found found,CompletableFuture<RawLink> result,long deadline){this.found=found;this.result=result;this.deadline=deadline;}
    }
    private final Context app;private final BluetoothAdapter adapter;private final Authority authority;private final HandlerThread thread;private final Handler handler;
    private final AtomicBoolean closing=new AtomicBoolean();private final AtomicInteger queued=new AtomicInteger(),scanEvents=new AtomicInteger();private final CompletableFuture<Void> closed=new CompletableFuture<>();
    private final ThreadPoolExecutor io=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(2),r->{Thread t=new Thread(r,"Loom BLE socket worker");t.setDaemon(true);return t;});
    private final ScheduledThreadPoolExecutor deadlines=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"Loom BLE frame deadline");t.setDaemon(true);return t;});
    private final SecureRandom rng=new SecureRandom();private final LinkedHashMap<String,Found> candidates=new LinkedHashMap<>();
    private Scan scan;private Advertisement ad;private Pending outgoing;private boolean scanUsed,advertiseUsed,connectUsed,incomingDelivered,cleanupFailed;
    private volatile BluetoothSocket incomingOpening;private volatile boolean workerCleanupFailed;private BleFramedLink incomingLink,outgoingLink;private CompletableFuture<RawLink> acceptWaiting;private long closeDeadline;
    private final Runnable watchdog=this::watchdogTick;
    public static BleCapability.Snapshot capability(Context c){return BleCapability.inspect(c);}
    /** Opening only allocates local control state; no scan/advertisement/enable prompt. */
    public static BleCocAdapter open(Context context,Authority authority){
        if(context==null||authority==null||!authority.active())throw new SecurityException("Explicit nearby authorization required");
        if(capability(context).status!=BleCapability.Status.READY)throw new IllegalStateException("BLE not ready");
        return new BleCocAdapter(context.getApplicationContext(),authority);
    }
    private BleCocAdapter(Context app,Authority authority){this.app=app;this.authority=authority;BluetoothManager manager=(BluetoothManager)app.getSystemService(Context.BLUETOOTH_SERVICE);adapter=manager==null?null:manager.getAdapter();if(adapter==null)throw new IllegalStateException("BLE unavailable");
        deadlines.setRemoveOnCancelPolicy(true);thread=new HandlerThread("Loom BLE control");thread.start();handler=new Handler(thread.getLooper());handler.postDelayed(watchdog,200);}
    private long now(){return SystemClock.elapsedRealtime();}
    private boolean authorized(){try{return !closing.get()&&authority.active()&&capability(app).status==BleCapability.Status.READY;}catch(RuntimeException failure){return false;}}
    private long bounded(long value,long max){if(value<100||value>max)throw new IllegalArgumentException("BLE timeout out of bounds");return value;}
    private IOException error(String safe){return new IOException(safe);}
    private void post(CompletableFuture<?> result,Runnable task){
        if(closing.get()){result.completeExceptionally(error("BLE closed"));return;}if(queued.incrementAndGet()>QUEUE_LIMIT){queued.decrementAndGet();result.completeExceptionally(error("BLE busy"));return;}
        if(!handler.post(()->{try{if(!authorized()){result.completeExceptionally(error("Nearby authorization unavailable"));close();}else task.run();}catch(RuntimeException e){result.completeExceptionally(error("BLE operation failed"));close();}finally{queued.decrementAndGet();}})){queued.decrementAndGet();result.completeExceptionally(error("BLE control unavailable"));}
    }
    private void watchdogTick(){if(!authorized()){close();return;}handler.postDelayed(watchdog,200);}

    /** One explicit scan round, actual service-data filter and no emitted device address. */
    public CompletableFuture<List<Candidate>> scan(long timeoutMillis){
        long timeout=bounded(timeoutMillis,30_000);CompletableFuture<List<Candidate>> result=new CompletableFuture<>();post(result,()->{
            if(scanUsed||!capability(app).canScan){result.completeExceptionally(error("BLE scan unavailable/busy"));return;}scanUsed=true;candidates.clear();BluetoothLeScanner scanner=adapter.getBluetoothLeScanner();if(scanner==null){result.completeExceptionally(error("BLE scanner unavailable"));return;}
            Scan s=new Scan(scanner,result,now()+timeout);scan=s;s.callback=new ScanCallback(){
                @Override public void onScanResult(int type,ScanResult value){queueScan(s,value);}
                @Override public void onBatchScanResults(List<ScanResult> values){if(values!=null)for(int i=0;i<Math.min(values.size(),EVENT_LIMIT);i++)queueScan(s,values.get(i));}
                @Override public void onScanFailed(int code){handler.post(()->{if(scan==s)stopScanInternal(error("BLE discovery failed"));});}
            };
            try{ScanFilter filter=new ScanFilter.Builder().setServiceData(UUID,BleDiscovery.filterData(),BleDiscovery.filterMask()).build();ScanSettings settings=new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build();scanner.startScan(Collections.singletonList(filter),settings,s.callback);}
            catch(RuntimeException failure){stopScanInternal(error("BLE discovery could not start"));return;}
            handler.postDelayed(()->{if(scan==s)finishScan(s);},timeout);
        });return result;
    }
    private void queueScan(Scan s,ScanResult value){if(closing.get())return;if(scanEvents.incrementAndGet()>EVENT_LIMIT){scanEvents.decrementAndGet();return;}if(!handler.post(()->{try{recordScan(s,value);}finally{scanEvents.decrementAndGet();}}))scanEvents.decrementAndGet();}
    private void recordScan(Scan s,ScanResult value){
        if(scan!=s||!authorized()||now()>=s.deadline||value==null||value.getScanRecord()==null||value.getDevice()==null||candidates.size()>=CANDIDATE_LIMIT)return;
        try{BleDiscovery.Info info=BleDiscovery.parse(value.getScanRecord().getServiceData(UUID));if(info==null)return;BluetoothDevice device=value.getDevice();String address=device.getAddress();if(address==null||address.isEmpty()||address.equals("02:00:00:00:00:00"))return;
            String key=address+":"+info.psm;if(candidates.containsKey(key))return;Candidate c=new Candidate(info.rendezvous(),now()+CANDIDATE_TTL_MS,Math.max(-127,Math.min(20,value.getRssi())));candidates.put(key,new Found(c,device,info.psm,address));
        }catch(RuntimeException failure){/* permission/adapter may have changed; watchdog closes */}
    }
    private boolean stopPlatformScan(Scan s){try{s.scanner.stopScan(s.callback);return true;}catch(RuntimeException failure){cleanupFailed=true;return false;}}
    private void finishScan(Scan s){if(scan!=s)return;scan=null;if(!stopPlatformScan(s)){s.result.completeExceptionally(error("BLE scan cleanup not confirmed"));close();return;}
        ArrayList<Candidate> list=new ArrayList<>();for(Found f:candidates.values())if(!f.value.expired())list.add(f.value);s.result.complete(Collections.unmodifiableList(list));}
    private void stopScanInternal(IOException reason){Scan s=scan;scan=null;if(s!=null){stopPlatformScan(s);s.result.completeExceptionally(reason);}candidates.clear();}
    public CompletableFuture<Void> stopScan(){CompletableFuture<Void> result=new CompletableFuture<>();post(result,()->{boolean failed=cleanupFailed;stopScanInternal(error("BLE scan stopped"));if(cleanupFailed&&!failed)result.completeExceptionally(error("BLE scan cleanup not confirmed"));else result.complete(null);});return result;}

    /** Actual dynamic LE CoC PSM, random rotating kind-4 discovery, no name/TxPower/account fields. */
    public CompletableFuture<Void> advertise(long durationMillis){long duration=bounded(durationMillis,ADVERTISEMENT_MAX_MS);CompletableFuture<Void> result=new CompletableFuture<>();post(result,()->{
        if(advertiseUsed||!capability(app).canAdvertise){result.completeExceptionally(error("BLE advertise unavailable/busy"));return;}advertiseUsed=true;BluetoothLeAdvertiser advertiser=adapter.getBluetoothLeAdvertiser();if(advertiser==null){result.completeExceptionally(error("BLE advertiser unavailable"));return;}
        BluetoothServerSocket server;try{server=adapter.listenUsingInsecureL2capChannel();}catch(IOException|RuntimeException failure){result.completeExceptionally(error("BLE L2CAP listener unavailable"));return;}
        Advertisement current=new Advertisement(advertiser,server,result,now()+duration);ad=current;BleDiscovery.Info info;
        try{info=BleDiscovery.fresh(server.getPsm(),rng);}catch(RuntimeException failure){current.pending=false;stopAd(current,error("Invalid actual BLE PSM"),true);return;}
        current.callback=new AdvertiseCallback(){
            @Override public void onStartSuccess(AdvertiseSettings settings){if(!handler.post(()->{current.pending=false;if(closing.get()||current.stopped||ad!=current||!authorized()){current.stopIssued=false;stopAd(current,error("BLE advertisement no longer authorized"),true);return;}result.complete(null);startAcceptLoop(current);}))bestEffortLateStop(current);}
            @Override public void onStartFailure(int code){handler.post(()->{current.pending=false;stopAd(current,error("BLE advertisement failed"),true);});}
        };
        try{AdvertiseSettings settings=new AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW).setConnectable(true).setTimeout((int)duration).build();
            AdvertiseData data=new AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false).addServiceData(UUID,info.wire()).build();advertiser.startAdvertising(settings,data,current.callback);
        }catch(RuntimeException failure){current.pending=false;stopAd(current,error("BLE advertisement unavailable"),true);return;}
        handler.postDelayed(()->{if(ad==current&&!result.isDone())stopAd(current,error("BLE advertisement start timed out"),true);},Math.min(duration,15_000));
        handler.postDelayed(()->{if(ad==current&&!current.stopped)stopAd(current,error("BLE ephemeral advertisement expired"),true);},duration);
    });return result;}
    private void bestEffortLateStop(Advertisement current){try{if(current.callback!=null)current.advertiser.stopAdvertising(current.callback);}catch(RuntimeException ignored){}try{current.server.close();}catch(IOException|RuntimeException ignored){}}
    private void stopAd(Advertisement current,IOException reason,boolean closeIncoming){
        if(current==null)return;current.stopped=true;boolean stopped=true;
        if(!current.stopIssued&&current.callback!=null)try{current.advertiser.stopAdvertising(current.callback);current.stopIssued=true;}catch(RuntimeException failure){cleanupFailed=true;stopped=false;}
        if(!current.serverClosed)try{current.server.close();current.serverClosed=true;}catch(IOException|RuntimeException failure){cleanupFailed=true;stopped=false;}
        if(!current.result.isDone())current.result.completeExceptionally(reason);
        if(closeIncoming){verifiedClose(incomingOpening);if(incomingLink!=null)incomingLink.close();if(acceptWaiting!=null){acceptWaiting.completeExceptionally(reason);acceptWaiting=null;}}
        if(current.stopResult!=null&&!current.pending){if(stopped&&!cleanupFailed)current.stopResult.complete(null);else current.stopResult.completeExceptionally(error("BLE advertisement cleanup not confirmed"));}
    }
    public CompletableFuture<Void> stopAdvertising(){CompletableFuture<Void> result=new CompletableFuture<>();post(result,()->{
        Advertisement current=ad;if(current==null){result.complete(null);return;}if(current.stopResult!=null&&!current.stopResult.isDone()){result.completeExceptionally(error("BLE advertisement stop pending"));return;}current.stopResult=result;stopAd(current,error("BLE advertisement stopped"),true);
        handler.postDelayed(()->{if(!result.isDone()){result.completeExceptionally(error("BLE advertisement cleanup timed out"));close();}},20_000);
    });return result;}
    private void startAcceptLoop(Advertisement current){
        try{io.execute(()->{BluetoothSocket socket=null;try{
            while(authorized()&&!current.stopped&&now()<current.deadline){
                try{socket=current.server.accept((int)Math.max(1,Math.min(1000,current.deadline-now())));break;}
                catch(IOException unavailable){if(current.stopped||!authorized()||now()>=current.deadline)break;Thread.sleep(100);}
            }
            incomingOpening=socket;if(socket==null||current.stopped||!authorized()||!socket.isConnected())throw error("BLE incoming link unavailable");
            BluetoothSocket accepted=socket;if(!handler.post(()->registerIncoming(current,accepted)))workerClose(accepted);socket=null;
        }catch(Exception failure){workerClose(socket);handler.post(()->{if(ad==current&&!current.stopped)stopAd(current,error("BLE listener ended"),true);});}});}catch(RejectedExecutionException failure){stopAd(current,error("BLE socket worker unavailable"),true);}
    }
    private void registerIncoming(Advertisement current,BluetoothSocket socket){
        if(closing.get()||ad!=current||current.stopped||!authorized()||incomingLink!=null||!socket.isConnected()){verifiedClose(socket);return;}
        try{incomingLink=makeLink(socket);incomingOpening=null;
            // Exactly one incoming peer per ephemeral PSM. No continued advertising with accepted socket.
            stopAd(current,error("BLE single incoming link accepted"),false);
            if(acceptWaiting!=null){CompletableFuture<RawLink> accepted=acceptWaiting;acceptWaiting=null;incomingDelivered=true;accepted.complete(incomingLink);}
        }catch(IOException|RuntimeException failure){verifiedClose(socket);stopAd(current,error("BLE incoming raw stream unavailable"),true);}
    }
    public CompletableFuture<RawLink> accept(long timeoutMillis){long timeout=bounded(timeoutMillis,60_000);CompletableFuture<RawLink> result=new CompletableFuture<>();post(result,()->{
        if(incomingDelivered||acceptWaiting!=null){result.completeExceptionally(error("BLE accept already used/busy"));return;}
        if(incomingLink!=null&&!incomingLink.isClosed()){incomingDelivered=true;result.complete(incomingLink);return;}
        if(ad==null||ad.stopped){result.completeExceptionally(error("BLE advertiser unavailable"));return;}acceptWaiting=result;
        handler.postDelayed(()->{if(acceptWaiting==result){acceptWaiting=null;result.completeExceptionally(error("BLE accept timed out"));}},timeout);
    });return result;}
    public CompletableFuture<RawLink> connect(Candidate candidate){
        if(candidate==null)throw new IllegalArgumentException("Missing ephemeral BLE candidate");CompletableFuture<RawLink> result=new CompletableFuture<>();post(result,()->{
            if(connectUsed||scan!=null||candidate.expired()){result.completeExceptionally(error("BLE connection unavailable/busy"));return;}
            Found found=null;for(Found entry:candidates.values())if(entry.value==candidate){found=entry;break;}
            if(found==null){result.completeExceptionally(error("BLE candidate expired or foreign"));return;}
            connectUsed=true;candidates.clear();Pending p=new Pending(found,result,now()+CONNECT_TIMEOUT_MS);outgoing=p;startConnect(p);
            handler.postDelayed(()->{if(outgoing==p&&outgoingLink==null)retireOutgoing(p,error("BLE connection timed out"));},CONNECT_TIMEOUT_MS);
        });return result;
    }
    private void startConnect(Pending p){
        try{io.execute(()->{BluetoothSocket socket=null;try{
            if(!authorized()||p.retired.get())throw error("BLE authorization expired");
            socket=p.found.device.createInsecureL2capChannel(p.found.psm);p.socket=socket;
            if(!authorized()||p.retired.get())throw error("BLE authorization expired");socket.connect();
            if(!authorized()||p.retired.get()||now()>=p.deadline||!socket.isConnected()||socket.getRemoteDevice()==null||!p.found.address.equalsIgnoreCase(socket.getRemoteDevice().getAddress()))throw error("BLE peer scope rejected");
            BluetoothSocket connected=socket;if(!handler.post(()->registerOutgoing(p,connected)))workerClose(connected);socket=null;
        }catch(IOException|RuntimeException failure){workerClose(socket);handler.post(()->{if(outgoing==p)retireOutgoing(p,error("BLE L2CAP connection failed"));});}});}catch(RejectedExecutionException failure){retireOutgoing(p,error("BLE socket worker unavailable"));}
    }
    private void registerOutgoing(Pending p,BluetoothSocket socket){
        if(closing.get()||!authorized()||outgoing!=p||p.retired.get()||now()>=p.deadline||!socket.isConnected()){verifiedClose(socket);return;}
        try{outgoingLink=makeLink(socket);p.socket=null;p.result.complete(outgoingLink);}
        catch(IOException|RuntimeException failure){verifiedClose(socket);retireOutgoing(p,error("BLE outgoing raw stream unavailable"));}
    }
    private void retireOutgoing(Pending p,IOException reason){if(p==null)return;p.retired.set(true);verifiedClose(p.socket);p.result.completeExceptionally(reason);}
    private BleFramedLink makeLink(BluetoothSocket socket)throws IOException{
        return new BleFramedLink(socket.getInputStream(),socket.getOutputStream(),socket,this::authorized,()->!socket.isConnected(),()->{},deadlines);
    }
    @Override public void close(){if(!closing.compareAndSet(false,true))return;if(!handler.post(this::beginClose)){io.shutdownNow();deadlines.shutdownNow();closed.completeExceptionally(error("BLE cleanup unavailable"));}}
    public CompletableFuture<Void> closed(){return closed;}
    private void beginClose(){
        handler.removeCallbacks(watchdog);IOException reason=error("BLE bearer closed");stopScanInternal(reason);if(ad!=null)stopAd(ad,reason,true);if(outgoing!=null)retireOutgoing(outgoing,reason);
        if(incomingLink!=null)incomingLink.close();if(outgoingLink!=null)outgoingLink.close();verifiedClose(incomingOpening);
        if(acceptWaiting!=null){acceptWaiting.completeExceptionally(reason);acceptWaiting=null;}io.shutdownNow();deadlines.shutdownNow();closeDeadline=now()+25_000;finishClose();
    }
    private void finishClose(){
        boolean drained=(ad==null||!ad.pending)&&io.isTerminated()&&deadlines.isTerminated()&&(incomingLink==null||incomingLink.drained())&&(outgoingLink==null||outgoingLink.drained());
        if(!drained&&now()<closeDeadline){handler.postDelayed(this::finishClose,100);return;}
        if(!drained||cleanupFailed||workerCleanupFailed)closed.completeExceptionally(error("BLE cleanup not fully confirmed"));else closed.complete(null);thread.quitSafely();
    }
    private void verifiedClose(BluetoothSocket socket){if(socket!=null)try{socket.close();if(socket.isConnected())cleanupFailed=true;}catch(IOException|RuntimeException failure){cleanupFailed=true;}}
    private void workerClose(BluetoothSocket socket){if(socket!=null)try{socket.close();if(socket.isConnected())workerCleanupFailed=true;}catch(IOException|RuntimeException failure){workerCleanupFailed=true;}}
}
