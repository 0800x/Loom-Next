/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Neutral in-process application session ownership/admission fence.
 *
 * A single application-scoped instance must dominate all actual writer,
 * network, media, group and DTN admission. It is not a mutex around a stale
 * store snapshot, an OS/process lock, an enrollment credential lease, a
 * scheduler, or a proof that a resource is closed. No app linkage here.
 * Owner must separately acquire/verify EnrollmentMutationBarrier and hold
 * the sole durable writer. UI observer tickets have no I/O authority.
 */
public final class SessionExecutionOwner {
    public enum State { IDLE, RUNNING, RETIRING, POISONED }
    public static final class Scope {
        private final String origin,node,account,identity,device;
        /** Caller supplies the exact already authenticated enrollment binding.
         * This class does not authenticate or normalize arbitrary endpoints. */
        public Scope(String origin,String node,String account,String identity,String device){
            this.origin=field(origin,1024);this.node=field(node,256);this.account=field(account,256);this.identity=field(identity,256);this.device=field(device,256);
        }
        private static String field(String s,int max){if(s==null||s.isEmpty()||s.length()>max||!s.equals(s.trim()))throw new IllegalArgumentException("Invalid session scope");for(int i=0;i<s.length();i++)if(s.charAt(i)<32||s.charAt(i)==127)throw new IllegalArgumentException("Invalid session scope");return s;}
        @Override public boolean equals(Object other){if(!(other instanceof Scope))return false;Scope s=(Scope)other;return origin.equals(s.origin)&&node.equals(s.node)&&account.equals(s.account)&&identity.equals(s.identity)&&device.equals(s.device);}
        @Override public int hashCode(){return Objects.hash(origin,node,account,identity,device);}
        @Override public String toString(){return "SessionScope[opaque]";}
    }
    public static final class Owner {
        private final SessionExecutionOwner gate;private final Scope scope;private final long generation;
        private Owner(SessionExecutionOwner gate,Scope scope,long generation){this.gate=gate;this.scope=scope;this.generation=generation;}
        @Override public String toString(){return "SessionOwner[opaque]";}
    }
    public static final class Observer {
        private final Owner owner;private final long serial;
        private Observer(Owner owner,long serial){this.owner=owner;this.serial=serial;}
        @Override public String toString(){return "SessionObserver[opaque]";}
    }
    public static final class Drain {
        private final CompletableFuture<Void> actual;
        private Drain(CompletableFuture<Void> actual){this.actual=actual;}
        /** A caller can complete only its derived observation, not the gate's
         * private proof future. Never use a caller-mutated child as authority. */
        public CompletionStage<Void> completion(){return actual.thenApply(ignored->null);}
    }
    private State state=State.IDLE;
    private Owner owner;private Observer observer;private long generation,observerSerial;private int operations,resources;
    private CompletableFuture<Void> drain;

    public synchronized State state(){return state;}
    public synchronized Owner start(Scope scope){
        Objects.requireNonNull(scope);if(state!=State.IDLE||owner!=null||operations!=0||resources!=0)throw unavailable();
        if(generation==Long.MAX_VALUE){state=State.POISONED;throw unavailable();}
        owner=new Owner(this,scope,++generation);observer=null;drain=null;state=State.RUNNING;return owner;
    }
    private boolean exact(Owner candidate){return candidate!=null&&candidate.gate==this&&candidate==owner&&candidate.generation==generation;}
    public synchronized boolean current(Owner candidate,Scope scope){return state==State.RUNNING&&exact(candidate)&&candidate.scope.equals(scope);}
    private static IllegalStateException unavailable(){return new IllegalStateException("Session owner unavailable or drain unconfirmed");}

