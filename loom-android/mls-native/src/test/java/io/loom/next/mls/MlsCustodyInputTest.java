/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.mls;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

/** Host-only pure API input/immutability checks; Android disk/keys tested separately. */
public class MlsCustodyInputTest {
    private byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    @Test public void bindingScopeDistinct(){
        MlsCustody.Scope a=new MlsCustody.Scope("node:x","acc","chn:alice","dev_a");
        assertEquals(a,new MlsCustody.Scope("node:x","acc","chn:alice","dev_a"));
        assertNotEquals(a,new MlsCustody.Scope("node:y","acc","chn:alice","dev_a"));
        assertNotEquals(a,new MlsCustody.Scope("node:x","acc","chn:alice","dev_b"));
        assertNotEquals(a,new MlsCustody.Scope("node:x","acc_b","chn:alice","dev_a"));
        assertNotEquals(a,new MlsCustody.Scope("node:x","acc","chn:bob","dev_a"));
    }
    @Test(expected=IllegalArgumentException.class) public void scopeRejectsDelimiter(){new MlsCustody.Scope("node:x\nacc","acc","chn:alice","dev_a");}
    @Test public void outboxDefensiveCopies(){
        byte[] body=bytes("{\"operationId\":\"op_1\"}"),original=body.clone(),payload=bytes("hello");
        try(MlsCustody.Outbox item=new MlsCustody.Outbox("op_1","mls_group",MlsCustody.Kind.MESSAGE,body,payload)){
            body[0]=0;payload[0]=0;assertTrue(Arrays.equals(original,item.body()));assertEquals("hello",new String(item.localPayload(),StandardCharsets.UTF_8));
            item.body()[0]=99;item.localPayload()[0]=99;assertTrue(Arrays.equals(original,item.body()));assertEquals("/api/v1/groups/mls_group/messages",item.path);
        }
    }
    @Test(expected=IllegalArgumentException.class) public void pathInjectionRejected(){new MlsCustody.Outbox("op_1","../x",MlsCustody.Kind.MESSAGE,bytes("{\"operationId\":\"op_1\"}"),null);}
    @Test(expected=IllegalArgumentException.class) public void operationMismatchRejected(){new MlsCustody.Outbox("op_1","mls_group",MlsCustody.Kind.MESSAGE,bytes("{\"operationId\":\"op_2\"}"),null);}
    @Test(expected=IllegalArgumentException.class) public void oversizedRejected(){new MlsCustody.Outbox("op_1","mls_group",MlsCustody.Kind.MESSAGE,new byte[MlsCustody.MAX_RECORD+1],null);}
}
