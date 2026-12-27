/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import java.io.*;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Neutral account lifecycle gate: no native/MLS dependency. One instance per actual account
 * vault pathname, survives Activity recreation. Lock order: external media drain (if needed),
 * this gate, AccountEnrollment.LOCK, vault. Never acquire writer while holding a read lease.
 * A group lease downgrades the process writer to reader while keeping the exclusive OS file
 * lock; cross-process account mutation cannot race it. OS lock is per account vault, not group. */
final class EnrollmentMutationBarrier {
    private static final long DEFAULT_MS=5000;
    private static final Map<String,EnrollmentMutationBarrier> GATES=new HashMap<>();
    static EnrollmentMutationBarrier forVault(KeystoreVault vault){File lock=vault.enrollmentLockFile();String path=lock.getAbsolutePath();synchronized(GATES){EnrollmentMutationBarrier existing=GATES.get(path);if(existing==null){existing=new EnrollmentMutationBarrier(lock);GATES.put(path,existing);}return existing;}}
    static final class Binding {
        final String origin,nodeId,accountId,identityId,deviceId;
        Binding(String origin,AccountApi.Session s){this.origin=Objects.requireNonNull(origin);nodeId=Objects.requireNonNull(s.nodeId);accountId=Objects.requireNonNull(s.accountId);identityId=Objects.requireNonNull(s.identityId);deviceId=Objects.requireNonNull(s.deviceId);}
        public boolean equals(Object other){if(!(other instanceof Binding))return false;Binding b=(Binding)other;return origin.equals(b.origin)&&nodeId.equals(b.nodeId)&&accountId.equals(b.accountId)&&identityId.equals(b.identityId)&&deviceId.equals(b.deviceId);}
        public int hashCode(){return Objects.hash(origin,nodeId,accountId,identityId,deviceId);}
    }
    private final ReentrantReadWriteLock gate=new ReentrantReadWriteLock(true);
    private final File path;private volatile long epoch;
    private EnrollmentMutationBarrier(File path){this.path=path;}
    private static IOException busy(){return new IOException("Account operation busy; enrollment unchanged");}
    Read read()throws IOException{try{if(!gate.readLock().tryLock(DEFAULT_MS,TimeUnit.MILLISECONDS))throw busy();return new Read();}catch(InterruptedException e){Thread.currentThread().interrupt();throw busy();}}
    final class Read implements AutoCloseable{private final Thread owner=Thread.currentThread();private boolean closed;public void close(){if(owner!=Thread.currentThread())throw new IllegalStateException("Wrong enrollment reader thread");if(!closed){closed=true;gate.readLock().unlock();}}}
    Mutation mutate()throws IOException{return mutate(DEFAULT_MS);}
    Mutation mutate(long timeoutMillis)throws IOException{
        if(timeoutMillis<1||gate.getReadHoldCount()!=0||gate.isWriteLockedByCurrentThread())throw new IllegalStateException("Nested enrollment mutation is forbidden");
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);boolean held=false,transferred=false;RandomAccessFile file=null;FileLock os=null;
        try{if(!gate.writeLock().tryLock(timeoutMillis,TimeUnit.MILLISECONDS))throw busy();held=true;
            file=new RandomAccessFile(path,"rw");do{try{os=file.getChannel().tryLock();}catch(OverlappingFileLockException ignored){}if(os!=null)break;if(System.nanoTime()>=deadline)throw busy();Thread.sleep(25);}while(true);
            if(epoch==Long.MAX_VALUE)throw new IOException("Enrollment gate exhausted");epoch++;
            Mutation result=new Mutation(file,os,epoch);transferred=true;return result;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw busy();}
        finally{if(!transferred){if(os!=null)try{os.release();}catch(IOException ignored){}if(file!=null)try{file.close();}catch(IOException ignored){}if(held)gate.writeLock().unlock();}}
    }
    final class Mutation implements AutoCloseable{
        private final Thread owner=Thread.currentThread();private final long generation;private RandomAccessFile file;private FileLock os;private boolean closed;
        Mutation(RandomAccessFile file,FileLock os,long generation){this.file=file;this.os=os;this.generation=generation;}
        private void check(){if(closed||owner!=Thread.currentThread()||!gate.isWriteLockedByCurrentThread()||os==null||!os.isValid())throw new IllegalStateException("Enrollment mutation unavailable");}
        /** Atomically downgrade JVM lock; retain OS exclusive lock until scoped reader closes. */
        Lease downgrade(Binding binding){check();Objects.requireNonNull(binding);Lease lease=new Lease(binding,generation,file,os);gate.readLock().lock();file=null;os=null;closed=true;gate.writeLock().unlock();return lease;}
        @Override public void close()throws IOException{if(owner!=Thread.currentThread())throw new IllegalStateException("Wrong enrollment writer thread");if(closed)return;closed=true;try{if(os!=null)os.release();}finally{try{if(file!=null)file.close();}finally{gate.writeLock().unlock();}}}
    }
    final class Lease implements AutoCloseable{
        final Binding binding;private final long generation;private final Thread owner=Thread.currentThread();private final RandomAccessFile file;private final FileLock os;private boolean closed;
        Lease(Binding binding,long generation,RandomAccessFile file,FileLock os){this.binding=binding;this.generation=generation;this.file=file;this.os=os;}
        boolean isCurrent(Binding tested){return !closed&&Thread.currentThread()==owner&&generation==epoch&&os.isValid()&&binding.equals(tested)&&gate.getReadHoldCount()>0;}
        void require(Binding tested){if(!isCurrent(tested))throw new SecurityException("Enrollment scope changed");}
        @Override public void close()throws IOException{if(owner!=Thread.currentThread())throw new IllegalStateException("Wrong scoped enrollment worker");if(closed)return;closed=true;try{os.release();}finally{try{file.close();}finally{gate.readLock().unlock();}}}
    }
}
