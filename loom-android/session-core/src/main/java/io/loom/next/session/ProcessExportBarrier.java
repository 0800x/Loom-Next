package io.loom.next.session;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/** A single process barrier survives Activity/controller recreation. Never
 * complete sign-out while a prior controller can still export plaintext. */
final class ProcessExportBarrier {
    private final ReentrantLock lock=new ReentrantLock();
    private final AtomicReference<Runnable> cancellation=new AtomicReference<>();

    Guard enter(Runnable cancel) {
        lock.lock();
        cancellation.set(cancel);
        return new Guard();
    }

    boolean cancelAndDrain(long timeout,TimeUnit unit)throws InterruptedException {
        Runnable pending=cancellation.get();
        if(pending!=null)pending.run();
        if(!lock.tryLock(timeout,unit))return false;
        lock.unlock();
        return true;
    }

    final class Guard implements AutoCloseable {
        private boolean closed;
        @Override public void close(){
            if(closed)return;
            closed=true;
            cancellation.set(null);
            lock.unlock();
        }
    }
}
