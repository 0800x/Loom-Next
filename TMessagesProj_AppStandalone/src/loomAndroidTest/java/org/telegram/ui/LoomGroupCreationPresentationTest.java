package org.telegram.ui;

import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBarLayout;
import org.telegram.ui.Cells.GroupCreateUserCell;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Presentation-only test with recording source, never evidence of server acceptance. */
@RunWith(AndroidJUnit4.class)
public final class LoomGroupCreationPresentationTest {
    @Test public void actualUpstreamGroupSelectionAndFinalSoloRequireExplicitActions() {
        try (ActivityScenario<LaunchActivity> scenario=ActivityScenario.launch(LaunchActivity.class)) {
            scenario.onActivity(activity->{
                AtomicReference<GroupCreateActivity.Selection> selection=new AtomicReference<>();
                AtomicInteger inspections=new AtomicInteger(),confirmations=new AtomicInteger(),closed=new AtomicInteger();
                GroupCreateActivity selector=GroupCreateActivity.forLoom(new GroupCreateActivity.LoomGroupSource(){
                    public void refreshContacts(GroupCreateActivity s){s.showLoomContacts(Collections.singletonList(new GroupCreateActivity.Contact("@alice:example.org","Alice")),"");}
                    public void inspectDevices(GroupCreateActivity s,String address){inspections.incrementAndGet();}
                    public void confirmDevice(GroupCreateActivity s,String token){confirmations.incrementAndGet();}
                    public void openFinal(GroupCreateActivity s,GroupCreateActivity.Selection value){selection.set(value);}
                    public void closed(GroupCreateActivity s){closed.incrementAndGet();}
                });
                ActionBarLayout local=new ActionBarLayout(activity,false);
                assertTrue(selector.onFragmentCreate());selector.setParentLayout(local);
                View screen=selector.createView(activity);assertSame(GroupCreateActivity.class,selector.getClass());
                assertEquals(1,selector.getLoomMemberList().getAdapter().getItemCount());
                GroupCreateUserCell cell=GroupCreateUserCell.forLoom(activity,null);
                cell.setLoomMember("@alice:example.org","Alice","Device fingerprint",true,false);assertTrue(cell.isChecked());
                cell.setLoomMember("@bob:example.org","Bob","Other device",false,false);assertFalse(cell.isChecked());assertTrue(cell.getContentDescription().toString().contains("Bob"));
                Button next=button(screen,activity.getString(R.string.LoomGroupContinue));assertFalse(next.isEnabled());
                selector.finishLoomDeviceConfirmation("unrelated",true,"");assertNull(selector.getLoomSelection());
                button(screen,activity.getString(R.string.LoomGroupSolo)).performClick();assertTrue(next.isEnabled());assertNull(selection.get());
                next.performClick();assertNotNull(selection.get());assertTrue(selection.get().solo());assertEquals(0,inspections.get());assertEquals(0,confirmations.get());
                AtomicInteger creates=new AtomicInteger();AtomicReference<String> title=new AtomicReference<>();
                GroupCreateFinalActivity finalScreen=GroupCreateFinalActivity.forLoom(selection.get(),new GroupCreateFinalActivity.LoomGroupFinalSource(){
                    public void create(GroupCreateFinalActivity s,String name,String token){assertNull(token);title.set(name);creates.incrementAndGet();}
                    public void closed(GroupCreateFinalActivity s){closed.incrementAndGet();}
                });
                assertTrue(finalScreen.onFragmentCreate());finalScreen.setParentLayout(local);View finalView=finalScreen.createView(activity);assertSame(GroupCreateFinalActivity.class,finalScreen.getClass());
                Button create=button(finalView,activity.getString(R.string.LoomGroupCreate));assertFalse(create.isEnabled());
                finalScreen.getLoomTitleField().setText("گروه آزمایشی");assertTrue(create.isEnabled());create.performClick();assertEquals(1,creates.get());assertEquals("گروه آزمایشی",title.get());assertTrue(finalScreen.isLoomCreatePending());assertFalse(create.isEnabled());
                finalScreen.finishLoomCreation(false,true,"");assertTrue(finalScreen.isLoomCreatePending());assertFalse(create.isEnabled());create.performClick();assertEquals(1,creates.get());
                finalScreen.onFragmentDestroy();selector.onFragmentDestroy();assertEquals(2,closed.get());
            });
        }
    }
    private static Button button(View root,String text){
        Button result=find(root,text);assertNotNull("Button not found: "+text,result);return result;
    }
    private static Button find(View root,String text){
        if(root instanceof Button&&text.contentEquals(((Button)root).getText()))return (Button)root;
        if(root instanceof ViewGroup){ViewGroup group=(ViewGroup)root;for(int i=0;i<group.getChildCount();i++){Button child=find(group.getChildAt(i),text);if(child!=null)return child;}}
        return null;
    }
}
