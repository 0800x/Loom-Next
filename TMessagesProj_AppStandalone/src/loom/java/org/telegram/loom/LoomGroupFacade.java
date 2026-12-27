/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;

import android.app.Activity;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountEnrollment;
import java.util.List;

/** Always-compiled restricted group boundary; default app does not load or
 * link the optional OpenMLS implementation. The exact local candidate class
 * is packaged only by the explicit guarded Gradle property. */
interface LoomGroupFacade extends AutoCloseable {
    enum Status { READY, WAITING_WELCOME, CATCHING_UP, LOCAL_ONLY, INACTIVE, RETRY_PENDING, VERIFY_DEVICE, FAILED, BUSY, QUEUED, SENT, CREATED }
    enum Action { PREPARE, REFRESH, DEVICE_CONFIRM, CREATE, SEND, READ, RETRY }
    enum Role { OWNER, ADMIN, MEMBER, NONE }
    enum Delivery { RECEIVED, SENT, READ, QUEUED, FAILED }
    final class Row {
        final String id,title,preview;final Status status;final Role role;final boolean canSend,hasUnread,unreadUncertain;
        final int pending,failed,unreadCount;final long epochMillis;
        Row(String id,String title,String preview,Status status,Role role,boolean canSend,boolean hasUnread,boolean unreadUncertain,int pending,int failed,int unreadCount,long epochMillis){
            this.id=id;this.title=title;this.preview=preview;this.status=status;this.role=role;this.canSend=canSend;this.hasUnread=hasUnread;this.unreadUncertain=unreadUncertain;this.pending=pending;this.failed=failed;this.unreadCount=unreadCount;this.epochMillis=epochMillis;
        }
    }
    final class Message {
        final String id,text,sender;final long sequence,epochMillis;final boolean outgoing,unsupported;final Delivery delivery;
        Message(String id,String text,String sender,long sequence,long epochMillis,boolean outgoing,boolean unsupported,Delivery delivery){
            this.id=id;this.text=text;this.sender=sender;this.sequence=sequence;this.epochMillis=epochMillis;this.outgoing=outgoing;this.unsupported=unsupported;this.delivery=delivery;
        }
    }
    final class Device {
        final String token,address,displayName,identityFingerprint,deviceFingerprint;final boolean alreadyConfirmed;
        Device(String token,String address,String displayName,String identityFingerprint,String deviceFingerprint,boolean alreadyConfirmed){
            this.token=token;this.address=address;this.displayName=displayName;this.identityFingerprint=identityFingerprint;this.deviceFingerprint=deviceFingerprint;this.alreadyConfirmed=alreadyConfirmed;
        }
    }
    final class Result {
        final Action action;final Status status;final String group,operation,deviceToken;
        Result(Action action,Status status,String group,String operation,String deviceToken){this.action=action;this.status=status;this.group=group;this.operation=operation;this.deviceToken=deviceToken;}
    }
    interface Port {
        void catalogue(List<Row> rows,Status status);
        void conversation(String group,List<Message> messages,boolean canSend,Status status);
        void deviceChoices(String address,List<Device> choices,Status status);
        void action(Result result);
        void clearGroupState();
    }
    static LoomGroupFacade openIfPackaged(Activity activity,DiscoveryVerifier.Verified node,String pin,AccountEnrollment enrollment,Port port){
        try {
            Class<?> type=Class.forName("org.telegram.loom.LoomGroupBackend",false,LoomGroupFacade.class.getClassLoader());
            if(!LoomGroupFacade.class.isAssignableFrom(type))throw new SecurityException("Invalid local group backend");
            return (LoomGroupFacade)type.getDeclaredConstructor(Activity.class,DiscoveryVerifier.Verified.class,String.class,AccountEnrollment.class,Port.class).newInstance(activity,node,pin,enrollment,port);
        }catch(ClassNotFoundException e){return null;}
        catch(ReflectiveOperationException|LinkageError e){throw new IllegalStateException("Packaged group backend unavailable",e);}
    }
    void start();
    void pause();
    void refreshCatalogue();
    void inspectDevices(String address);
    void confirmDevice(String token);
    void create(String title,String confirmedToken);
    void open(String group);
    void refresh(String group);
    void closeConversation();
    void send(String group,String text);
    void markRead(String group);
    void retry(String group);
    @Override void close();
}
