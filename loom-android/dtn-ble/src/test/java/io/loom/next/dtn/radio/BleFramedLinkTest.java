package io.loom.next.dtn.radio;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

/** Actual local TCP streams exercise generic BLE raw stream deadlines without radio claims. */
public final class BleFramedLinkTest {
    private static final class Fixture implements AutoCloseable {
        final ServerSocket server;final Socket peer,accepted;final BleFramedLink link;
        final ScheduledExecutorService deadlines=Executors.newSingleThreadScheduledExecutor();final AtomicBoolean active=new AtomicBoolean(true);final AtomicInteger closed=new AtomicInteger();
        Fixture()throws Exception{InetAddress loop=InetAddress.getByAddress(new byte[]{127,0,0,1});server=new ServerSocket(0,1,loop);peer=new Socket(loop,server.getLocalPort());peer.setSoTimeout(2000);accepted=server.accept();link=new BleFramedLink(accepted.getInputStream(),accepted.getOutputStream(),accepted,active::get,accepted::isClosed,closed::incrementAndGet,deadlines);}
        public void close()throws IOException{link.close();peer.close();server.close();deadlines.shutdownNow();}
    }
    @Test public void actualStreamOriginalFrameBoundary()throws Exception{
        try(Fixture f=new Fixture()){
            byte[] max=new byte[RawLink.MAX_FRAME_BYTES];for(int i=0;i<max.length;i++)max[i]=(byte)(i*13+1);ExecutorService worker=Executors.newSingleThreadExecutor();try{
                Future<?> sending=worker.submit(()->{try{f.link.send(max,3000);}catch(IOException e){throw new RuntimeException(e);}});DataInputStream in=new DataInputStream(f.peer.getInputStream());assertEquals(max.length,in.readInt());byte[] actual=new byte[max.length];in.readFully(actual);assertArrayEquals(max,actual);sending.get(4,TimeUnit.SECONDS);
                byte[] small={1,7,-1};DataOutputStream out=new DataOutputStream(f.peer.getOutputStream());out.writeInt(small.length);out.write(small);out.flush();assertArrayEquals(small,f.link.receive(1000));assertFalse(f.link.isClosed());
            }finally{worker.shutdownNow();}f.link.close();assertTrue(f.link.drained());assertEquals(1,f.closed.get());
        }
    }
    @Test public void absoluteWatchdogAbortsBlockedStreamWithoutSoTimeout()throws Exception{
        try(Fixture f=new Fixture()){
            f.peer.getOutputStream().write(new byte[]{0,0});long start=System.nanoTime();fails(()->f.link.receive(200));assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1500);assertTrue(f.link.drained());assertEquals(1,f.closed.get());
        }
        try(Fixture f=new Fixture()){
            DataOutputStream out=new DataOutputStream(f.peer.getOutputStream());out.writeInt(20);out.flush();ExecutorService worker=Executors.newSingleThreadExecutor();Future<?> trickle=worker.submit(()->{try{for(int i=0;i<20;i++){out.writeByte(i);out.flush();Thread.sleep(40);}}catch(Exception ignored){}});
            try{long start=System.nanoTime();fails(()->f.link.receive(180));assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1500);assertTrue(f.link.drained());}finally{trickle.cancel(true);worker.shutdownNow();}
        }
    }
    @Test public void malformedSizeRevocationAndExternalCloseDrain()throws Exception{
        for(int size:new int[]{0,-1,RawLink.MAX_FRAME_BYTES+1})try(Fixture f=new Fixture()){DataOutputStream out=new DataOutputStream(f.peer.getOutputStream());out.writeInt(size);out.flush();fails(()->f.link.receive(1000));assertTrue(f.link.drained());}
        try(Fixture f=new Fixture()){f.active.set(false);fails(()->{f.link.send(new byte[]{1},1000);return null;});assertTrue(f.link.drained());}
        try(Fixture f=new Fixture()){
            ExecutorService worker=Executors.newSingleThreadExecutor();Future<?> reading=worker.submit(()->{try{f.link.receive(10_000);throw new AssertionError("Unexpected frame");}catch(IOException expected){}});
            try{Thread.sleep(60);f.link.close();reading.get(2,TimeUnit.SECONDS);assertTrue(f.link.drained());assertEquals(1,f.closed.get());}finally{worker.shutdownNow();}
        }
    }
    private interface IO {Object run()throws IOException;}
    private static void fails(IO action)throws Exception{try{action.run();fail("Expected terminal raw failure");}catch(IOException expected){}}
}
