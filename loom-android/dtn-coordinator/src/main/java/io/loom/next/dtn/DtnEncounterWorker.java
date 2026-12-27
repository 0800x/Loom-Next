/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.dtn;

import io.loom.next.dtn.radio.RawLink;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Actual original kind-4 generic DTN encounter, one custody owner thread.
 * Raw radio must already exist, and caller must hold live enrolled scope lease.
 * No last-copy probe, recipient intake, gateway, node delivery or fake receipt. */
public final class DtnEncounterWorker {
    public enum Role { INITIATOR, RESPONDER }
    public enum Failure { NONE, AUTHORIZATION, LINK_OR_PROTOCOL, STORAGE_FULL, CUSTODY }
    public static final class Result {
        public final boolean authenticated,turnCompleted;public final int attempted,outboundHopAccepted,inboundStored,inboundDuplicates,negativeProbes,expired;public final Failure failure;
        private Result(Progress p,Failure failure){authenticated=p.authenticated;turnCompleted=p.turnCompleted;attempted=p.attempted;outboundHopAccepted=p.outbound;inboundStored=p.inbound;inboundDuplicates=p.duplicates;negativeProbes=p.probes;expired=p.expired;this.failure=failure;}
        public boolean recipientDeliveryConfirmed(){return false;}
    }
    private static final class Progress {boolean authenticated,turnCompleted;int attempted,outbound,inbound,duplicates,probes,expired;}
    private static final int MAX_PACKETS=8;private static final long ROUND_MS=45_000,ACK_TIMEOUT_MS=20_000,HELLO_TIMEOUT_MS=15_000,RETRY_DELAY_MS=5_000;
    private final RawLink raw;private final DtnCustody custody;private final DtnNearbySession.Signer signer;private final BooleanSupplier current;private final LongSupplier wall;
    private final boolean allowCarry;private final int budget;private final Role role;private final Runnable authenticatedCallback;private final long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(ROUND_MS);
    private final Progress progress=new Progress();private DtnNearbySession session;
    private DtnEncounterWorker(Role role,RawLink raw,DtnCustody custody,DtnNearbySession.Signer signer,boolean allowCarry,int budget,BooleanSupplier current,LongSupplier wall,Runnable authenticatedCallback){
        if(role==null||raw==null||custody==null||signer==null||current==null||wall==null||authenticatedCallback==null||budget<1||budget>MAX_PACKETS)throw new IllegalArgumentException("Invalid scoped DTN encounter");
        this.role=role;this.raw=raw;this.custody=custody;this.signer=signer;this.allowCarry=allowCarry;this.budget=budget;this.current=current;this.wall=wall;this.authenticatedCallback=authenticatedCallback;
    }
    public static Result run(Role role,RawLink raw,DtnCustody custody,DtnNearbySession.Signer signer,boolean localCanStoreCarry,int maxPackets,BooleanSupplier current,LongSupplier wall,Runnable authenticatedCallback){
        return new DtnEncounterWorker(role,raw,custody,signer,localCanStoreCarry,maxPackets,current,wall,authenticatedCallback).run();
    }
    private boolean stillCurrent(){try{return current.getAsBoolean();}catch(RuntimeException unavailable){return false;}}
    private void requireCurrent(){if(!current.getAsBoolean())throw new SecurityException("DTN scope retired");}
    private long timeout(long requested)throws IOException{requireCurrent();long remaining=TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime());if(remaining<100)throw new IOException("DTN encounter expired");return Math.min(requested,remaining);}
    private long now(){requireCurrent();return wall.getAsLong();}
    private void send(byte[] bytes,long ms)throws IOException{requireCurrent();try{raw.send(bytes,timeout(ms));requireCurrent();}finally{Arrays.fill(bytes,(byte)0);}}
    private byte[] receive(long ms)throws IOException{requireCurrent();byte[] bytes=raw.receive(timeout(ms));try{requireCurrent();return bytes;}catch(RuntimeException failure){Arrays.fill(bytes,(byte)0);throw failure;}}
    private DtnNearbySession handshake()throws IOException{
        DtnNearbySession.Signer scoped=new DtnNearbySession.Signer(){public byte[] devicePublicKey(){requireCurrent();return signer.devicePublicKey();}public byte[] sign(byte[] data){requireCurrent();byte[] result=signer.sign(data);requireCurrent();return result;}};
        if(role==Role.INITIATOR){try(DtnNearbySession.Initiator init=DtnNearbySession.initiate(scoped,allowCarry,now())){
            send(init.hello(),HELLO_TIMEOUT_MS);byte[] remote=receive(HELLO_TIMEOUT_MS);try{if(remote.length>DtnNearbySession.MAX_HELLO_BYTES)throw new IOException("DTN hello bound");return init.finish(remote,now());}finally{Arrays.fill(remote,(byte)0);}
        }}else{
            byte[] hello=receive(HELLO_TIMEOUT_MS);DtnNearbySession.Response response=null;try{if(hello.length>DtnNearbySession.MAX_HELLO_BYTES)throw new IOException("DTN hello bound");response=DtnNearbySession.respond(hello,scoped,allowCarry,now());send(response.hello(),HELLO_TIMEOUT_MS);DtnNearbySession result=response.session;response=null;return result;}
            finally{Arrays.fill(hello,(byte)0);if(response!=null)response.close();}
        }
    }
    private Result run(){Failure failure=Failure.NONE;try{
        requireCurrent();progress.expired+=custody.expireDue(now());session=handshake();requireCurrent();session.enableDuplex(role==Role.INITIATOR);progress.authenticated=true;authenticatedCallback.run();
        if(role==Role.INITIATOR){forward(budget,Collections.emptySet());int reverse=allowCarry?budget:0;send(session.sendDuplexTurn(reverse),ACK_TIMEOUT_MS);if(reverse>0){int end=receiveTurn(budget,new HashSet<>());if(end!=0)throw new IOException("Unexpected reverse turn");}}
        else{Set<String> received=new HashSet<>();int reverse=receiveTurn(budget,received);if(reverse>0){forward(Math.min(budget,reverse),received);send(session.sendDuplexTurn(0),ACK_TIMEOUT_MS);}}
        requireCurrent();progress.turnCompleted=true;
    }catch(SecurityException retired){failure=Failure.AUTHORIZATION;}
    catch(DtnCustody.Full full){failure=Failure.STORAGE_FULL;}
    catch(DtnCustody.Conflict conflict){failure=Failure.CUSTODY;}
    catch(IOException|IllegalArgumentException linkFailure){failure=Failure.LINK_OR_PROTOCOL;}
    catch(Exception other){failure=stillCurrent()?Failure.CUSTODY:Failure.AUTHORIZATION;}
    finally{
        // A missing ACK is ambiguous. Never refund/replan the exact reservation.
        if(session!=null){try{if(failure!=Failure.NONE&&stillCurrent()){long at=wall.getAsLong();custody.deferAndAbandonLink(session,at,at+RETRY_DELAY_MS);}else custody.abandonLink(session);}
            catch(Exception cleanup){if(failure==Failure.NONE)failure=Failure.CUSTODY;session.close();}finally{session.close();}}
        try{raw.close();}catch(RuntimeException cleanup){if(failure==Failure.NONE)failure=Failure.LINK_OR_PROTOCOL;}
    }
        return new Result(progress,failure);
    }
    private void forward(int limit,Set<String> excluded)throws Exception{
        requireCurrent();if(!session.remoteCanStoreCarry())return;
        HashSet<String> attempted=new HashSet<>(excluded);int count=0;long at=now();
        for(DtnCustody.Prepared pending:custody.preparedForPeer(session,at,DtnCustody.MAX_PAGE)){
            if(count>=limit)break;if(!attempted.add(pending.packetId))continue;DtnCustody.Prepared exact=custody.prepareOrResume(pending.packetId,session,now());if(exact==null)continue;transmit(exact);count++;
        }
        if(count>=limit)return;
        for(DtnCustody.Packet packet:custody.eligibleForPeer(session,now(),DtnCustody.MAX_PAGE)){
            if(count>=limit)break;if(!attempted.add(packet.packetId))continue;DtnCustody.Prepared exact=custody.prepareOrResume(packet.packetId,session,now());if(exact==null)continue;transmit(exact);count++;
        }
    }
    private void transmit(DtnCustody.Prepared exact)throws Exception{
        progress.attempted++;byte[] protectedFrame=custody.protectPrepared(exact,session,now());send(protectedFrame,ACK_TIMEOUT_MS);
        byte[] ack=receive(ACK_TIMEOUT_MS);try{DtnCustody.AckResult result=custody.receiveProtectedAck(session,ack,now());
            if(result.recipientDeliveryConfirmed())throw new SecurityException("Unexpected recipient authority");
            if(result.status==DtnCustody.AckStatus.HOP_ACCEPTED||result.status==DtnCustody.AckStatus.ALREADY_ACCEPTED)progress.outbound++;else if(result.status==DtnCustody.AckStatus.EXPIRED)progress.expired++;
        }finally{Arrays.fill(ack,(byte)0);}
    }
    /** Process both original controls and generic protected transfers, bounded
     * by local policy. Negative probe does not mutate any packet/copy state. */
    private int receiveTurn(int limit,Set<String> received)throws Exception{
        int processed=0;while(processed<=limit){byte[] wire=receive(processed==0?ACK_TIMEOUT_MS:5_000);try{
            DtnNearbySession.Incoming incoming=session.receiveDuplex(wire);
            if(incoming.kind==DtnNearbySession.IncomingKind.TURN)return incoming.turnBudget;
            if(processed>=limit)throw new IOException("DTN peer exceeded packet budget");processed++;
            if(incoming.kind==DtnNearbySession.IncomingKind.PROBE_REJECTED){send(incoming.protectedProbeRejection(),ACK_TIMEOUT_MS);progress.probes++;continue;}
            if(!allowCarry)throw new SecurityException("Generic store/carry disabled");
            DtnCustody.Intake intake=custody.receiveProtectedTransfer(session,wire,now());if(intake.recipientDeliveryConfirmed())throw new SecurityException("Unexpected recipient authority");
            received.add(incoming.packetId);if(intake.disposition==DtnCustody.Disposition.ACCEPTED)progress.inbound++;else progress.duplicates++;
            send(intake.protectedAck(),ACK_TIMEOUT_MS);
        }finally{Arrays.fill(wire,(byte)0);}}
        throw new IOException("DTN peer did not yield turn");
    }
}
