/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SessionExecutionOwnerTest {
    private static SessionExecutionOwner.Scope scope(String device){return new SessionExecutionOwner.Scope("https://node.example","node-one","account-one","identity-one",device);}
    @Test public void singleOwnerExactScopeAndObserverGeneration(){
        SessionExecutionOwner gate=new SessionExecutionOwner();SessionExecutionOwner.Scope s=scope("device-one");SessionExecutionOwner.Owner a=gate.start(s);
        assertThrows(IllegalStateException.class,()->gate.start(s));assertFalse(gate.current(a,scope("device-two")));assertThrows(IllegalStateException.class,()->gate.enter(a,scope("device-two")));
        SessionExecutionOwner.Observer old=gate.attach(a,s),next=gate.attach(a,s);assertFalse(gate.current(old));assertTrue(gate.current(next));gate.detach(old);assertTrue(gate.current(next));gate.detach(next);assertFalse(gate.current(next));assertTrue(gate.current(a,s));
        SessionExecutionOwner other=new SessionExecutionOwner();SessionExecutionOwner.Owner alien=other.start(s);assertFalse(gate.current(alien,s));assertThrows(IllegalStateException.class,()->gate.enter(alien,s));
    }
    @Test public void retireRejectsQueuedAndRequiresAllResourceProof()throws Exception{
        SessionExecutionOwner g=new SessionExecutionOwner();SessionExecutionOwner.Scope s=scope("one");SessionExecutionOwner.Owner owner=g.start(s);SessionExecutionOwner.Observer obs=g.attach(owner,s);SessionExecutionOwner.Resource media=g.registerResource(owner,s);
        CountDownLatch started=new CountDownLatch(1),retire=new CountDownLatch(1),done=new CountDownLatch(1);ExecutorService worker=Executors.newSingleThreadExecutor();
        try{
            Future<?> active=worker.submit(()->{try(SessionExecutionOwner.Operation op=g.enter(owner,s)){op.requireCurrent();started.countDown();assertTrue(retire.await(3,TimeUnit.SECONDS));assertFalse(op.current());assertThrows(SecurityException.class,op::requireCurrent);assertTrue(done.await(3,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}});
            assertTrue(started.await(3,TimeUnit.SECONDS));Future<Boolean> queued=worker.submit(()->{try(SessionExecutionOwner.Operation op=g.enter(owner,s)){return false;}catch(IllegalStateException stale){return true;}});
            SessionExecutionOwner.Drain drain=g.retire(owner);retire.countDown();assertFalse(g.current(obs));assertFalse(g.current(owner,s));assertThrows(IllegalStateException.class,()->g.start(s));assertThrows(IllegalStateException.class,()->g.resourcesDrained(owner));assertFalse(drain.completion().toCompletableFuture().isDone());
            done.countDown();active.get(3,TimeUnit.SECONDS);assertTrue(queued.get(3,TimeUnit.SECONDS));assertFalse(drain.completion().toCompletableFuture().isDone());
            // A caller can complete its own observation but cannot fake actual resource drain.
            drain.completion().toCompletableFuture().complete(null);assertFalse(drain.completion().toCompletableFuture().isDone());assertThrows(IllegalStateException.class,()->g.start(s));
            assertThrows(IllegalStateException.class,()->g.resourcesDrained(owner));media.proveDrained();media.proveDrained();g.resourcesDrained(owner);drain.completion().toCompletableFuture().get(3,TimeUnit.SECONDS);assertEquals(SessionExecutionOwner.State.IDLE,g.state());SessionExecutionOwner.Owner replacement=g.start(s);
            assertFalse(g.current(owner,s));assertTrue(g.current(replacement,s));assertThrows(IllegalStateException.class,()->g.retire(owner));assertThrows(IllegalStateException.class,()->g.resourcesDrained(owner));
        }finally{retire.countDown();done.countDown();worker.shutdownNow();}
    }
    @Test public void poisonNeverReopensAfterLateCleanup()throws Exception{
        SessionExecutionOwner g=new SessionExecutionOwner();SessionExecutionOwner.Scope s=scope("one");SessionExecutionOwner.Owner owner=g.start(s);SessionExecutionOwner.Operation op=g.enter(owner,s);SessionExecutionOwner.Drain drain=g.retire(owner);
        g.poison(owner);assertEquals(SessionExecutionOwner.State.POISONED,g.state());assertThrows(ExecutionException.class,()->drain.completion().toCompletableFuture().get());assertFalse(op.current());op.close();op.close();assertThrows(IllegalStateException.class,()->g.resourcesDrained(owner));assertThrows(IllegalStateException.class,()->g.start(s));
    }
    @Test public void failedResourceCannotBeReclassifiedAsSuccessfulDrain()throws Exception{
        SessionExecutionOwner g=new SessionExecutionOwner();SessionExecutionOwner.Scope s=scope("one");SessionExecutionOwner.Owner owner=g.start(s);SessionExecutionOwner.Resource radio=g.registerResource(owner,s),writer=g.registerResource(owner,s);SessionExecutionOwner.Drain drain=g.retire(owner);
        assertThrows(IllegalStateException.class,()->g.registerResource(owner,s));writer.proveDrained();assertThrows(IllegalStateException.class,()->g.resourcesDrained(owner));
        radio.failUnconfirmed();radio.proveDrained();assertEquals(SessionExecutionOwner.State.POISONED,g.state());assertThrows(ExecutionException.class,()->drain.completion().toCompletableFuture().get());assertThrows(IllegalStateException.class,()->g.resourcesDrained(owner));assertThrows(IllegalStateException.class,()->g.start(s));
    }
    @Test public void operationThreadAffinityAndPoisonWhileRunning()throws Exception{
        SessionExecutionOwner g=new SessionExecutionOwner();SessionExecutionOwner.Scope s=scope("one");SessionExecutionOwner.Owner owner=g.start(s);SessionExecutionOwner.Operation op=g.enter(owner,s);ExecutorService foreign=Executors.newSingleThreadExecutor();
        try{foreign.submit(()->{assertFalse(op.current());assertThrows(SecurityException.class,op::requireCurrent);assertThrows(IllegalStateException.class,op::close);}).get(3,TimeUnit.SECONDS);assertTrue(op.current());
            g.poison(owner);assertFalse(op.current());op.close();assertThrows(ExecutionException.class,()->g.retire(owner).completion().toCompletableFuture().get());assertThrows(IllegalStateException.class,()->g.start(s));
        }finally{foreign.shutdownNow();}
    }
}
