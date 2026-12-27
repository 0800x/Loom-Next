/* Original Loom 320KiB big-endian raw stream framing; BLE close-watchdog adaptation GPL-3.0. */
package io.loom.next.dtn.radio;
import java.io.*;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/** BluetoothSocket has no SO_TIMEOUT; every read/write has an absolute
 * scheduled close deadline. Close aborts the underlying actual CoC socket. */
final class BleFramedLink implements RawLink {
    private final InputStream input;private final OutputStream output;private final Closeable socket;
    private final BooleanSupplier authorized,transportClosed;private final Runnable onClose;private final ScheduledExecutorService deadlines;
    private final AtomicBoolean closed=new AtomicBoolean(),cleanupFailed=new AtomicBoolean();private final AtomicInteger active=new AtomicInteger();
    private final ReentrantLock reader=new ReentrantLock(),writer=new ReentrantLock();
    BleFramedLink(InputStream in,OutputStream out,Closeable socket,BooleanSupplier authorized,BooleanSupplier transportClosed,Runnable onClose,ScheduledExecutorService deadlines){
        input=new BufferedInputStream(in);output=new BufferedOutputStream(out);this.socket=socket;this.authorized=authorized;this.transportClosed=transportClosed;this.onClose=onClose;this.deadlines=deadlines;
    }
    private long bounded(long ms){if(ms<100||ms>60_000)throw new IllegalArgumentException("BLE raw timeout out of bounds");return ms;}
    private void guard()throws IOException{if(closed.get()||!authorized.getAsBoolean()){close();throw new IOException("BLE raw authorization expired");}}
    private ScheduledFuture<?> alarm(AtomicBoolean done,long ms){return deadlines.schedule(()->{if(done.compareAndSet(false,true))close();},ms,TimeUnit.MILLISECONDS);}
    @Override public void send(byte[] frame,long timeoutMillis)throws IOException{
        if(frame==null||frame.length<1||frame.length>MAX_FRAME_BYTES)throw new IllegalArgumentException("BLE frame out of bounds");long timeout=bounded(timeoutMillis);
        if(!writer.tryLock())throw new IOException("Concurrent BLE write denied");active.incrementAndGet();AtomicBoolean done=new AtomicBoolean();ScheduledFuture<?> timer=null;byte[] copy=frame.clone();
        try{guard();timer=alarm(done,timeout);DataOutputStream out=new DataOutputStream(output);out.writeInt(copy.length);out.write(copy);out.flush();guard();if(!done.compareAndSet(false,true))throw new IOException("BLE write expired");}
        catch(IOException|RuntimeException failure){close();throw new IOException("BLE raw write failed");}
        finally{done.set(true);if(timer!=null)timer.cancel(false);Arrays.fill(copy,(byte)0);active.decrementAndGet();writer.unlock();}
    }
    @Override public byte[] receive(long timeoutMillis)throws IOException{
        long timeout=bounded(timeoutMillis);if(!reader.tryLock())throw new IOException("Concurrent BLE read denied");active.incrementAndGet();AtomicBoolean done=new AtomicBoolean();ScheduledFuture<?> timer=null;byte[] header=new byte[4],body=null;boolean success=false;
        try{guard();timer=alarm(done,timeout);long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeout);readExact(header,until);
            int length=((header[0]&255)<<24)|((header[1]&255)<<16)|((header[2]&255)<<8)|(header[3]&255);if(length<1||length>MAX_FRAME_BYTES)throw new IOException("BLE frame size rejected");
            body=new byte[length];readExact(body,until);guard();if(!done.compareAndSet(false,true))throw new IOException("BLE read expired");success=true;return body;
        }catch(IOException|RuntimeException failure){close();throw new IOException("BLE raw read failed");}
        finally{done.set(true);if(timer!=null)timer.cancel(false);Arrays.fill(header,(byte)0);if(!success&&body!=null)Arrays.fill(body,(byte)0);active.decrementAndGet();reader.unlock();}
    }
    private void readExact(byte[] bytes,long until)throws IOException{int offset=0;while(offset<bytes.length){guard();if(System.nanoTime()>=until)throw new IOException("BLE read timed out");int n=input.read(bytes,offset,bytes.length-offset);if(n<0)throw new EOFException("BLE raw link ended");if(n>0)offset+=n;}if(System.nanoTime()>until)throw new IOException("BLE read timed out");}
    @Override public boolean isClosed(){return closed.get();}
    boolean drained(){try{return closed.get()&&active.get()==0&&!cleanupFailed.get()&&transportClosed.getAsBoolean();}catch(RuntimeException e){return false;}}
    @Override public void close(){if(!closed.compareAndSet(false,true))return;try{socket.close();}catch(IOException|RuntimeException failure){cleanupFailed.set(true);}try{onClose.run();}catch(RuntimeException ignored){}}
}
