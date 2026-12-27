package org.telegram.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import androidx.recyclerview.widget.RecyclerView;
import org.telegram.ui.ActionBar.ActionBarLayout;
import org.telegram.ui.ActionBar.Theme;
import java.util.Arrays;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.DialogCell;
import static org.junit.Assert.*;

/** Actual original presentation only; no fabricated remote message or Node success. */
@RunWith(AndroidJUnit4.class)
public final class LoomGroupConversationPresentationTest {
    private static ChatActivity.LoomMessageRow row(String id,String text,long time,String address,String name,long sequence){
        return ChatActivity.LoomMessageRow.forGroup(id,text,time,false,"",ChatActivity.LoomDeliveryState.NONE,address,name,sequence);
    }
    @Test public void actualBubblesUseVerifiedSenderAndSequenceWithoutInventedDates(){
        try(ActivityScenario<LaunchActivity> scenario=ActivityScenario.launch(LaunchActivity.class)){
            scenario.onActivity(activity->{
                long time=1735300000000L;
                ChatActivity.LoomMessageRow alice=row("a","first",time,"@alice:example.org","Alice",11);
                ChatActivity.LoomMessageRow bob=row("b","second",time+1000,"@bob:example.org","Alice",12);
                ChatActivity.LoomMessageRow aliceAgain=row("c","third",time+2000,"@alice:example.org","Alice",13);
                assertFalse(ChatActivity.loomCanGroupAdjacent(alice,bob,1,1));
                assertTrue(ChatActivity.loomCanGroupAdjacent(alice,aliceAgain,1,1));
                ChatActivity.LoomMessageRow unknown=row("u","unknown",0,null,"spoofed display",14);
                assertNull(unknown.senderDisplayName);assertNull(unknown.senderAddress);assertFalse(ChatActivity.loomCanGroupAdjacent(unknown,unknown,0,0));
                ChatActivity.LoomMessageRow unsafe=row("bad","text",0,"@alice\u202e:example.org","Alice",15);assertNull(unsafe.senderAddress);
                ChatActivity.LoomMessageRow safeName=row("safe","text",0,"@alice:example.org","Ali\u202ece",16);assertEquals("Alice",safeName.senderDisplayName);
                Theme.createChatResources(activity,false);
                ChatMessageCell cell=ChatMessageCell.forLoom(activity,null);
                cell.setLoomText(unknown.text,unknown.epochMillis,false,"");cell.setLoomGroupSender(unknown,true);
                assertTrue(cell.hasLoomSenderHeader());assertFalse(cell.hasLoomTimestamp());assertFalse(cell.getLoomSenderLabel().toString().contains("spoofed display"));
                cell.setLoomText(alice.text,alice.epochMillis,false,"");cell.setLoomGroupSender(alice,true);
                assertTrue(cell.hasLoomSenderHeader());assertTrue(cell.hasLoomTimestamp());assertTrue(cell.getContentDescription().toString().contains("@alice:example.org"));
                int width=600;
                // Actual original MessageDrawable/StaticLayout draw, not a test fake. Use a viewport width in px.
                cell.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                cell.layout(0,0,width,cell.getMeasuredHeight());Bitmap frame=Bitmap.createBitmap(width,Math.max(1,cell.getMeasuredHeight()),Bitmap.Config.ARGB_8888);cell.draw(new Canvas(frame));frame.recycle();
                cell.setLoomText("direct recycled",0,false,"");assertFalse(cell.hasLoomSenderHeader());assertEquals("",cell.getLoomSenderLabel().toString());assertFalse(cell.getContentDescription().toString().contains("@alice"));
                // Actual original ChatActivityAdapter must retain the backend sequence order, not sort by date.
                ChatActivity groupScreen=ChatActivity.forLoom("mls:g","Verified group",new ChatActivity.LoomChatSource(){
                    public void refresh(ChatActivity screen,String id){}
                    public void sendText(ChatActivity screen,String id,String text){fail("No send requested by presentation test");}
                    public void closed(ChatActivity screen,String id){}
                });
                assertTrue(groupScreen.onFragmentCreate());
                ActionBarLayout local=new ActionBarLayout(activity,false);groupScreen.setParentLayout(local);groupScreen.createView(activity);
                ChatActivity.LoomMessageRow firstUnknown=row("seq101","sequence first",0,"@alice:example.org",null,101);
                ChatActivity.LoomMessageRow secondUnknown=row("seq102","sequence second",0,"@bob:example.org",null,102);
                groupScreen.showLoomMessages("mls:g","Verified group",Arrays.asList(firstUnknown,secondUnknown),"",false);
                RecyclerView list=groupScreen.getLoomMessageList();RecyclerView.Adapter adapter=list.getAdapter();assertEquals(2,adapter.getItemCount());
                RecyclerView.ViewHolder holder=adapter.onCreateViewHolder(list,adapter.getItemViewType(0));adapter.onBindViewHolder(holder,0);
                assertTrue(holder.itemView.getContentDescription().toString().contains("sequence first"));assertTrue(holder.itemView instanceof ChatMessageCell);
                adapter.onBindViewHolder(holder,1);assertTrue(holder.itemView.getContentDescription().toString().contains("sequence second"));assertTrue(holder.itemView.getContentDescription().toString().contains("@bob:example.org"));
                assertFalse(((ChatMessageCell)holder.itemView).hasLoomTimestamp());groupScreen.onFragmentDestroy();
                DialogsActivity.LoomDialogRow group=DialogsActivity.LoomDialogRow.forGroup("mls:g",123,"Verified group","last message",0,0,DialogCell.SENT_STATE_NOTHING,"Waiting for welcome");
                assertEquals("Verified group",group.title);assertEquals(0,group.date);assertEquals("Waiting for welcome · last message",group.renderedPreview());
            });
        }
    }
}