    /** Acquire only at actual worker task entry, not queue submission.
     * Hold through network, durable mutation, native callback cleanup and
     * credential lease close. Check again immediately before each external
     * side effect and durable commit; retirement invalidates even active permits.
     * An already-started wire/provider request may finish; drain must wait/cancel.
     */
    public synchronized Operation enter(Owner candidate,Scope scope){
        if(!current(candidate,scope)||operations==Integer.MAX_VALUE)throw unavailable();
        operations++;return new Operation(candidate,Thread.currentThread());
    }
    public final class Operation implements AutoCloseable {
        private final Owner admitted;private final Thread thread;private boolean closed;
        private Operation(Owner admitted,Thread thread){this.admitted=admitted;this.thread=thread;}
        public boolean current(){
            synchronized(SessionExecutionOwner.this){return thread==Thread.currentThread()&&!closed&&state==State.RUNNING&&exact(admitted);}
        }
        public void requireCurrent(){if(!current())throw new SecurityException("Session operation retired");}
        @Override public void close(){
            synchronized(SessionExecutionOwner.this){
                if(thread!=Thread.currentThread())throw new IllegalStateException("Wrong session operation thread");
                if(closed)return;closed=true;
                if(!exact(admitted)||operations<=0)throw new IllegalStateException("Session operation invariant");
                operations--;
            }
        }
        @Override public String toString(){return "SessionOperation[opaque]";}
    }
    /** Register each actual long-lived/async owner resource BEFORE opening it:
     * writer, network transport, media provider/worker, group/call/DTN radio,
     * native handle, scheduler. The registration remains outstanding until
     * that exact resource's own close/drain proof (not merely cancellation
     * requested). This is an ownership fence, not an implementation of close. */
    public synchronized Resource registerResource(Owner candidate,Scope scope){
        if(!current(candidate,scope)||resources==Integer.MAX_VALUE)throw unavailable();
        resources++;return new Resource(candidate);
    }
    public final class Resource {
        private final Owner admitted;private boolean finished;
        private Resource(Owner admitted){this.admitted=admitted;}
        /** Completion may arrive on the component's actual cleanup dispatcher. */
        public void proveDrained(){
            synchronized(SessionExecutionOwner.this){
                if(finished)return;if(!exact(admitted)||resources<=0)throw unavailable();
                finished=true;resources--;
            }
        }
        /** Never substitute a failure/timeout with a success proof. */
        public void failUnconfirmed(){
            CompletableFuture<Void> failed;
            synchronized(SessionExecutionOwner.this){
                if(finished)return;if(!exact(admitted)||resources<=0)throw unavailable();
                finished=true;resources--;state=State.POISONED;observer=null;if(drain==null)drain=new CompletableFuture<>();failed=drain;
            }
            failed.completeExceptionally(unavailable());
        }
        @Override public String toString(){return "SessionResource[opaque]";}
    }
    /** UI main-thread observer epoch. Attach/re-attach does not create writer,
     * credentials, operation or restart a retired session. */
    public synchronized Observer attach(Owner candidate,Scope scope){
        if(!current(candidate,scope)||observerSerial==Long.MAX_VALUE)throw unavailable();
        observer=new Observer(candidate,++observerSerial);return observer;
    }
    public synchronized void detach(Observer ticket){if(ticket!=null&&ticket==observer)observer=null;}
    /** Check at actual main-thread delivery, not merely when posting callback.
     * UI attach/detach/presentation must share its serial main dispatcher;
     * synchronously obscure UI before retiring from another lifecycle path. */
    public synchronized boolean current(Observer ticket){
        return state==State.RUNNING&&ticket!=null&&ticket==observer&&ticket.serial==observerSerial&&exact(ticket.owner);
    }

    /** Irreversibly stop admission and invalidate UI observer tickets before
     * starting cancellation/drain. Does not wait or claim resources stopped. */
    public synchronized Drain retire(Owner candidate){
        if(!exact(candidate))throw unavailable();
        if(state==State.RETIRING||state==State.POISONED){if(drain==null)throw unavailable();return new Drain(drain);}
        if(state!=State.RUNNING)throw unavailable();
        state=State.RETIRING;observer=null;drain=new CompletableFuture<>();return new Drain(drain);
    }
    /** Owner calls only after actual dispatcher sentinel, all I/O/native/media
     * stops and file/DB/lease closures are positively confirmed. The gate
     * refuses proof while any operation lease or registered resource remains. Never call on timeout. */
    public void resourcesDrained(Owner candidate){
        CompletableFuture<Void> proven;
        synchronized(this){
            if(!exact(candidate)||state!=State.RETIRING||operations!=0||resources!=0||drain==null)throw unavailable();
            proven=drain;state=State.IDLE;owner=null;observer=null;
        }
        proven.complete(null);
    }
    /** Timeout, uncertain cleanup, worker failure or unrecoverable invariant.
     * Immediately retire admission; instance remains poisoned even if old
     * work later exits. Only process-level recovery/reconciliation may create
     * a new owner manager, not an ordinary Activity recreation. */
    public void poison(Owner candidate){
        CompletableFuture<Void> failed;
        synchronized(this){
            if(!exact(candidate)||state!=State.RUNNING&&state!=State.RETIRING&&state!=State.POISONED)throw unavailable();
            if(state==State.POISONED)return;
            state=State.POISONED;observer=null;if(drain==null)drain=new CompletableFuture<>();failed=drain;
        }
        failed.completeExceptionally(unavailable());
    }
}
