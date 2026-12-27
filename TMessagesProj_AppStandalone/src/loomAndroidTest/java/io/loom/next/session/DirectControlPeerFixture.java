package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.DirectControl;
import io.loom.next.identity.DiscoveryVerifier;
import java.util.*;
import org.json.JSONObject;
import static org.junit.Assert.*;

/** Actual second participant for independent direct control UI. The fold consumes
 * only the real verified Node event and authenticated decrypted documents. */
public final class DirectControlPeerFixture implements AutoCloseable {
    private final byte[] entropy=DeviceBundle.generateSecret(),sign=DeviceBundle.generateSecret(),agree=DeviceBundle.generateSecret();
    private final AccountIdentity root=AccountIdentity.fromEntropy(entropy);
    public final String address,identityFingerprint;
    private final AccountApi.Session session;
    private final ChatApi api;
    private ChatApi.Peer own,nativePeer;
    private NativePublicEnrollmentFixture known;
    private String conversation;
    private long lastOrder;
    private final List<JSONObject> verifiedRows=new ArrayList<>();
    private final Set<String> seen=new HashSet<>();
    public DirectControlPeerFixture(DiscoveryVerifier.Verified n,String username,String label)throws Exception{
        if(!"https://127.0.0.1:17483".equals(n.endpoint))throw new SecurityException("Disposable control fixture only");
        AccountApi account=new AccountApi(n,n.nodeId);
        AccountApi.Session initial=account.register(username,label,"disposable-controls-ci-password-42","CI controls peer",root).session;
        AccountApi.PublishedDevice publication=account.publishInitialBundle(initial,DeviceBundle.create(entropy,sign,agree,initial.deviceId,"CI controls peer",System.currentTimeMillis()),sign);
        session=account.refresh(initial,publication,sign);address=session.address;identityFingerprint=root.fingerprint;api=new ChatApi(n,n.nodeId,session,sign);
    }
    public void verifyNative(NativePublicEnrollmentFixture actual)throws Exception{
        known=actual;own=api.resolvePeer(address);own.requirePin(root.identityId,root.publicKey);
        nativePeer=api.resolvePeer(actual.address);nativePeer.requirePin(actual.identityId,actual.rootPublicKey);
        assertEquals(actual.deviceFingerprint,nativePeer.requireDevice(actual.deviceId).fingerprint);
    }
    private ChatApi.Event await(String sender,String type,String client,long after)throws Exception{
        long deadline=System.currentTimeMillis()+90000;
        do{
            for(ChatApi.Event e:api.sync(null,200).events)
                if("message.created".equals(e.kind)&&sender.equals(e.payload.optString("senderAddress"))&&type.equals(e.payload.optString("type"))
                        &&e.payload.optLong("serverOrder")>after&&(client==null||client.equals(e.payload.optString("clientId"))))return e;
            Thread.sleep(400);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Expected actual authenticated Node "+type+" event missing");
    }
    private String append(ChatApi.Event e,boolean system)throws Exception{
        assertEquals(system?"SYSTEM":"TEXT",e.payload.getString("type"));
        String c=e.payload.getString("conversationId"),client=e.payload.getString("clientId"),sender=e.payload.getString("senderAddress");
        if(conversation==null)conversation=c;assertEquals(conversation,c);
        String identity=known.address.equals(sender)?known.identityId:address.equals(sender)?root.identityId:null;assertNotNull(identity);
        assertTrue(seen.add(client));long order=e.payload.getLong("serverOrder");assertTrue(order>lastOrder);lastOrder=order;
        String clear=system?api.decryptControl(e,own,nativePeer,agree):api.decryptText(e,own,nativePeer,agree);
        if(system){assertThrows(SecurityException.class,()->api.decryptText(e,own,nativePeer,agree));assertTrue(e.payload.isNull("replyToMessageId"));}
        verifiedRows.add(new JSONObject().put("id",identity+"|"+client).put("clientId",client).put("senderIdentity",identity)
                .put("conversation",c).put("order",order).put("type",system?"SYSTEM":"TEXT").put("text",clear));
        return clear;
    }
    public String awaitNativeText(String expected)throws Exception{
        ChatApi.Event e=await(known.address,"TEXT",null,lastOrder);assertEquals(expected,append(e,false));return e.payload.getString("clientId");
    }
    public void remoteReaction(String target,String emoji)throws Exception{
        String id=UUID.randomUUID().toString();
        DirectControl expected=DirectControl.react(target,emoji);
        ChatApi.SendReceipt receipt=api.send(api.prepareControl(conversation,own,nativePeer,expected,id));
        assertNotNull(receipt);
        DirectControl actual=DirectControl.parse(append(await(address,"SYSTEM",id,lastOrder),true));
        assertEquals(DirectControl.Op.REACT,actual.op);assertEquals(target,actual.target);assertEquals(emoji,actual.value);
    }
    public void remoteUnauthorizedEdit(String target)throws Exception{
        String id=UUID.randomUUID().toString(),text="CI non-author edit must not change target";
        api.send(api.prepareControl(conversation,own,nativePeer,DirectControl.edit(target,text),id));
        DirectControl verified=DirectControl.parse(append(await(address,"SYSTEM",id,lastOrder),true));
        assertEquals(DirectControl.Op.EDIT,verified.op);assertEquals(target,verified.target);assertEquals(text,verified.value);
        long deadline=System.currentTimeMillis()+90000;
        do{
            for(ChatApi.Event e:api.sync(null,200).events)
                if("message.delivered".equals(e.kind)&&id.equals(e.payload.optString("clientId"))
                        &&"recipient-device".equals(e.payload.optString("deliveryEvidence")))return;
            Thread.sleep(500);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Native device did not acknowledge the actual non-author encrypted event");
    }
    public void awaitNativeControl(DirectControl.Op op,String target,String value)throws Exception{
        ChatApi.Event e=await(known.address,"SYSTEM",null,lastOrder);
        if(op==DirectControl.Op.EDIT)assertFalse(e.payload.toString().contains(value));
        DirectControl actual=DirectControl.parse(append(e,true));assertEquals(op,actual.op);assertEquals(target,actual.target);assertEquals(value,actual.value);
    }
    public void assertNoNativeControl()throws Exception{
        long end=System.currentTimeMillis()+4000;
        do{for(ChatApi.Event e:api.sync(null,200).events)assertFalse("SYSTEM event before explicit user confirmation",
                "message.created".equals(e.kind)&&known.address.equals(e.payload.optString("senderAddress"))&&"SYSTEM".equals(e.payload.optString("type"))&&e.payload.optLong("serverOrder")>lastOrder);
            Thread.sleep(500);
        }while(System.currentTimeMillis()<end);
    }
    public void assertFold(String target,String edited,boolean deleted,String nativeReaction,String remoteReaction)throws Exception{
        DirectControlFold.State state=DirectControlFold.fold(verifiedRows,conversation,root.identityId,known.identityId).get(known.identityId+"|"+target);
        assertNotNull(state);assertEquals(deleted,state.deleted);assertEquals(edited!=null,state.edited);assertEquals(edited,state.editedText);
        assertEquals(nativeReaction,state.reactionOf(known.identityId));assertEquals(remoteReaction,state.reactionOf(root.identityId));
        assertEquals((nativeReaction==null?0:1)+(remoteReaction==null?0:1),state.reactions().size());
    }
    @Override public void close(){api.close();Arrays.fill(entropy,(byte)0);Arrays.fill(sign,(byte)0);Arrays.fill(agree,(byte)0);}
}
