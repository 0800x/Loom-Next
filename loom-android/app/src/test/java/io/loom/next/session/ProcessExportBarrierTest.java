package io.loom.next.session;

import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class ProcessExportBarrierTest {
    @Test public void priorControllerBlockedExportPreventsNewControllerSignout() throws Exception {
        ProcessExportBarrier shared=new ProcessExportBarrier();
        CountDownLatch started=new CountDownLatch(1),providerRelease=new CountDownLatch(1);
        AtomicBoolean canceled=new AtomicBoolean();
        Thread prior=new Thread(()->{
            try(ProcessExportBarrier.Guard ignored=shared.enter(()->canceled.set(true))){
                started.countDown();
                providerRelease.await();
            }catch(InterruptedException e){Thread.currentThread().interrupt();}
        });
        prior.start();
        try {
            assertTrue(started.await(2,TimeUnit.SECONDS));
            // New controller must cancel the old operation and fail closed
            // while the prior provider ignores cancellation.
            assertFalse(shared.cancelAndDrain(20,TimeUnit.MILLISECONDS));
            assertTrue(canceled.get());
        } finally { providerRelease.countDown();prior.join(2000); }
        assertFalse(prior.isAlive());
        assertTrue(shared.cancelAndDrain(2,TimeUnit.SECONDS));
    }
}
