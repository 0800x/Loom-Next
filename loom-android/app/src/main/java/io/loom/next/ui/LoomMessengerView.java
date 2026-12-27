package io.loom.next.ui;

import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import android.app.AlertDialog;

import io.loom.next.bootstrap.R;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Loom-native chat screens. Layout and loading indicator use the repository's GPL-2.0-or-later
 * adaptations of Telegram Android LayoutHelper and RadialProgressView (Nikolai Kudashov).
 * UI has no Telegram RPC, controllers, stores or account identity.
 * Controller owns all network, persistence, cryptography and delivery truth.
 * All public render calls are main-thread only; controller must discard stale account callbacks.
 */
public final class LoomMessengerView extends LinearLayout {
    public interface Delegate {
        void refreshChats();
        void openChat(String conversationId);
        void sendText(String conversationId, String text);
        void refreshMessages(String conversationId);
        void openSearch(String query);
        void signOut();
        void showOwnIdentity();
        void recoverSession();
    }

    public enum Status { QUEUED, SENDING, SENT, DELIVERED, READ, FAILED, RECEIVED }

    public static final class Chat {
        public final String id, title, preview;
        public final long epochMillis;
        public final int unreadCount;
        public Chat(String id,String title,String preview,long epochMillis,int unreadCount){
            this.id=Objects.requireNonNull(id); this.title=Objects.requireNonNull(title);
            this.preview=preview==null?"":preview; this.epochMillis=epochMillis;
            this.unreadCount=Math.max(0,unreadCount);
        }
    }

    public static final class Message {
        public final String id,text;
        public final long epochMillis;
        public final boolean outgoing;
        public final Status status;
        public Message(String id,String text,long epochMillis,boolean outgoing,Status status){
            this.id=Objects.requireNonNull(id); this.text=Objects.requireNonNull(text);
            this.epochMillis=epochMillis; this.outgoing=outgoing;
            this.status=Objects.requireNonNull(status);
        }
    }

    private final Delegate delegate;
    private final int background,surface,text,secondary,accent,divider,wallpaper,incoming,outgoing,onAccent;
    private final LinearLayout toolbar,body,composer,noticeBar;
    private final TextView title,subtitle,notice,empty;
    private final IconButton navigation,action,menu,send;
    private final EditText search,draft;
    private final ListView list;
    private final RadialProgressView spinner;
    private final ChatAdapter chatAdapter=new ChatAdapter();
    private final MessageAdapter messageAdapter=new MessageAdapter();
    private final Map<String,String> drafts=new HashMap<>();
    private final Map<String,String> pending=new HashMap<>();
    private List<Chat> allChats=Collections.emptyList();
    private List<Message> messages=Collections.emptyList();
    private String currentId, currentTitle;
    private boolean chatLoading,messageLoading,sendAllowed,searching;
    private CharSequence chatError,messageError;

