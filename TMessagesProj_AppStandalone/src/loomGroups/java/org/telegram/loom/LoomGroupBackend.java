/* SPDX-License-Identifier: GPL-3.0-only */
package org.telegram.loom;

import android.app.Activity;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountEnrollment;
import io.loom.next.session.LoomGroupCoordinator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Links the real OpenMLS coordinator only in the explicitly gated group
 * candidate. Route map contains only GroupRefs minted by the coordinator. */
final class LoomGroupBackend implements LoomGroupFacade {
    private final LoomGroupCoordinator groups;
    private final HashMap<String,LoomGroupCoordinator.GroupRef> refs=new HashMap<>();
    private boolean prepared,closed;
    LoomGroupBackend(Activity activity,DiscoveryVerifier.Verified node,String confirmedPin,AccountEnrollment enrollment,Port port){
        groups=new LoomGroupCoordinator(activity.getApplicationContext(),node,confirmedPin,enrollment,activity::runOnUiThread,new LoomGroupCoordinator.Port(){
            @Override public void catalogue(List<LoomGroupCoordinator.GroupRow> rows,LoomGroupCoordinator.Status status){
                if(closed)return;ArrayList<Row> result=new ArrayList<>();for(LoomGroupCoordinator.GroupRow row:rows){String key=row.group.key();refs.put(key,row.group);
                    result.add(new Row(key,row.title,row.preview,Status.valueOf(row.status.name()),Role.valueOf(row.role.name()),row.canSend,row.hasUnread,row.unreadUncertain,row.pendingCount,row.failedCount,row.unreadIncomingCount,row.lastServerCreatedAtMillis));}
                port.catalogue(result,Status.valueOf(status.name()));
            }
            @Override public void conversation(LoomGroupCoordinator.GroupRef group,List<LoomGroupCoordinator.MessageRow> messages,boolean canSend,LoomGroupCoordinator.Status status){
                if(closed)return;ArrayList<Message> result=new ArrayList<>();for(LoomGroupCoordinator.MessageRow row:messages)
                    result.add(new Message(row.id,row.text,row.senderAddress,row.sequence,row.serverCreatedAtMillis,row.outgoing,row.unsupported,Delivery.valueOf(row.delivery.name())));
                port.conversation(group.key(),result,canSend,Status.valueOf(status.name()));
            }
            @Override public void deviceChoices(String address,List<LoomGroupCoordinator.DeviceChoice> choices,LoomGroupCoordinator.Status status){
                if(closed)return;ArrayList<Device> result=new ArrayList<>();for(LoomGroupCoordinator.DeviceChoice c:choices)
                    result.add(new Device(c.token,c.address,c.displayName,c.identityFingerprint,c.deviceFingerprint,c.alreadyConfirmed));
                port.deviceChoices(address,result,Status.valueOf(status.name()));
            }
            @Override public void roster(LoomGroupCoordinator.Roster roster){
                if(closed)return;String key=roster.group.key();refs.put(key,roster.group);ArrayList<Member> members=new ArrayList<>();for(LoomGroupCoordinator.Member m:roster.members)members.add(member(m));
                LoomGroupCoordinator.PendingMembership p=roster.pending;PendingMembership pending=p==null?null:new PendingMembership(MembershipAction.valueOf(p.action.name()),PendingStage.valueOf(p.stage.name()),p.operation,p.address,p.deviceFingerprint,p.mlsFingerprint);
                port.roster(new Roster(key,roster.title,roster.epoch,roster.revision,Role.valueOf(roster.selfRole.name()),roster.active,roster.canAdd,Status.valueOf(roster.status.name()),members,pending));
            }
            @Override public void removalConfirmation(LoomGroupCoordinator.RemovalConfirmation confirmation){if(closed)return;String key=confirmation.group.key();refs.put(key,confirmation.group);port.removalConfirmation(new RemovalConfirmation(key,confirmation.token,member(confirmation.member),confirmation.epoch,confirmation.revision));}
            @Override public void action(LoomGroupCoordinator.ActionResult result){
                if(closed)return;String key=result.group==null?null:result.group.key();if(key!=null)refs.put(key,result.group);
                if(result.action==LoomGroupCoordinator.Action.PREPARE)prepared=result.status==LoomGroupCoordinator.Status.READY;
                port.action(new Result(Action.valueOf(result.action.name()),Status.valueOf(result.status.name()),key,result.operationId,result.deviceToken));
            }
            @Override public void clearSensitiveState(){refs.clear();if(!closed)port.clearGroupState();}
        });
    }
    private static Member member(LoomGroupCoordinator.Member m){return new Member(m.id,m.token,m.address,m.identityFingerprint,m.deviceFingerprint,m.mlsFingerprint,Role.valueOf(m.role.name()),m.currentDevice,m.identityKnown,m.canRemove);}
    private LoomGroupCoordinator.GroupRef known(String key){LoomGroupCoordinator.GroupRef ref=refs.get(key);if(ref==null)throw new SecurityException("Unknown verified group");return ref;}
    @Override public void start(){groups.start();if(!prepared)groups.prepareDevice();}
    @Override public void pause(){groups.pause();}
    @Override public void refreshCatalogue(){groups.refreshCatalogue();}
    @Override public void inspectDevices(String address){groups.inspectContactDevices(address);}
    @Override public void confirmDevice(String token){groups.confirmDevice(token);}
    @Override public void create(String title,String confirmedToken){groups.create(title,confirmedToken);}
    @Override public void open(String group){groups.open(known(group));}
    @Override public void refresh(String group){groups.refreshConversation(known(group));}
    @Override public void closeConversation(){groups.closeConversation();}
    @Override public void openRoster(String group){groups.openRoster(known(group));}
    @Override public void refreshRoster(String group){groups.refreshRoster(known(group));}
    @Override public void closeRoster(){groups.closeRoster();}
    @Override public void addMember(String group,String confirmedDeviceToken){groups.addMember(known(group),confirmedDeviceToken);}
    @Override public void prepareRemoval(String group,String memberToken){groups.prepareRemoval(known(group),memberToken);}
    @Override public void confirmRemoval(String group,String confirmationToken){groups.confirmRemoval(known(group),confirmationToken);}
    @Override public void send(String group,String text){groups.send(known(group),text);}
    @Override public void markRead(String group){groups.markRead(known(group));}
    @Override public void retry(String group){groups.retryPending(group==null?null:known(group));}
    @Override public void close(){closed=true;groups.close();refs.clear();}
}
