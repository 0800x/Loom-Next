package org.telegram.ui;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.view.InputDevice;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountApi;
import io.loom.next.session.ChatApi;
import io.loom.next.session.FileAttachmentApi;
import io.loom.next.session.VoicePreparation;
import org.hamcrest.Description;
import org.hamcrest.Matcher;
import org.hamcrest.TypeSafeMatcher;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Components.ChatActivityEnterView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.junit.Assert.*;

/** Executed inside the genuine launcher/two-user original Node acceptance test.
 * No fake mic/audio source, fake conversation, direct UI state mutation or Node
 * mock. Emulator permission grant is test-only; every actual user operation is
 * performed through the real composer, preview and message cell. */
final class LoomVoiceEndToEnd {
    private static final String INCOMING="CI incoming verified voice";
    private LoomVoiceEndToEnd(){}
    /** The recording dot and actual audio playback are intentionally animated.
     * Espresso global idle is not meaningful during capture. Read the bounded
     * actual native hierarchy on the main thread; inject one physical touchscreen
     * gesture at the visible real control. No performClick, direct host call,
     * fake UI state, or disabled production animation. */
    private static final class ActualVoiceControls {
        private final LaunchActivity activity;
        private final Handler main=new Handler(Looper.getMainLooper());
        ActualVoiceControls(LaunchActivity activity){this.activity=activity;}
        private static final class Target {
            final float x,y;
            Target(float x,float y){this.x=x;this.y=y;}
        }
        private void collect(View view,Matcher<View> match,boolean audio,ArrayList<Target> targets){
            if(view==null||!view.isShown()||view.getAlpha()<=0f)return;
            if(view.isEnabled()&&view.isAttachedToWindow()&&match.matches(view)){
                Rect visible=new Rect();
                if(view.getLocalVisibleRect(visible)&&!visible.isEmpty()){
                    float x=visible.exactCenterX(),y=visible.exactCenterY();
                    if(audio){
                        // Proven real MediaActionDrawable circle, not waveform seek.
                        float density=view.getResources().getDisplayMetrics().density;
                        x=47*density;y=33*density;
                    }
                    if(visible.contains((int)x,(int)y)){
                        int[] screen=new int[2];view.getLocationOnScreen(screen);
                        targets.add(new Target(screen[0]+x,screen[1]+y));
                    }
                }
            }
            if(view instanceof ViewGroup){
                ViewGroup group=(ViewGroup)view;
                for(int i=0;i<group.getChildCount();i++)collect(group.getChildAt(i),match,audio,targets);
            }
        }
        private Target await(Matcher<View> match,boolean audio)throws Exception{
            long deadline=SystemClock.elapsedRealtime()+90000;
            do{
                CountDownLatch observed=new CountDownLatch(1);
                AtomicReference<Target> target=new AtomicReference<>();
                AtomicReference<Throwable> failure=new AtomicReference<>();
                main.post(()->{
                    try{
                        if(activity.isFinishing()||activity.isDestroyed())throw new AssertionError("Actual launcher closed during voice interaction");
                        if(activity.getActionBarLayout()==null||activity.getActionBarLayout().getLastFragment()==null
                                ||activity.getActionBarLayout().getLastFragment().getClass()!=ChatActivity.class)
                            throw new AssertionError("Actual chat is not active during voice interaction");
                        ArrayList<Target> targets=new ArrayList<>();
                        collect(activity.getWindow().getDecorView(),match,audio,targets);
                        if(targets.size()>1)throw new AssertionError("Ambiguous actual voice control");
                        if(targets.size()==1)target.set(targets.get(0));
                    }catch(Throwable problem){failure.set(problem);}
                    finally{observed.countDown();}
                });
                if(!observed.await(3,TimeUnit.SECONDS))throw new AssertionError("Actual UI main thread did not respond during voice animation");
                if(failure.get()!=null)throw new AssertionError("Actual voice control observation failed",failure.get());
                if(target.get()!=null)return target.get();
                Thread.sleep(100);
            }while(SystemClock.elapsedRealtime()<deadline);
            throw new AssertionError("Expected actual enabled voice control or playback state was not reached: "+match);
        }
        void visible(Matcher<View> match)throws Exception{await(match,false);}
        void tap(Matcher<View> match)throws Exception{tap(match,false);}
        void tapAudio(Matcher<View> match)throws Exception{tap(match,true);}
        private void tap(Matcher<View> match,boolean audio)throws Exception{
            Target target=await(match,audio);
            long downTime=SystemClock.uptimeMillis();
            MotionEvent down=MotionEvent.obtain(downTime,downTime,MotionEvent.ACTION_DOWN,target.x,target.y,0);
            down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try{
                assertTrue("Actual voice touch DOWN accepted",InstrumentationRegistry.getInstrumentation().getUiAutomation().injectInputEvent(down,true));
            }finally{down.recycle();}
            Thread.sleep(40);
            MotionEvent up=MotionEvent.obtain(downTime,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,target.x,target.y,0);
            up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try{
                assertTrue("Actual voice touch UP accepted",InstrumentationRegistry.getInstrumentation().getUiAutomation().injectInputEvent(up,true));
            }finally{up.recycle();}
        }
    }
    private static Matcher<View> composer(int label){return allOf(withContentDescription(label),isDescendantOfA(isAssignableFrom(ChatActivityEnterView.class)));}
    private static Matcher<View> incomingCell(ChatActivity.LoomAudioState state,boolean advanced){
        return allOf(withContentDescription(containsString(INCOMING)),new TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View view){
                if(!(view instanceof ChatMessageCell))return false;ChatMessageCell cell=(ChatMessageCell)view;
                return cell.getLoomAudioState()==state&&(!advanced||cell.getLoomAudioProgress()>0.01f);
            }
            @Override public void describeTo(Description d){d.appendText("Actual upstream audio message state ").appendValue(state).appendText(advanced?" with measured player progress":"");}
        });
    }
    private static Set<String> existingVoice(ChatApi api,ChatApi.Peer own,ChatApi.Peer sender,byte[] agreement,String address,DiscoveryVerifier.Verified n)throws Exception{
        Set<String> ids=new HashSet<>();String cursor=null;
        for(int page=0;page<16;page++){
            ChatApi.SyncPage result=api.sync(cursor,200);
            for(ChatApi.Event event:result.events){
                if(!"message.created".equals(event.kind)||!address.equals(event.payload.optString("senderAddress")))continue;
                String clear=api.decryptText(event,own,sender,agreement);
                try(VerifiedFileAttachment voice=VerifiedFileAttachment.parseMedia(clear,n.authority)){
                    if(voice.kind()==VerifiedFileAttachment.Kind.VOICE)ids.add(event.payload.getString("clientId"));
                }catch(SecurityException ignored){}
            }
            if(!result.hasMore)return ids;cursor=result.nextCursor;
        }
        throw new AssertionError("Voice test could not enumerate bounded isolated conversation history");
    }
    private static ChatApi.Event awaitVoice(ChatApi api,ChatApi.Peer own,ChatApi.Peer sender,byte[] agreement,String address,DiscoveryVerifier.Verified n,Set<String> previous)throws Exception{
        long deadline=System.currentTimeMillis()+90000;
        do{
            String cursor=null;
            for(int page=0;page<16;page++){
                ChatApi.SyncPage result=api.sync(cursor,200);
                for(ChatApi.Event event:result.events){
                    if(!"message.created".equals(event.kind)||!address.equals(event.payload.optString("senderAddress"))||previous.contains(event.payload.optString("clientId")))continue;
                    String clear=api.decryptText(event,own,sender,agreement);
                    try(VerifiedFileAttachment voice=VerifiedFileAttachment.parseMedia(clear,n.authority)){
                        if(voice.kind()==VerifiedFileAttachment.Kind.VOICE)return event;
                    }catch(SecurityException ignored){}
                }
                if(!result.hasMore)break;cursor=result.nextCursor;
            }
            Thread.sleep(150);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("No actual encrypted microphone recording delivered");
    }
    static void run(ActivityScenario<LaunchActivity> app,DiscoveryVerifier.Verified n,
            AccountApi.Session remote,byte[] remoteSign,byte[] remoteAgree,ChatApi peerApi,ChatApi.Peer own,
            ChatApi.Peer nativePeer,String nativeAddress,String conversation)throws Exception{
        assertEquals("https://127.0.0.1:17483",n.endpoint);
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue("Actual emulator runtime permission grant requires API 28+",Build.VERSION.SDK_INT>=28);
        InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(context.getPackageName(),Manifest.permission.RECORD_AUDIO);
        assertEquals(PackageManager.PERMISSION_GRANTED,context.checkSelfPermission(Manifest.permission.RECORD_AUDIO));
        AtomicReference<LaunchActivity> active=new AtomicReference<>();
        app.onActivity(a->{assertEquals(ChatActivity.class,a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1).getClass());active.set(a);});
        ActualVoiceControls ui=new ActualVoiceControls(active.get());
        Set<String> before=existingVoice(peerApi,own,nativePeer,remoteAgree,nativeAddress,n);
        // Short tap is the genuine accessible locked capture action; discard a
        // real take first to prove no implicit send and cleanup on cancel.
        ui.tap(composer(org.telegram.messenger.R.string.AccDescrVoiceMessage));
        ui.visible(composer(org.telegram.messenger.R.string.AccDescrStopRecording));
        Thread.sleep(1000);
        ui.tap(composer(org.telegram.messenger.R.string.DiscardVoiceMessageAction));
        ui.visible(composer(org.telegram.messenger.R.string.AccDescrVoiceMessage));
        assertEquals(before,existingVoice(peerApi,own,nativePeer,remoteAgree,nativeAddress,n));
        // Actual microphone capture, explicit stop, actual prepared preview,
        // then explicit send. No generated audio replaces the native recording.
        ui.tap(composer(org.telegram.messenger.R.string.AccDescrVoiceMessage));
        ui.visible(composer(org.telegram.messenger.R.string.AccDescrStopRecording));
        File privateCapture=new File(context.getNoBackupFilesDir(),"loom-voice-capture-v1");
        assertTrue(privateCapture.isDirectory());assertNotNull(privateCapture.list());assertEquals("Recording must have no named plaintext file",0,privateCapture.list().length);
        Thread.sleep(4500);
        ui.tap(composer(org.telegram.messenger.R.string.AccDescrStopRecording));
        ui.tap(composer(org.telegram.messenger.R.string.AccActionPlay));
        ui.tap(composer(org.telegram.messenger.R.string.AccActionPause));
        ui.visible(composer(org.telegram.messenger.R.string.AccActionPlay));
        assertEquals("Preview must not transmit until explicit Send",before,existingVoice(peerApi,own,nativePeer,remoteAgree,nativeAddress,n));
        ui.tap(composer(org.telegram.messenger.R.string.Send));
        ui.visible(composer(org.telegram.messenger.R.string.AccDescrVoiceMessage));
        ChatApi.Event delivered=awaitVoice(peerApi,own,nativePeer,remoteAgree,nativeAddress,n,before);
        String document=peerApi.decryptText(delivered,own,nativePeer,remoteAgree);
        assertFalse(delivered.payload.toString().contains("voice.m4a"));assertFalse(delivered.payload.toString().contains("durationMs"));
        try(FileAttachmentApi media=new FileAttachmentApi(n,n.nodeId,remote,remoteSign)){
            try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(document,n.authority)){
                assertEquals(VerifiedFileAttachment.Kind.VOICE,descriptor.kind());assertTrue(descriptor.durationMillis()>=VoicePreparation.MIN_MS);assertTrue(descriptor.durationMillis()<=VoicePreparation.MAX_MS);
                double[] waveform=descriptor.waveform();assertTrue("Capture must contain real sampled amplitude values",waveform.length>0&&waveform.length<=64);
                for(double sample:waveform)assertTrue(Double.isFinite(sample)&&sample>=0&&sample<=1);
                byte[] encrypted=media.download(descriptor),clear=null;
                try{clear=MediaCipher.decrypt(descriptor,encrypted);assertEquals(descriptor.durationMillis(),VoicePreparation.validateAuthenticated(clear,descriptor.durationMillis()));}
                finally{Arrays.fill(encrypted,(byte)0);if(clear!=null)Arrays.fill(clear,(byte)0);}
            }
            // Actual encoded AAC-LC fixture (5.5s, mono 44.1k/64k) uploaded through
            // Bob's authenticated transport, then real incoming message UI playback.
            byte[] fixture;
            try(InputStream input=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("loom-voice-e2e.m4a");ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] block=new byte[4096];int count;while((count=input.read(block))!=-1)out.write(block,0,count);fixture=out.toByteArray();
            }
            try{
                int duration=VoicePreparation.validateAuthenticated(fixture,5500);
                try(MediaCipher.Sealed sealed=MediaCipher.encrypt(fixture)){
                    byte[] encrypted=sealed.ciphertext();try{
                        FileAttachmentApi.Receipt receipt=media.upload(conversation,encrypted,fixture.length);
                        // Deliberately omit waveform for fixture: don't invent measured peaks.
                        String frame=VerifiedFileAttachment.encodeVoice(INCOMING,"voice.m4a",receipt.url,n.authority,sealed,duration,new double[0]);
                        peerApi.send(peerApi.prepareText(conversation,own,nativePeer,frame,UUID.randomUUID().toString(),null));
                    }finally{Arrays.fill(encrypted,(byte)0);}
                }
            }finally{Arrays.fill(fixture,(byte)0);}
        }
        ui.tapAudio(incomingCell(ChatActivity.LoomAudioState.STOPPED,false));
        ui.tapAudio(incomingCell(ChatActivity.LoomAudioState.PLAYING,true));
        ui.visible(incomingCell(ChatActivity.LoomAudioState.PAUSED,true));
        // Explicit resume verifies the authentic player, not a local fake icon.
        ui.tapAudio(incomingCell(ChatActivity.LoomAudioState.PAUSED,true));
        ui.tapAudio(incomingCell(ChatActivity.LoomAudioState.PLAYING,true));
        ui.visible(incomingCell(ChatActivity.LoomAudioState.PAUSED,true));
        assertEquals(0,privateCapture.list().length);
    }
}
