/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.security.KeyStore;
import java.util.UUID;
import static org.junit.Assert.*;
import static io.loom.next.session.ConversationOrganization.*;

@RunWith(AndroidJUnit4.class)
public class ConversationOrganizationKeystoreTest {
    @Test public void actualKeystoreExclusiveScopeRestartAndTamper()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConversationOrganizationStore.Scope scope=new ConversationOrganizationStore.Scope("node:test-org","acct_test","id:"+UUID.randomUUID());
        File f=new File(context.getNoBackupFilesDir(),"loom-"+scope.namespace+"-v1.enc");
        String alias="loom.next."+scope.namespace+".vault.v1";
        Conversation c=new Conversation(new Key(Kind.DIRECT,"conv_test"),0,false,false,0,0);
        try{
            try(ConversationOrganizationStore store=ConversationOrganizationStore.open(context,scope,1,(s,g)->true)){
                assertThrows(IOException.class,()->ConversationOrganizationStore.open(context,scope,1,(s,g)->true));
                store.createCustom(store.snapshot(),"actual private folder",new Rules(0,true,false,false));
                store.setPreference(store.snapshot(),c,Preference.DEFAULT.pin(Pin.ON).markedUnread(true));
                byte[] encrypted=new byte[(int)f.length()];try(RandomAccessFile r=new RandomAccessFile(f,"r")){r.readFully(encrypted);}
                assertFalse(new String(encrypted,java.nio.charset.StandardCharsets.ISO_8859_1).contains("actual private folder"));
            }
            try(ConversationOrganizationStore store=ConversationOrganizationStore.open(context,scope,2,(s,g)->true)){
                assertEquals(2,store.snapshot().revision);assertTrue(store.snapshot().preference(c.key).markedUnread);
                assertEquals("actual private folder",store.snapshot().folders.get(1).name);
            }
            try(RandomAccessFile r=new RandomAccessFile(f,"rw")){long pos=r.length()-1;r.seek(pos);int b=r.read();r.seek(pos);r.write(b^1);}
            assertThrows(Exception.class,()->ConversationOrganizationStore.open(context,scope,3,(s,g)->true));
        }finally{
            new File(f.getPath()+".new").delete();new File(f.getPath()+".bak").delete();new File(f.getPath()+".enrollment.lock").delete();f.delete();
            KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry(alias);
        }
    }
}
