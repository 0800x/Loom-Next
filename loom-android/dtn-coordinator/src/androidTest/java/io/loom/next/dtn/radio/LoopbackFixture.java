/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.dtn.radio;
import java.net.*;
import java.util.concurrent.*;
/** Exact production framing, over two real local TCP sockets; no simulated radio. */
public final class LoopbackFixture implements AutoCloseable {
    private final ScheduledExecutorService deadlines=Executors.newScheduledThreadPool(2);
    public final RawLink a,b;
    public LoopbackFixture() throws Exception {
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
            Socket x=new Socket(InetAddress.getLoopbackAddress(),server.getLocalPort()),y=server.accept();
            a=new FramedRawLink(x,()->true,()->{},deadlines);
            b=new FramedRawLink(y,()->true,()->{},deadlines);
        }
    }
    public void close(){a.close();b.close();deadlines.shutdownNow();}
}
