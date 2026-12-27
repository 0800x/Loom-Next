package io.loom.next.session;

import android.app.Activity;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.ui.LoomMessengerView;
import java.util.ArrayList;
import java.util.List;

/** Compatibility adapter for the historical independent Preview only. The shared
 * coordinator is the sole transport/custody implementation, also consumed by
 * the actual upstream Telegram-derived application. */
public final class MessengerController implements LoomMessengerView.Delegate,AutoCloseable {
    private final LoomMessengerView view;
    private final LoomMessengerCoordinator coordinator;
    public MessengerController(Activity activity,DiscoveryVerifier.Verified node,String pin,AccountEnrollment enrollment,Runnable signedOut){
        view=new LoomMessengerView(activity,this);
        coordinator=new LoomMessengerCoordinator(activity,node,pin,enrollment,signedOut,new LoomMessengerCoordinator.Port(){
            public void showChats(List<LoomMessengerCoordinator.ChatRow> rows,boolean loading,CharSequence error){
                List<LoomMessengerView.Chat> chats=null;
                if(rows!=null){chats=new ArrayList<>();for(LoomMessengerCoordinator.ChatRow c:rows)chats.add(new LoomMessengerView.Chat(c.id,c.title,c.preview,c.epochMillis,c.unreadCount));}
                view.showChats(chats,loading,error);
            }
            public void showConversation(String id,CharSequence title,List<LoomMessengerCoordinator.MessageRow> rows,boolean loading,CharSequence error,boolean canSend){
                List<LoomMessengerView.Message> messages=null;
                if(rows!=null){messages=new ArrayList<>();for(LoomMessengerCoordinator.MessageRow m:rows)messages.add(new LoomMessengerView.Message(m.id,m.text,m.epochMillis,m.outgoing,LoomMessengerView.Status.valueOf(m.status.name())));}
                view.showConversation(id,title,messages,loading,error,canSend);
            }
            public void navigateToConversation(String id,CharSequence title){view.navigateToConversation(id,title);}
            public void sendFinished(String id,boolean ok,CharSequence error){view.sendFinished(id,ok,error);}
            public void clearSensitiveState(){view.clearSensitiveState();}
        });
    }
    public LoomMessengerView view(){return view;}
    public void start(){coordinator.start();}
    public void pause(){coordinator.pause();}
    public void refreshChats(){coordinator.refreshChats();}
    public void openChat(String id){coordinator.openChat(id);}
    public void sendText(String id,String text){coordinator.sendText(id,text);}
    public void refreshMessages(String id){coordinator.refreshMessages(id);}
    public void openSearch(String query){coordinator.openSearch(query);}
    public void showOwnIdentity(){coordinator.showOwnIdentity();}
    public void recoverSession(){coordinator.recoverSession();}
    public void signOut(){coordinator.signOut();}
    @Override public void close(){coordinator.close();}
}
