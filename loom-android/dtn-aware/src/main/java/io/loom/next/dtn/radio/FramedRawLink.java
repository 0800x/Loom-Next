/* Derived from original Loom Wi-Fi Aware bridge a1fa8096..., GPL-3.0. */
package io.loom.next.dtn.radio;

import java.io.*;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/** Original four-byte big-endian size framing. A timeout is terminal; never
 * resume after a partial header/body and interpret the tail as a new frame. */
final class FramedRawLink implements RawLink {
    private final Socket socket;
    private final InputStream input;
    private final OutputStream output;
    private final BooleanSupplier authorized;
    private final Runnable onClose;
    private final ScheduledExecutorService deadlines;
    private final AtomicBoolean closed=new AtomicBoolean();
    private final AtomicInteger active=new AtomicInteger();
    private final ReentrantLock reader=new ReentrantLock(),writer=new ReentrantLock();
    FramedRawLink(Socket socket,BooleanSupplier authorized,Runnable onClose,ScheduledExecutorService deadlines)throws IOException{
        this.socket=socket;this.authorized=authorized;this.onClose=onClose;this.deadlines=deadlines;
        if(!socket.isConnected()||socket.isClosed())throw new IOException("Raw link unavailable");
        socket.setTcpNoDelay(true);input=new BufferedInputStream(socket.getInputStream());output=new BufferedOutputStream(socket.getOutputStream());
    }
    private long timeout(long millis){if(millis<100||millis>60_000)throw new IllegalArgumentException("Raw link timeout out of bounds");return millis;}
    private void guard()throws IOException{if(closed.get()||!authorized.getAsBoolean()){close();throw new IOException("Raw link authorization expired");}}
    @Override public void send(byte[] frame,long timeoutMillis)throws IOException{
        if(frame==null||frame.length==0||frame.length>MAX_FRAME_BYTES)throw new IllegalArgumentException("Raw frame out of bounds");
        long timeout=timeout(timeoutMillis);if(!writer.tryLock())throw new IOException("Concurrent raw write denied");
        active.incrementAndGet();byte[] copy=null;AtomicBoolean done=new AtomicBoolean();ScheduledFuture<?> alarm=null;
        try{
            guard();copy=frame.clone();alarm=deadlines.schedule(()->{if(done.compareAndSet(false,true))close();},timeout,TimeUnit.MILLISECONDS);
            DataOutputStream data=new DataOutputStream(output);data.writeInt(copy.length);data.write(copy);data.flush();
            guard();if(!done.compareAndSet(false,true))throw new SocketTimeoutException("Raw write timed out");
        }catch(IOException|RuntimeException failure){close();throw new IOException("Raw write failed");}
        finally{done.set(true);if(alarm!=null)alarm.cancel(false);if(copy!=null)Arrays.fill(copy,(byte)0);active.decrementAndGet();writer.unlock();}
    }
    @Override public byte[] receive(long timeoutMillis)throws IOException{
        long timeout=timeout(timeoutMillis);if(!reader.tryLock())throw new IOException("Concurrent raw read denied");
        active.incrementAndGet();byte[] header=new byte[4],body=null;boolean success=false;
        try{
            guard();long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeout);readExact(header,until);
            int length=((header[0]&255)<<24)|((header[1]&255)<<16)|((header[2]&255)<<8)|(header[3]&255);
            if(length<1||length>MAX_FRAME_BYTES)throw new IOException("Raw frame size rejected");
            body=new byte[length];readExact(body,until);guard();success=true;return body;
        }catch(IOException|RuntimeException failure){close();throw new IOException("Raw read failed");}
        finally{Arrays.fill(header,(byte)0);if(!success&&body!=null)Arrays.fill(body,(byte)0);active.decrementAndGet();reader.unlock();}
    }
    private void readExact(byte[] bytes,long until)throws IOException{
        int offset=0;while(offset<bytes.length){guard();long remaining=until-System.nanoTime();if(remaining<=0)throw new SocketTimeoutException("Raw read timed out");
            socket.setSoTimeout((int)Math.max(1,TimeUnit.NANOSECONDS.toMillis(remaining)));int n=input.read(bytes,offset,bytes.length-offset);if(n<0)throw new EOFException("Raw link ended");if(n==0)continue;offset+=n;
        }
        if(System.nanoTime()>until)throw new SocketTimeoutException("Raw read timed out");
    }
    @Override public boolean isClosed(){return closed.get();}
    boolean transportClosed(){return socket.isClosed();}
    boolean drained(){return closed.get()&&socket.isClosed()&&active.get()==0;}
    @Override public void close(){if(!closed.compareAndSet(false,true))return;try{socket.close();}catch(IOException ignored){}try{onClose.run();}catch(RuntimeException ignored){}}
}