    public LoomMessengerView(Context context,Delegate delegate){
        super(context);
        this.delegate=Objects.requireNonNull(delegate);
        boolean dark=(getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        background=dark?0xff17212b:0xffffffff;
        surface=dark?0xff232f3b:0xfff0f3f5;
        text=dark?0xffedf4f8:0xff20252a;
        secondary=dark?0xffaebac4:0xff68737b;
        accent=dark?0xff66dbb2:0xff087a56;
        divider=dark?0xff283642:0xffedf0f2;
        wallpaper=dark?0xff0f1922:0xffe6efeb;
        incoming=dark?0xff283744:0xffffffff;
        outgoing=dark?0xff245344:0xffdcf6e8;
        onAccent=dark?0xff102b22:0xffffffff;
        setOrientation(VERTICAL);
        setBackgroundColor(background);

        toolbar=new LinearLayout(context);
        toolbar.setGravity(Gravity.CENTER_VERTICAL); toolbar.setBackgroundColor(background);
        toolbar.setPaddingRelative(dp(4),0,dp(4),0);
        addView(toolbar,new LayoutParams(-1,dp(56)));
        navigation=icon(Icon.MENU,R.string.loom_msg_menu,text);
        toolbar.addView(navigation,new LayoutParams(dp(48),-1));
        LinearLayout headings=new LinearLayout(context);
        headings.setOrientation(VERTICAL); headings.setGravity(Gravity.CENTER_VERTICAL);
        title=label(20,text); title.setTypeface(Typeface.DEFAULT,Typeface.BOLD); title.setSingleLine(true); title.setEllipsize(TextUtils.TruncateAt.END);
        subtitle=label(12,secondary); subtitle.setSingleLine(true); subtitle.setEllipsize(TextUtils.TruncateAt.END);
        headings.addView(title,new LayoutParams(-1,-2)); headings.addView(subtitle,new LayoutParams(-1,-2));
        toolbar.addView(headings,new LayoutParams(0,-1,1));
        search=new EditText(context); search.setSingleLine(); search.setTextColor(text); search.setHintTextColor(secondary);
        search.setTextSize(17); search.setHint(R.string.loom_msg_search); search.setBackgroundColor(0x00000000);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setSaveEnabled(false);
        toolbar.addView(search,new LayoutParams(0,-1,1)); search.setVisibility(GONE);
        action=icon(Icon.SEARCH,R.string.loom_msg_search,text); toolbar.addView(action,new LayoutParams(dp(48),-1));
        menu=icon(Icon.MORE,R.string.loom_msg_more,text); toolbar.addView(menu,new LayoutParams(dp(48),-1));
        addView(rule(),new LayoutParams(-1,dp(1)));

        noticeBar=new LinearLayout(context); noticeBar.setGravity(Gravity.CENTER_VERTICAL);
        noticeBar.setPaddingRelative(dp(16),dp(6),dp(8),dp(6)); noticeBar.setBackgroundColor(surface);
        notice=label(13,secondary); notice.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        noticeBar.addView(notice,new LayoutParams(0,-2,1));
        TextView retry=label(14,accent); retry.setGravity(Gravity.CENTER); retry.setText(R.string.loom_msg_refresh);
        retry.setMinHeight(dp(44)); retry.setPaddingRelative(dp(10),0,dp(10),0); retry.setBackground(ripple(surface));
        retry.setFocusable(true); retry.setOnClickListener(v->refresh()); noticeBar.addView(retry,new LayoutParams(-2,-2));
        addView(noticeBar,new LayoutParams(-1,-2)); noticeBar.setVisibility(GONE);

        body=new LinearLayout(context); body.setOrientation(VERTICAL);
        addView(body,new LayoutParams(-1,0,1));
        FrameLayout panel=new FrameLayout(context);
        body.addView(panel,new LayoutParams(-1,0,1));
        list=new ListView(context);
        list.setDivider(null); list.setCacheColorHint(0x00000000);
        list.setClipToPadding(false); list.setItemsCanFocus(false);
        panel.addView(list,new FrameLayout.LayoutParams(-1,-1));
        empty=label(16,secondary); empty.setGravity(Gravity.CENTER);
        empty.setPaddingRelative(dp(32),dp(16),dp(32),dp(16));
        empty.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        panel.addView(empty,LayoutHelper.createFrame(context,-1,-2,Gravity.CENTER));
        spinner=new RadialProgressView(context); spinner.setSize(dp(32)); spinner.setProgressColor(accent);
        spinner.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        panel.addView(spinner,LayoutHelper.createFrame(context,56,56,Gravity.CENTER));

        composer=new LinearLayout(context);
        composer.setGravity(Gravity.BOTTOM); composer.setPaddingRelative(dp(8),dp(5),dp(8),dp(5)); composer.setBackgroundColor(background);
        draft=new EditText(context); draft.setTextColor(text); draft.setHintTextColor(secondary); draft.setTextSize(16);
        draft.setHint(R.string.loom_msg_hint); draft.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        draft.setMaxLines(5); draft.setMinHeight(dp(48));
        draft.setPaddingRelative(dp(14),dp(10),dp(14),dp(10)); draft.setBackground(shape(surface,24));
        draft.setSaveEnabled(false);
        composer.addView(draft,new LayoutParams(0,-2,1));
        send=icon(Icon.SEND,R.string.loom_msg_send,onAccent); send.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33888888),shape(accent,24),null));
        LayoutParams sendParams=new LayoutParams(dp(48),dp(48)); sendParams.setMarginStart(dp(6));
        composer.addView(send,sendParams);
        addView(composer,new LayoutParams(-1,-2));
        draft.addTextChangedListener(watch(this::syncSendButton));
        send.setOnClickListener(v->submit());
        navigation.setOnClickListener(v->{if(currentId!=null)backToChats();else if(searching)endSearch();else showMenu(v);});
        action.setOnClickListener(v->{if(currentId!=null) refresh(); else if(searching) submitSearch(); else startSearch();});
        menu.setOnClickListener(this::showMenu);
        search.addTextChangedListener(watch(()->{if(currentId==null && searching)applyChats();}));
        search.setOnEditorActionListener((v,a,event)->{if(a==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){submitSearch();return true;}return false;});
        list.setOnItemClickListener((parent,v,position,id)->{
            if(currentId==null && position>=0 && position<chatAdapter.rows.size()){
                Chat chat=chatAdapter.rows.get(position);
                open(chat);
            }
        });
        drawChats();
    }

    private TextWatcher watch(Runnable r){
        return new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){} public void onTextChanged(CharSequence s,int start,int before,int count){r.run();} public void afterTextChanged(Editable e){}};
    }
    private void refresh(){
        if(currentId==null) delegate.refreshChats(); else delegate.refreshMessages(currentId);
    }
    private void open(Chat chat){
        endSearch();
        currentId=chat.id;currentTitle=chat.title;messages=Collections.emptyList();messageLoading=true;messageError=null;sendAllowed=false;
        String savedDraft=drafts.get(chat.id);draft.setText(savedDraft==null?"":savedDraft);
        drawConversation(true);
        delegate.openChat(chat.id);
    }
    private void showMenu(View anchor){
        PopupMenu popup=new PopupMenu(getContext(),anchor);
        popup.getMenu().add(0,1,0,R.string.loom_msg_refresh);
        if(currentId==null){
            popup.getMenu().add(0,2,1,R.string.loom_msg_find_user);
            popup.getMenu().add(0,4,2,R.string.loom_chat_own_identity);
            popup.getMenu().add(0,5,3,R.string.loom_chat_recover_session);
            popup.getMenu().add(0,3,4,R.string.loom_msg_sign_out);
        }
        popup.setOnMenuItemClickListener(item->{
            if(item.getItemId()==1)refresh();
            else if(item.getItemId()==2)startSearch();
            else if(item.getItemId()==3)delegate.signOut();
            else if(item.getItemId()==4)delegate.showOwnIdentity();
            else if(item.getItemId()==5)delegate.recoverSession();
            return true;
        });popup.show();
    }
    private void startSearch(){
        if(currentId!=null)return;
        searching=true;title.setVisibility(GONE);subtitle.setVisibility(GONE);
        search.setVisibility(VISIBLE);search.requestFocus();
        navigation.set(Icon.BACK,R.string.loom_msg_back);action.set(Icon.SEARCH,R.string.loom_msg_find_user);
        InputMethodManager keyboard=(InputMethodManager)getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if(keyboard!=null)keyboard.showSoftInput(search,InputMethodManager.SHOW_IMPLICIT);
    }
    private void submitSearch(){
        String query=search.getText().toString().trim();
        if(query.isEmpty())return;
        hideKeyboard(search);
        delegate.openSearch(query);
    }
    private void endSearch(){
        if(!searching)return;
        searching=false;hideKeyboard(search);
        search.setText("");search.clearFocus();search.setVisibility(GONE);
        title.setVisibility(VISIBLE);subtitle.setVisibility(VISIBLE);
        drawChats();
    }
    private void hideKeyboard(View v){
        InputMethodManager keyboard=(InputMethodManager)getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if(keyboard!=null)keyboard.hideSoftInputFromWindow(v.getWindowToken(),0);
    }
    /** For controller-driven opening (for example a verified search result). */
    public void navigateToConversation(String id,CharSequence title){
        OpenRequired(id,title);
    }
    private void OpenRequired(String id,CharSequence title){
        if(currentId!=null) draftToMemory();
        open(new Chat(Objects.requireNonNull(id),Objects.requireNonNull(title).toString(),"",0,0));
    }
    public boolean isConversationOpen(){return currentId!=null;}
    /** Use from Activity.onBackPressed; returns false at chat-list root. */
    public boolean handleBack(){
        if(currentId!=null){backToChats();return true;}
        if(searching){endSearch();return true;}
        return false;
    }
    public void backToChats(){
        if(currentId!=null)draftToMemory();
        currentId=null;currentTitle=null;messageLoading=false;messageError=null;sendAllowed=false;
        messages=Collections.emptyList();
        hideKeyboard(draft);draft.getText().clear();draft.clearFocus();
        drawChats();delegate.refreshChats();
    }
    private void draftToMemory(){
        if(currentId==null)return;
        String s=draft.getText().toString();if(s.isEmpty())drafts.remove(currentId);else drafts.put(currentId,s);
    }
    public void clearSensitiveState(){
        currentId=null;currentTitle=null;allChats=Collections.emptyList();messages=Collections.emptyList();
        drafts.clear();pending.clear();draft.getText().clear();search.getText().clear();
        chatAdapter.rows.clear();chatAdapter.notifyDataSetChanged();messageAdapter.rows.clear();messageAdapter.notifyDataSetChanged();
        sendAllowed=false;chatLoading=false;messageLoading=false;chatError=null;messageError=null;
        searching=false;hideKeyboard(draft);drawChats();
    }
    public void showChats(List<Chat> chats,boolean loading,CharSequence error){
        if(chats!=null)allChats=new ArrayList<>(chats);
        chatLoading=loading;chatError=error;
        if(currentId==null)drawChats();
    }
    /** Ignores responses for another conversation. Controller should first navigateToConversation. */
    public void showConversation(String id,CharSequence name,List<Message> items,boolean loading,CharSequence error,boolean canSend){
        if(!Objects.equals(id,currentId))return;
        if(name!=null)currentTitle=name.toString();
        if(items!=null)messages=new ArrayList<>(items);
        messageLoading=loading;messageError=error;sendAllowed=canSend;
        drawConversation(false);
    }
    /** Success means controller accepted the text durably; it does not mark a message delivered. */
    public void sendFinished(String id,boolean ok,CharSequence error){
        String submitted=pending.remove(id);
        if(submitted==null)return;
        if(ok && submitted.equals(drafts.get(id)))drafts.remove(id);
        if(!Objects.equals(id,currentId))return;
        if(ok && submitted.contentEquals(draft.getText()))draft.getText().clear();
        if(!ok){messageError=error==null?getContext().getString(R.string.loom_msg_send_failed):error;renderState(messageLoading,messageError,messages.isEmpty(),R.string.loom_msg_empty_messages);}
        syncSendButton();
    }
    private void submit(){
        if(currentId==null || !sendAllowed || pending.containsKey(currentId))return;
        String value=draft.getText().toString();
        if(value.trim().isEmpty())return;
        String id=currentId;
        pending.put(id,value);draftToMemory();syncSendButton();
        try{delegate.sendText(id,value);}catch(RuntimeException failure){sendFinished(id,false,null);}
    }
    private void syncSendButton(){
        boolean enabled=currentId!=null && sendAllowed && !pending.containsKey(currentId) && !draft.getText().toString().trim().isEmpty();
        send.setEnabled(enabled); send.setAlpha(enabled?1f:0.45f);
        draft.setEnabled(currentId!=null && sendAllowed);
    }
    private void drawChats(){
        toolbar.setBackgroundColor(background); body.setBackgroundColor(background);
        title.setText(R.string.app_name);subtitle.setText(R.string.loom_msg_chats);
        composer.setVisibility(GONE);
        navigation.set(searching?Icon.BACK:Icon.MENU,searching?R.string.loom_msg_back:R.string.loom_msg_menu);
        action.set(Icon.SEARCH,searching?R.string.loom_msg_find_user:R.string.loom_msg_search);
        title.setVisibility(searching?GONE:VISIBLE);subtitle.setVisibility(searching?GONE:VISIBLE);
        search.setVisibility(searching?VISIBLE:GONE);menu.setVisibility(VISIBLE);
        list.setStackFromBottom(false);list.setTranscriptMode(ListView.TRANSCRIPT_MODE_DISABLED);
        list.setPadding(0,0,0,0);
        if(list.getAdapter()!=chatAdapter)list.setAdapter(chatAdapter);
        applyChats();
    }
    private void applyChats(){
        String query=searching?search.getText().toString().trim().toLowerCase(Locale.ROOT):"";
        chatAdapter.rows.clear();
        for(Chat c:allChats){if(query.isEmpty()||c.title.toLowerCase(Locale.ROOT).contains(query)||c.preview.toLowerCase(Locale.ROOT).contains(query))chatAdapter.rows.add(c);}
        chatAdapter.notifyDataSetChanged();
        renderState(chatLoading,chatError,chatAdapter.rows.isEmpty(),searching?R.string.loom_msg_empty_search:R.string.loom_msg_empty_chats);
    }
    private void drawConversation(boolean reset){
        title.setText(currentTitle);subtitle.setText(R.string.loom_msg_conversation);
        navigation.set(Icon.BACK,R.string.loom_msg_back);action.set(Icon.REFRESH,R.string.loom_msg_refresh);
        toolbar.setBackgroundColor(background); body.setBackgroundColor(wallpaper);
        title.setVisibility(VISIBLE);subtitle.setVisibility(VISIBLE);search.setVisibility(GONE);menu.setVisibility(GONE);
        composer.setVisibility(VISIBLE);syncSendButton();
        boolean atBottom=list.getAdapter()!=messageAdapter || list.getLastVisiblePosition()>=messageAdapter.getCount()-2;
        int previousFirst=list.getFirstVisiblePosition();
        View first=list.getChildAt(0);int previousTop=first==null?0:first.getTop();
        String previousAnchor=previousFirst>=0 && previousFirst<messageAdapter.rows.size()?messageAdapter.rows.get(previousFirst).id:null;
        list.setStackFromBottom(true);list.setTranscriptMode(ListView.TRANSCRIPT_MODE_DISABLED);
        list.setPadding(0,dp(6),0,dp(6));
        if(list.getAdapter()!=messageAdapter){list.setAdapter(messageAdapter);reset=true;}
        messageAdapter.rows.clear();messageAdapter.rows.addAll(messages);messageAdapter.notifyDataSetChanged();
        if(!messages.isEmpty()){
            if(reset||atBottom)list.setSelection(messages.size()-1);
            else if(previousAnchor!=null){
                int anchor=0;for(int i=0;i<messages.size();i++)if(previousAnchor.equals(messages.get(i).id)){anchor=i;break;}
                list.setSelectionFromTop(anchor,previousTop);
            }
        }
        renderState(messageLoading,messageError,messages.isEmpty(),R.string.loom_msg_empty_messages);
    }
    private void renderState(boolean loading,CharSequence error,boolean noRows,int emptyResource){
        boolean hasError=error!=null&&error.length()>0;
        noticeBar.setVisibility(hasError||loading&&!noRows?VISIBLE:GONE);
        notice.setText(hasError?error:getContext().getString(R.string.loom_msg_loading));
        spinner.setVisibility(loading&&noRows?VISIBLE:GONE);
        empty.setVisibility(noRows&&!loading?VISIBLE:GONE);
        empty.setText(hasError?R.string.loom_msg_empty_error:emptyResource);
    }

    private TextView label(int size,int color){
        TextView v=new TextView(getContext());v.setTextSize(size);v.setTextColor(color);v.setTextDirection(TEXT_DIRECTION_FIRST_STRONG);return v;
    }
    private View rule(){View view=new View(getContext());view.setBackgroundColor(divider);return view;}
    private GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private Drawable bubble(boolean isOutgoing){
        GradientDrawable d=shape(isOutgoing?outgoing:incoming,14);
        boolean right=isOutgoing==(getLayoutDirection()!=LAYOUT_DIRECTION_RTL);
        float a=dp(14),b=dp(5);
        d.setCornerRadii(right?new float[]{a,a,a,a,b,b,a,a}:new float[]{a,a,a,a,a,a,b,b});return d;
    }
    private RippleDrawable ripple(int color){return new RippleDrawable(ColorStateList.valueOf(0x22778888),shape(color,0),null);}
    private int dp(float v){return LayoutHelper.dp(getContext(),v);}
    private String time(long millis){return millis<=0?"":DateFormat.getTimeFormat(getContext()).format(new Date(millis));}
    private String chatTime(long millis){
        if(millis<=0)return "";
        return android.text.format.DateUtils.isToday(millis)?time(millis):DateFormat.getDateFormat(getContext()).format(new Date(millis));
    }
    private String day(long millis){return millis<=0?"":DateFormat.getDateFormat(getContext()).format(new Date(millis));}
    private int statusResource(Status s){switch(s){case QUEUED:return R.string.loom_msg_queued;case SENDING:return R.string.loom_msg_sending;case SENT:return R.string.loom_msg_sent;case DELIVERED:return R.string.loom_msg_delivered;case READ:return R.string.loom_msg_read;case FAILED:return R.string.loom_msg_failed;default:return R.string.loom_msg_received;}}

    private final class ChatAdapter extends BaseAdapter {
        final ArrayList<Chat> rows=new ArrayList<>();
        public int getCount(){return rows.size();} public Object getItem(int i){return rows.get(i);} public long getItemId(int i){return i;}
        public View getView(int i,View recycled,ViewGroup p){
            ChatCell cell=recycled instanceof ChatCell?(ChatCell)recycled:new ChatCell();
            cell.bind(rows.get(i));return cell;
        }
    }
    private final class ChatCell extends LinearLayout{
        final TextView avatar,name,preview,date,badge;
        ChatCell(){
            super(LoomMessengerView.this.getContext());setOrientation(VERTICAL);setBackground(ripple(background));
            LinearLayout row=new LinearLayout(getContext());row.setGravity(Gravity.CENTER_VERTICAL);row.setPaddingRelative(dp(12),dp(10),dp(12),dp(10));
            avatar=label(20,onAccent);avatar.setTypeface(Typeface.DEFAULT,Typeface.BOLD);avatar.setBackground(shape(accent,28));avatar.setGravity(Gravity.CENTER);
            row.addView(avatar,new LayoutParams(dp(54),dp(54)));
            LinearLayout lines=new LinearLayout(getContext());lines.setOrientation(VERTICAL);LayoutParams linesParams=new LayoutParams(0,-2,1);linesParams.setMarginStart(dp(12));
            LinearLayout upper=new LinearLayout(getContext());upper.setGravity(Gravity.CENTER_VERTICAL);
            name=label(16,text);name.setTypeface(Typeface.DEFAULT,Typeface.BOLD);name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
            upper.addView(name,new LayoutParams(0,-2,1));date=label(12,secondary);upper.addView(date,new LayoutParams(-2,-2));
            lines.addView(upper,new LayoutParams(-1,-2));
            LinearLayout lower=new LinearLayout(getContext());lower.setGravity(Gravity.CENTER_VERTICAL);
            preview=label(14,secondary);preview.setSingleLine(true);preview.setEllipsize(TextUtils.TruncateAt.END);
            lower.addView(preview,new LayoutParams(0,-2,1));
            badge=label(12,onAccent);badge.setGravity(Gravity.CENTER);badge.setMinWidth(dp(22));badge.setPaddingRelative(dp(5),dp(3),dp(5),dp(3));badge.setBackground(shape(accent,12));
            LayoutParams badgeParams=new LayoutParams(-2,-2);badgeParams.setMarginStart(dp(6));lower.addView(badge,badgeParams);
            LayoutParams lowerParams=new LayoutParams(-1,-2);lowerParams.topMargin=dp(5);lines.addView(lower,lowerParams);
            row.addView(lines,linesParams);addView(row,new LayoutParams(-1,-2));
            View line=rule();LayoutParams lineParams=new LayoutParams(-1,dp(1));lineParams.setMarginStart(dp(78));addView(line,lineParams);
        }
        void bind(Chat c){
            String trimmed=c.title.trim();
            avatar.setText(trimmed.isEmpty()?"?":new String(Character.toChars(trimmed.codePointAt(0))).toUpperCase(Locale.ROOT));
            avatar.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            name.setText(c.title);preview.setText(c.preview);date.setText(chatTime(c.epochMillis));
            badge.setVisibility(c.unreadCount>0?VISIBLE:GONE);badge.setText(c.unreadCount>99?"99+":String.valueOf(c.unreadCount));
            badge.setContentDescription(getContext().getString(R.string.loom_msg_unread,c.unreadCount));
        }
    }
    private final class MessageAdapter extends BaseAdapter {
        final ArrayList<Message> rows=new ArrayList<>();
        public int getCount(){return rows.size();}public Object getItem(int i){return rows.get(i);}public long getItemId(int i){return i;}
        public View getView(int i,View recycled,ViewGroup p){
            MessageCell cell=recycled instanceof MessageCell?(MessageCell)recycled:new MessageCell();
            Message m=rows.get(i);
            String d=day(m.epochMillis);
            boolean newDay=!d.isEmpty()&&(i==0||!d.equals(day(rows.get(i-1).epochMillis)));
            cell.bind(m,newDay?d:"");return cell;
        }
    }
    private final class MessageCell extends LinearLayout{
        final LinearLayout row,card;
        final TextView date,content,meta;
        MessageCell(){
            super(LoomMessengerView.this.getContext());setOrientation(VERTICAL);
            setPaddingRelative(dp(8),dp(3),dp(8),dp(3));
            date=label(12,secondary);date.setGravity(Gravity.CENTER);date.setBackground(shape(surface,12));
            date.setPaddingRelative(dp(10),dp(5),dp(10),dp(5));
            addView(date,LayoutHelper.createLinear(getContext(),-2,-2,Gravity.CENTER_HORIZONTAL,0,6,0,7));
            row=new LinearLayout(getContext());row.setOrientation(HORIZONTAL);addView(row,new LayoutParams(-1,-2));
            card=new LinearLayout(getContext());card.setOrientation(VERTICAL);card.setPaddingRelative(dp(12),dp(8),dp(10),dp(7));
            content=label(16,text);
            content.setTextIsSelectable(true);content.setMaxWidth(Math.max(dp(120),(int)(getResources().getDisplayMetrics().widthPixels*0.76)-dp(24)));
            card.addView(content,new LayoutParams(-2,-2));meta=label(11,secondary);meta.setGravity(Gravity.END);
            card.addView(meta,new LayoutParams(-1,-2));row.addView(card,new LayoutParams(-2,-2));
        }
        void bind(Message m,String section){
            date.setVisibility(section.isEmpty()?GONE:VISIBLE);date.setText(section);
            row.setGravity(m.outgoing?Gravity.END:Gravity.START);
            card.setBackground(bubble(m.outgoing));content.setText(m.text);
            String timestamp=time(m.epochMillis);
            String status=m.outgoing?getContext().getString(statusResource(m.status)):"";
            meta.setText(timestamp+(status.isEmpty()?"":"  "+status));
            meta.setTextColor(m.status==Status.FAILED?0xffd56464:m.status==Status.READ?accent:secondary);
        }
    }
    private enum Icon { MENU,BACK,SEARCH,MORE,REFRESH,SEND }
    private IconButton icon(Icon type,int description,int color){return new IconButton(type,description,color);}
    private final class IconButton extends View{
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);private Icon type;private final int color;
        IconButton(Icon type,int description,int color){
            super(LoomMessengerView.this.getContext());this.color=color;
            set(type,description);setFocusable(true);setClickable(true);
            setBackground(new RippleDrawable(ColorStateList.valueOf(0x22778888),shape(0x00000000,24),shape(0xffffffff,24)));
        }
        void set(Icon icon,int description){type=icon;setContentDescription(getContext().getString(description));invalidate();}
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);canvas.save();float scale=getResources().getDisplayMetrics().density;
            canvas.translate(getWidth()/2f,getHeight()/2f);canvas.scale(scale,scale);
            p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            boolean rtl=getLayoutDirection()==LAYOUT_DIRECTION_RTL;
            switch(type){
                case MENU:for(int y=-7;y<=7;y+=7)canvas.drawLine(-10,y,10,y,p);break;
                case BACK: if(rtl)canvas.scale(-1,1);canvas.drawLine(9,0,-9,0,p);canvas.drawLine(-9,0,-1,-8,p);canvas.drawLine(-9,0,-1,8,p);break;
                case SEARCH:canvas.drawCircle(-2,-2,7,p);canvas.drawLine(3,3,10,10,p);break;
                case MORE:p.setStyle(Paint.Style.FILL);for(int y=-7;y<=7;y+=7)canvas.drawCircle(0,y,1.8f,p);break;
                case REFRESH:canvas.drawArc(-9,-9,9,9,-65,285,false,p);canvas.drawLine(9,-9,9,-1,p);canvas.drawLine(1,-1,9,-1,p);break;
                case SEND:if(rtl)canvas.scale(-1,1);p.setStyle(Paint.Style.FILL);Path arrow=new Path();arrow.moveTo(-10,-9);arrow.lineTo(12,0);arrow.lineTo(-10,9);arrow.lineTo(-7,1);arrow.lineTo(4,0);arrow.lineTo(-7,-1);arrow.close();canvas.drawPath(arrow,p);break;
            }canvas.restore();
        }
    }
}
