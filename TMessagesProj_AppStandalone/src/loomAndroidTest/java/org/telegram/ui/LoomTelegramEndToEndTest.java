package org.telegram.ui;

import android.os.Bundle;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.ViewGroup;
import android.widget.EditText;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.espresso.UiController;
import androidx.test.espresso.intent.Intents;
import static androidx.test.espresso.intent.Intents.intending;
import static androidx.test.espresso.intent.Intents.intended;
import static androidx.test.espresso.intent.matcher.IntentMatchers.hasAction;
import androidx.test.espresso.ViewAction;
import androidx.test.espresso.ViewInteraction;
import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.MediaCipher;
import io.loom.next.auth.VerifiedFileAttachment;
import io.loom.next.identity.DiscoveryVerifier;
import io.loom.next.session.AccountApi;
import io.loom.next.session.ChatApi;
import io.loom.next.session.FileAttachmentApi;
import io.loom.next.transport.NodeTransport;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.web.R;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Components.ChatActivityEnterView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.hamcrest.Matchers.startsWith;
import static org.hamcrest.Matchers.containsString;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.*;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static org.junit.Assert.*;

/** Genuine upstream Telegram launcher, navigation, dialogs, chat cells and
 * composer, against the disposable original Loom Node only. */
@RunWith(AndroidJUnit4.class)
public class LoomTelegramEndToEndTest {
    private static final String ORIGIN="https://127.0.0.1:17483";
    private static final String PASSWORD="disposable-telegram-ci-password-42";
    private static final String PEER_NAME="CI Loom Peer";
    private static final String OUTGOING_PREFIX="سلام از صفحه ", OUTGOING_SUFFIX=" گفتگوی واقعی 🌱", PICKED_EMOJI="😀";
    private static final String OUTGOING=OUTGOING_PREFIX+PICKED_EMOJI+OUTGOING_SUFFIX;
    private static final String INCOMING="پیام برگشتی از نود واقعی ✅";
    static ViewInteraction waitFor(org.hamcrest.Matcher<View> match,boolean enabled)throws Exception{
        long deadline=System.currentTimeMillis()+90000;Throwable last=null;
        do{try{
            ViewInteraction v=onView(org.hamcrest.Matchers.allOf(match,isDisplayed()));
            v.check(matches(enabled?isEnabled():isDisplayed()));return v;
        }catch(AssertionError|RuntimeException e){last=e;Thread.sleep(300);}}while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Expected actual Telegram UI control did not appear",last);
    }
    static ViewInteraction visible(org.hamcrest.Matcher<View> match)throws Exception{return waitFor(match,false);}
    static ViewInteraction dialogPositive(int label)throws Exception{
        return waitFor(org.hamcrest.Matchers.allOf(withId(android.R.id.button1),withText(label)),true);
    }
    static void fill(int hint,String value)throws Exception{
        long deadline=System.currentTimeMillis()+90000;Throwable last=null;
        do{try{
            ViewInteraction field=onView(withHint(hint));
            field.check(matches(isEnabled()));
            try{field.perform(scrollTo());}catch(RuntimeException ignored){}
            field.perform(replaceText(value),closeSoftKeyboard());return;
        }catch(AssertionError|RuntimeException e){last=e;Thread.sleep(300);}}while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Expected Loom field was not available",last);
    }
    static String unique(String prefix){return prefix+UUID.randomUUID().toString().replace("-","").substring(0,12);}
    private static org.hamcrest.Matcher<View> upstreamTitle(String expected){
        return new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View view){
                return view instanceof org.telegram.ui.ActionBar.SimpleTextView&&expected.contentEquals(((org.telegram.ui.ActionBar.SimpleTextView)view).getText());
            }
            @Override public void describeTo(org.hamcrest.Description description){description.appendText("Actual upstream title view");}
        };
    }
    private static boolean hasAdapter(View view,Class<?> adapter){
        if(view instanceof androidx.recyclerview.widget.RecyclerView&&adapter.isInstance(((androidx.recyclerview.widget.RecyclerView)view).getAdapter()))return true;
        if(view instanceof android.view.ViewGroup){android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int j=0;j<group.getChildCount();j++)if(hasAdapter(group.getChildAt(j),adapter))return true;
        }
        return false;
    }
    private static void assertBelowStatusBar(org.hamcrest.Matcher<View> match)throws Exception{
        visible(match).perform(new ViewAction(){
            @Override public org.hamcrest.Matcher<View> getConstraints(){return isDisplayed();}
            @Override public String getDescription(){return "Confirm actual control is below system status bar";}
            @Override public void perform(UiController ui,View view){
                WindowInsetsCompat insets=ViewCompat.getRootWindowInsets(view);
                assertNotNull(insets);
                int top=insets.getInsets(WindowInsetsCompat.Type.statusBars()|WindowInsetsCompat.Type.displayCutout()).top;
                int[] location=new int[2];view.getLocationOnScreen(location);
                assertTrue("Actual header overlaps system status bar",location[1]>=top);
            }
        });
    }
    /** Bound the pixels to a genuine visible runtime header without logging its text. */
    private static int[] visibleHeader(View view){
        assertNotNull(view);assertTrue(view.isShown());assertTrue(view.getAlpha()>.9f);
        Rect visible=new Rect();
        assertTrue("Actual header is not visibly attached",view.getGlobalVisibleRect(visible));
        assertTrue("Actual header is clipped",visible.width()>=view.getWidth()*.75f&&visible.height()>=view.getHeight()*.75f);
        WindowInsetsCompat insets=ViewCompat.getRootWindowInsets(view);
        assertNotNull(insets);
        int statusTop=insets.getInsets(WindowInsetsCompat.Type.statusBars()|WindowInsetsCompat.Type.displayCutout()).top;
        int[] location=new int[2];view.getLocationOnScreen(location);
        assertTrue("Actual header overlaps system status bar",location[1]>=statusTop);
        assertTrue(view.getWidth()>=12&&view.getHeight()>=8);
        return new int[]{location[0],location[1],location[0]+view.getWidth(),location[1]+view.getHeight(),statusTop};
    }
    /** The two LoginActivity captures must precede all user/password input.
     * Only currently visible editable controls are inspected. Never log text. */
    private static int assertEmptyVisibleLoginFields(View view){
        int count=0;
        if(view instanceof EditText&&view.isShown()){
            Rect visible=new Rect();
            if(view.getGlobalVisibleRect(visible)&&visible.width()>0&&visible.height()>0){
                assertEquals("Visible login field must be empty before screenshot",0,((EditText)view).length());
                count++;
            }
        }
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)count+=assertEmptyVisibleLoginFields(group.getChildAt(i));
        }
        return count;
    }
    /** Screenshots of disposable setup/account (empty form), contacts, chat,
     * drawer and settings screens only. Never recovery, password-filled,
     * identity fingerprint or real user account screens.
     * Bind actual visible upstream header bounds to the exact captured PNG hash.
     * FLAG_SECURE is temporarily lifted in this test process only and rechecked
     * on restoration. Never save a screenshot of a different window. */
    private static void captureScreen(ActivityScenario<LaunchActivity> app,String role,Class<?> expectedFragment,
            String anchorRole,String expectedActionBarTitle,org.hamcrest.Matcher<View> headerMatcher)throws Exception{
        Instrumentation instrumentation=InstrumentationRegistry.getInstrumentation();
        instrumentation.waitForIdleSync();Thread.sleep(400);
        AtomicReference<int[]> header=new AtomicReference<>();
        AtomicInteger emptyVisibleFields=new AtomicInteger();
        final boolean emptyLogin="setup".equals(role)||"account".equals(role);
        assertTrue("Disposable loopback stage required",ORIGIN.equals(InstrumentationRegistry.getArguments().getString("loomTestNode")));
        app.onActivity(a->{
            assertTrue("Actual Loom activity must be foreground",a.hasWindowFocus());
            assertEquals(LaunchActivity.class,a.getClass());
            BaseFragment current=a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
            assertEquals(expectedFragment,current.getClass());
            if(emptyLogin){emptyVisibleFields.set(assertEmptyVisibleLoginFields(a.getWindow().getDecorView()));
                assertTrue("Actual empty LoginActivity form required",emptyVisibleFields.get()>0);}
            if(expectedActionBarTitle!=null){
                assertNotNull(current.getActionBar());
                assertEquals(expectedActionBarTitle,current.getActionBar().getTitle());
                header.set(visibleHeader(current.getActionBar().getTitleTextView()));
            }
            assertTrue("Production secure-window flag was not enabled",(a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0);
        });
        if(headerMatcher!=null){
            visible(headerMatcher).perform(new ViewAction(){
                @Override public org.hamcrest.Matcher<View> getConstraints(){return isDisplayed();}
                @Override public String getDescription(){return "Capture actual nonsecret header view geometry";}
                @Override public void perform(UiController ui,View view){header.set(visibleHeader(view));}
            });
        }
        assertNotNull(header.get());
        String filename="loom-ci-"+role+".png";
        Context context=instrumentation.getTargetContext();
        int width=0,height=0;
        app.onActivity(a->a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE));
        try{
            instrumentation.waitForIdleSync();Thread.sleep(350);
            app.onActivity(a->{
                assertTrue("Unexpected modal window before visual evidence",a.hasWindowFocus());
                BaseFragment current=a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                assertEquals(expectedFragment,current.getClass());
                if(emptyLogin){emptyVisibleFields.set(assertEmptyVisibleLoginFields(a.getWindow().getDecorView()));
                    assertTrue("Actual empty LoginActivity form required",emptyVisibleFields.get()>0);}
            });
            Bitmap image=instrumentation.getUiAutomation().takeScreenshot();
            assertNotNull(image);
            try{
                width=image.getWidth();height=image.getHeight();
                int[] bounds=header.get();
                assertTrue(bounds[0]>=0&&bounds[1]>=bounds[4]&&bounds[2]<=width&&bounds[3]<=height);
                try(java.io.OutputStream out=context.openFileOutput(filename,Context.MODE_PRIVATE)){
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,out));
                }
            }finally{image.recycle();}
        }finally{
            app.onActivity(a->{
                a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                assertTrue((a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0);
            });
        }
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(InputStream in=context.openFileInput(filename)){
            byte[] buffer=new byte[4096];int read;
            while((read=in.read(buffer))!=-1)sha.update(buffer,0,read);
        }
        StringBuilder hash=new StringBuilder(64);
        for(byte b:sha.digest())hash.append(String.format(Locale.ROOT,"%02x",b&255));
        int[] bounds=header.get();
        JSONObject meta=new JSONObject().put("image",filename).put("sha256",hash.toString())
            .put("width",width).put("height",height).put("fragment",expectedFragment.getName())
            .put("anchorRole",anchorRole).put("headerRect",new JSONArray().put(bounds[0]).put(bounds[1]).put(bounds[2]).put(bounds[3]))
            .put("statusBarBottom",bounds[4]).put("emptyVisibleFields",emptyVisibleFields.get());
        try(OutputStream out=context.openFileOutput("loom-ci-"+role+".json",Context.MODE_PRIVATE)){
            out.write(meta.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
    private static ChatApi.Event awaitIncoming(ChatApi api,String sender)throws Exception{
        long deadline=System.currentTimeMillis()+90000;
        do{for(ChatApi.Event e:api.sync(null,200).events)
            if("message.created".equals(e.kind)&&sender.equals(e.payload.optString("senderAddress")))return e;
            Thread.sleep(250);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("No real incoming message");
    }
    private static Uri document(Context context,String name,byte[] content)throws Exception{return document(context,name,content,"application/octet-stream");}
    private static Uri document(Context context,String name,byte[] content,String mime)throws Exception{
        ContentResolver resolver=context.getContentResolver();
        ContentValues values=new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME,name);
        values.put(MediaStore.Downloads.MIME_TYPE,mime);
        values.put(MediaStore.Downloads.RELATIVE_PATH,"Download/LoomCI");
        values.put(MediaStore.Downloads.IS_PENDING,1);
        Uri uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
        assertNotNull(uri);
        try(OutputStream out=resolver.openOutputStream(uri,"w")){assertNotNull(out);out.write(content);}
        ContentValues published=new ContentValues();published.put(MediaStore.Downloads.IS_PENDING,0);resolver.update(uri,published,null,null);
        return uri;
    }
    private static byte[] readDocument(Context context,Uri uri)throws Exception{
        try(InputStream in=context.getContentResolver().openInputStream(uri);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            assertNotNull(in);byte[] block=new byte[4096];int n;
            while((n=in.read(block))!=-1){if(n==0)continue;out.write(block,0,n);if(out.size()>MediaCipher.MAX_CLEAR_BYTES)throw new AssertionError("Unexpected export size");}
            return out.toByteArray();
        }
    }
    /** Reveal the exact actual attach tab in its real horizontal viewport before
     * the unchanged genuine user click. No picker/host operation is invoked here. */
    static ViewInteraction revealAttachmentTab(int label)throws Exception{
        org.hamcrest.Matcher<View> match=org.hamcrest.Matchers.allOf(withContentDescription(label),isClickable());
        // Find the actual attached control even when completely outside the
        // scroll viewport; shared waitFor() intentionally demands isDisplayed().
        ViewInteraction tab=onView(match);
        long deadline=System.currentTimeMillis()+90000;Throwable last=null;boolean found=false;
        do{try{tab.check(matches(isEnabled()));found=true;break;}
        catch(AssertionError|RuntimeException missing){last=missing;Thread.sleep(300);}}
        while(System.currentTimeMillis()<deadline);
        if(!found)throw new AssertionError("Expected actual attachment tab was not attached and enabled",last);
        try{
            tab.check(matches(isDisplayingAtLeast(90)));
        }catch(AssertionError|RuntimeException clipped){
            // Original fixed-width Telegram attach tabs may extend offscreen.
            // Espresso ScrollToAction requests the actual child rectangle on
            // its genuine HorizontalScrollView (RTL-aware platform scrolling).
            tab.check(matches(isDescendantOfA(isAssignableFrom(android.widget.HorizontalScrollView.class))));
            tab.perform(scrollTo());
        }
        return waitFor(org.hamcrest.Matchers.allOf(match,isDisplayingAtLeast(90)),true);
    }
    private static void chooseFile(int resultCode,Uri uri)throws Exception{chooseAttachment(resultCode,uri,false);}
    private static void chooseAttachment(int resultCode,Uri uri,boolean photo)throws Exception{
        Intents.init();
        try{
            Intent result=uri==null?null:new Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intending(hasAction(Intent.ACTION_OPEN_DOCUMENT)).respondWith(new Instrumentation.ActivityResult(resultCode,result));
            waitFor(withContentDescription(org.telegram.messenger.R.string.AccDescrAttachButton),true).perform(click());
            revealAttachmentTab(photo?org.telegram.messenger.R.string.ChatGallery:org.telegram.messenger.R.string.ChatDocument).perform(click());
            awaitIntent(Intent.ACTION_OPEN_DOCUMENT);
        }finally{Intents.release();}
    }
    private static void awaitIntent(String action)throws Exception{
        long deadline=System.currentTimeMillis()+10000;AssertionError last=null;
        do{
            try{intended(hasAction(action));return;}
            catch(AssertionError failure){last=failure;Thread.sleep(100);}
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Expected exact picker intent did not arrive",last);
    }
    private static ChatApi.Event awaitAnotherIncoming(ChatApi api,String sender,long previousOrder)throws Exception{
        long deadline=System.currentTimeMillis()+90000;
        do{
            for(ChatApi.Event e:api.sync(null,200).events)
                if("message.created".equals(e.kind)&&sender.equals(e.payload.optString("senderAddress"))&&e.payload.optLong("serverOrder")>previousOrder)return e;
            Thread.sleep(250);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("No real file message after leaving conversation");
    }
    /** The chooser result is OS-intent-stubbed against a real MediaStore URI,
     * not the Node, encryption, file I/O, actual Telegram controls or chat cells. */
    private static void fileRoundtrip(ActivityScenario<LaunchActivity> app,DiscoveryVerifier.Verified n,
            AccountApi.Session remote,byte[] remoteSign,byte[] remoteAgree,ChatApi peerApi,
            ChatApi.Peer own,ChatApi.Peer nativePeer,String nativeAddress,String conversation,long previousOrder)throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        byte[] file=new byte[2*1024*1024+71];for(int i=0;i<file.length;i++)file[i]=(byte)(i*31+17);
        byte[] incomingFile=new byte[73129];for(int i=0;i<incomingFile.length;i++)incomingFile[i]=(byte)(i*13+3);
        String name="loom-ci-out-"+UUID.randomUUID()+".bin",incomingName="loom-ci-in-"+UUID.randomUUID()+".bin";
        Uri selected=null,exported=null;
        try(FileAttachmentApi media=new FileAttachmentApi(n,n.nodeId,remote,remoteSign)){
            selected=document(context,name,file);
            // Real attachment menu must issue the real Android SAF action; a
            // cancellation must leave the original text composer available.
            chooseFile(Activity.RESULT_CANCELED,null);
            waitFor(withContentDescription(org.telegram.messenger.R.string.AccDescrAttachButton),true);
            chooseFile(Activity.RESULT_OK,selected);
            visible(withText(name));
            waitFor(org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(ChatActivityEnterView.class))),true).perform(replaceText("CI file caption"),closeSoftKeyboard());
            waitFor(withContentDescription(org.telegram.messenger.R.string.Send),true).perform(click());
            // Leave the actual ChatActivity while upload/send can continue.
            androidx.test.espresso.Espresso.pressBack();fragment(app,DialogsActivity.class);
            ChatApi.Event event=awaitAnotherIncoming(peerApi,nativeAddress,previousOrder);
            String content=peerApi.decryptText(event,own,nativePeer,remoteAgree);
            assertFalse(event.payload.toString().contains(name));
            try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parse(content,n.authority)){
                assertEquals(name,descriptor.name());assertEquals("CI file caption",descriptor.caption());
                byte[] encrypted=media.download(descriptor),clear=null;
                try{clear=MediaCipher.decrypt(descriptor,encrypted);assertArrayEquals(file,clear);}
                finally{Arrays.fill(encrypted,(byte)0);if(clear!=null)Arrays.fill(clear,(byte)0);}
            }
            visible(isAssignableFrom(DialogCell.class)).perform(click());fragment(app,ChatActivity.class);
            visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(name))));
            try(MediaCipher.Sealed sealed=MediaCipher.encrypt(incomingFile)){
                byte[] encrypted=sealed.ciphertext();
                try{
                    FileAttachmentApi.Receipt receipt=media.upload(conversation,encrypted,sealed.clearBytes());
                    String wire=VerifiedFileAttachment.encode("incoming file",incomingName,receipt.url,n.authority,sealed);
                    peerApi.send(peerApi.prepareText(conversation,own,nativePeer,wire,UUID.randomUUID().toString(),null));
                }finally{Arrays.fill(encrypted,(byte)0);}
            }
            ViewInteraction cell=visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(incomingName))));
            exported=document(context,"loom-ci-export-"+UUID.randomUUID()+".bin",new byte[0]);
            Intents.init();
            try{
                Intent result=new Intent().setData(exported).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                intending(hasAction(Intent.ACTION_CREATE_DOCUMENT)).respondWith(new Instrumentation.ActivityResult(Activity.RESULT_OK,result));
                cell.perform(click());awaitIntent(Intent.ACTION_CREATE_DOCUMENT);
            }finally{Intents.release();}
            String saved=context.getString(io.loom.next.session.core.R.string.loom_file_saved);
            visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(incomingName)),withContentDescription(containsString(saved))));
            byte[] clear=readDocument(context,exported);
            try{assertArrayEquals(incomingFile,clear);}finally{Arrays.fill(clear,(byte)0);}
            app.recreate();fragment(app,DialogsActivity.class);
            visible(isAssignableFrom(DialogCell.class)).perform(click());fragment(app,ChatActivity.class);
            visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(name))));
            visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(incomingName))));
        }finally{
            Arrays.fill(file,(byte)0);Arrays.fill(incomingFile,(byte)0);
            if(selected!=null)context.getContentResolver().delete(selected,null,null);
            if(exported!=null)context.getContentResolver().delete(exported,null,null);
        }
    }
    private static org.hamcrest.Matcher<View> authenticatedPhotoCell(String caption){
        return org.hamcrest.Matchers.allOf(withContentDescription(containsString(caption)),new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View view){return view instanceof ChatMessageCell&&((ChatMessageCell)view).hasLoomPhotoPreview()&&!((ChatMessageCell)view).hasLoomVideoPreview();}
            @Override public void describeTo(org.hamcrest.Description description){description.appendText("Actual chat cell with bounded authenticated photo preview");}
        });
    }
    private static org.hamcrest.Matcher<View> authenticatedVideoCoverCell(String caption){
        return org.hamcrest.Matchers.allOf(withContentDescription(containsString(caption)),new org.hamcrest.TypeSafeMatcher<View>(){
            @Override protected boolean matchesSafely(View view){return view instanceof ChatMessageCell&&((ChatMessageCell)view).hasLoomVideoPreview()&&!((ChatMessageCell)view).hasLoomPhotoPreview();}
            @Override public void describeTo(org.hamcrest.Description description){description.appendText("Actual chat cell with video-only authenticated bounded cover after asynchronous render");}
        });
    }
    private static ChatApi.Event awaitPhoto(ChatApi api,ChatApi.Peer own,ChatApi.Peer sender,byte[] agreement,String address,String caption,DiscoveryVerifier.Verified n)throws Exception{
        long deadline=System.currentTimeMillis()+90000;
        do{
            for(ChatApi.Event event:api.sync(null,200).events){
                if(!"message.created".equals(event.kind)||!address.equals(event.payload.optString("senderAddress")))continue;
                String clear=api.decryptText(event,own,sender,agreement);
                try(VerifiedFileAttachment pic=VerifiedFileAttachment.parseMedia(clear,n.authority)){
                    if(pic.kind()==VerifiedFileAttachment.Kind.PHOTO&&caption.equals(pic.caption()))return event;
                }catch(SecurityException ignored){}
            }
            Thread.sleep(250);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Actual encrypted static image was not delivered");
    }
    private static ChatApi.Event awaitVideo(ChatApi api,ChatApi.Peer own,ChatApi.Peer sender,byte[] agreement,String address,String caption,DiscoveryVerifier.Verified n)throws Exception{
        long deadline=System.currentTimeMillis()+90000;do{for(ChatApi.Event event:api.sync(null,200).events){if(!"message.created".equals(event.kind)||!address.equals(event.payload.optString("senderAddress")))continue;String clear=api.decryptText(event,own,sender,agreement);try(VerifiedFileAttachment video=VerifiedFileAttachment.parseMedia(clear,n.authority)){if(video.kind()==VerifiedFileAttachment.Kind.VIDEO&&caption.equals(video.caption()))return event;}catch(SecurityException ignored){}}Thread.sleep(250);}while(System.currentTimeMillis()<deadline);throw new AssertionError("Actual encrypted regular video was not delivered");
    }
    /** Actual secure PhotoViewer dialog controls. Espresso's global idle
     * waits can outlast the five-second video; use bounded accessibility
     * observation and real touchscreen DOWN/UP, never the player or host API. */
    private static final class ActualVideoControls implements AutoCloseable {
        private final android.app.UiAutomation automation;
        private final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"Actual video UI fixture");t.setDaemon(true);return t;});
        private final String appPackage,play,pause,seek;
        private final int expectedSeconds;
        private static final java.util.regex.Pattern TIME=java.util.regex.Pattern.compile("(\\d{1,2}):([0-5]\\d) / (\\d{1,2}):([0-5]\\d)");
        private static final class Snapshot {
            Rect play,pause;int seeks,times,position=-1,duration=-1;
        }
        ActualVideoControls(Context context,int durationMillis){
            appPackage=context.getPackageName();play=context.getString(org.telegram.messenger.R.string.AccActionPlay);
            pause=context.getString(org.telegram.messenger.R.string.AccActionPause);seek=context.getString(org.telegram.messenger.R.string.LoomVideoSeek);
            expectedSeconds=durationMillis/1000;
            automation=call(()->InstrumentationRegistry.getInstrumentation().getUiAutomation());
        }
        private <T>T call(java.util.concurrent.Callable<T> action){
            java.util.concurrent.Future<T> task=worker.submit(action);try{return task.get(3,java.util.concurrent.TimeUnit.SECONDS);}
            catch(Exception unavailable){task.cancel(true);throw new AssertionError("Actual video UI operation exceeded its bound");}
        }
        private boolean same(CharSequence actual,String expected){return actual!=null&&expected.contentEquals(actual);}
        private void scan(android.view.accessibility.AccessibilityNodeInfo node,Snapshot snap,int depth,int[] count){
            if(depth>32||++count[0]>512)throw new AssertionError("Actual video accessibility tree bound exceeded");
            if(node.isVisibleToUser()&&same(node.getPackageName(),appPackage)){
                CharSequence label=node.getContentDescription();
                if(node.isEnabled()&&node.isClickable()&&(same(label,play)||same(label,pause))){
                    Rect bounds=new Rect();node.getBoundsInScreen(bounds);if(bounds.width()>8&&bounds.height()>8){
                        if(same(label,play)){if(snap.play!=null)throw new AssertionError("Ambiguous actual video play control");snap.play=bounds;}
                        else {if(snap.pause!=null)throw new AssertionError("Ambiguous actual video pause control");snap.pause=bounds;}
                    }
                }
                if(node.isEnabled()&&same(label,seek)&&"android.widget.SeekBar".contentEquals(node.getClassName()==null?"":node.getClassName()))snap.seeks++;
                if("android.widget.TextView".contentEquals(node.getClassName()==null?"":node.getClassName())&&node.getText()!=null){
                    java.util.regex.Matcher m=TIME.matcher(node.getText());
                    if(m.matches()){snap.times++;snap.position=Integer.parseInt(m.group(1))*60+Integer.parseInt(m.group(2));snap.duration=Integer.parseInt(m.group(3))*60+Integer.parseInt(m.group(4));}
                }
            }
            for(int i=0;i<node.getChildCount();i++){android.view.accessibility.AccessibilityNodeInfo child=node.getChild(i);if(child!=null)try{scan(child,snap,depth+1,count);}finally{child.recycle();}}
        }
        private Snapshot snapshot(){
            return call(()->{android.view.accessibility.AccessibilityNodeInfo root=automation.getRootInActiveWindow();if(root==null)return null;
                try{if(!same(root.getPackageName(),appPackage))return null;Snapshot snap=new Snapshot();scan(root,snap,0,new int[]{0});
                    if(snap.seeks!=1||snap.times!=1||snap.duration<1||Math.abs(snap.duration-expectedSeconds)>1||snap.position<0||snap.position>snap.duration)return null;
                    Rect bounds=new Rect();root.getBoundsInScreen(bounds);
                    if(snap.play!=null&&!bounds.contains(snap.play.centerX(),snap.play.centerY()))return null;
                    if(snap.pause!=null&&!bounds.contains(snap.pause.centerX(),snap.pause.centerY()))return null;
                    return snap;
                }finally{root.recycle();}
            });
        }
        private Snapshot await(java.util.function.Predicate<Snapshot> predicate,long timeout,String reason)throws Exception{
            long deadline=android.os.SystemClock.elapsedRealtime()+timeout;
            do{Snapshot s=snapshot();if(s!=null&&predicate.test(s))return s;Thread.sleep(50);}while(android.os.SystemClock.elapsedRealtime()<deadline);
            throw new AssertionError(reason);
        }
        private void tap(Rect bounds){
            call(()->{long t=android.os.SystemClock.uptimeMillis();android.view.MotionEvent down=android.view.MotionEvent.obtain(t,t,android.view.MotionEvent.ACTION_DOWN,bounds.exactCenterX(),bounds.exactCenterY(),0);
                down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);try{assertTrue("Actual video touch DOWN accepted",automation.injectInputEvent(down,true));}finally{down.recycle();}
                Thread.sleep(35);android.view.MotionEvent up=android.view.MotionEvent.obtain(t,android.os.SystemClock.uptimeMillis(),android.view.MotionEvent.ACTION_UP,bounds.exactCenterX(),bounds.exactCenterY(),0);
                up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);try{assertTrue("Actual video touch UP accepted",automation.injectInputEvent(up,true));}finally{up.recycle();}return Boolean.TRUE;
            });
        }
        void playAndPause(String role)throws Exception{
            Snapshot initial=await(s->s.play!=null&&s.pause==null&&s.position==0,90000,"Actual ready video viewer or initial zero position missing");
            stageEvidence("video-"+role+"-ready");
            tap(initial.play);
            Snapshot advancing=await(s->s.pause!=null&&s.play==null&&s.position>=1&&s.position<s.duration,8000,"Actual playing video did not advance before completion");
            stageEvidence("video-"+role+"-advanced");
            tap(advancing.pause);
            Snapshot paused=await(s->s.play!=null&&s.pause==null&&s.position>=1&&s.position<s.duration,3000,"Actual explicit video pause did not retain a nonterminal position");
            // Observe for longer than one rendered second, not just a transient icon.
            Thread.sleep(1100);
            Snapshot stable=await(s->s.play!=null&&s.pause==null&&s.position==paused.position&&s.duration==paused.duration,1000,"Actual paused video position was not stable");
            assertEquals(paused.position,stable.position);
            stageEvidence("video-"+role+"-paused-stable");
        }
        @Override public void close(){worker.shutdownNow();}
    }
    private static void actualVideoPlayAndPause(Context context,int durationMillis,String role)throws Exception{
        try(ActualVideoControls controls=new ActualVideoControls(context,durationMillis)){controls.playAndPause(role);}
    }
    private static void videoRoundtrip(ActivityScenario<LaunchActivity> app,DiscoveryVerifier.Verified n,AccountApi.Session remote,byte[] remoteSign,byte[] remoteAgree,ChatApi peerApi,ChatApi.Peer own,ChatApi.Peer nativePeer,String nativeAddress,String conversation)throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();byte[] fixture;
        try(java.io.InputStream in=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("loom-video-e2e.mp4");ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[4096];int r;while((r=in.read(b))!=-1)out.write(b,0,r);fixture=out.toByteArray();}
        io.loom.next.session.VideoPreparation.Info info=io.loom.next.session.VideoPreparation.validate(fixture,128,96,5500);String caption="CI authenticated video",incoming="CI incoming authentic video";Uri selected=null,exported=null;
        try(FileAttachmentApi media=new FileAttachmentApi(n,n.nodeId,remote,remoteSign)){
            selected=document(context,"loom-ci-video-"+UUID.randomUUID()+".mp4",fixture,"video/mp4");
            Intents.init();try{Intent result=new Intent().setData(selected).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);intending(hasAction(Intent.ACTION_OPEN_DOCUMENT)).respondWith(new Instrumentation.ActivityResult(Activity.RESULT_OK,result));waitFor(withContentDescription(org.telegram.messenger.R.string.AccDescrAttachButton),true).perform(click());revealAttachmentTab(org.telegram.messenger.R.string.AttachVideo).perform(click());awaitIntent(Intent.ACTION_OPEN_DOCUMENT);}finally{Intents.release();}
            // Actual original full-screen local viewer, no autoplay; explicitly play then pause and caption/send.
            actualVideoPlayAndPause(context,info.durationMillis,"outgoing");
            fill(org.telegram.messenger.R.string.AddCaption,caption);visible(withContentDescription(org.telegram.messenger.R.string.Send)).perform(click());
            ChatApi.Event event=awaitVideo(peerApi,own,nativePeer,remoteAgree,nativeAddress,caption,n);assertFalse(event.payload.toString().contains("video.mp4"));String decoded=peerApi.decryptText(event,own,nativePeer,remoteAgree);
            try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(decoded,n.authority)){assertEquals(VerifiedFileAttachment.Kind.VIDEO,descriptor.kind());assertEquals(info.width,descriptor.width());assertEquals(info.height,descriptor.height());byte[] encrypted=media.download(descriptor),clear=null;try{clear=MediaCipher.decrypt(descriptor,encrypted);assertArrayEquals(fixture,clear);io.loom.next.session.VideoPreparation.validate(clear,descriptor.width(),descriptor.height(),descriptor.durationMillis());}finally{Arrays.fill(encrypted,(byte)0);if(clear!=null)Arrays.fill(clear,(byte)0);}}
            try(MediaCipher.Sealed sealed=MediaCipher.encrypt(fixture)){byte[] ciphertext=sealed.ciphertext();try{FileAttachmentApi.Receipt receipt=media.upload(conversation,ciphertext,fixture.length);String wire=VerifiedFileAttachment.encodeVideo(incoming,"verified-video.mp4",receipt.url,n.authority,sealed,info.width,info.height,info.durationMillis);peerApi.send(peerApi.prepareText(conversation,own,nativePeer,wire,UUID.randomUUID().toString(),null));}finally{Arrays.fill(ciphertext,(byte)0);}}
            visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(incoming)))).perform(click());
            actualVideoPlayAndPause(context,info.durationMillis,"incoming");
            // Return from the real viewer to require the late authenticated cover
            // projection in the actual native chat row (not a generic photo preview).
            // Reopen that exact real row for explicit export; no fake cover injection.
            visible(withContentDescription(org.telegram.messenger.R.string.AccDescrGoBack)).perform(click());
            visible(authenticatedVideoCoverCell(incoming)).perform(click());
            exported=document(context,"loom-ci-export-video-"+UUID.randomUUID()+".mp4",new byte[0],"video/mp4");Intents.init();try{Intent result=new Intent().setData(exported).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);intending(hasAction(Intent.ACTION_CREATE_DOCUMENT)).respondWith(new Instrumentation.ActivityResult(Activity.RESULT_OK,result));visible(withContentDescription(org.telegram.messenger.R.string.Save)).perform(click());awaitIntent(Intent.ACTION_CREATE_DOCUMENT);}finally{Intents.release();}
            visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(incoming)),withContentDescription(containsString(context.getString(io.loom.next.session.core.R.string.loom_file_saved)))));byte[] written=readDocument(context,exported);try{assertArrayEquals(fixture,written);}finally{Arrays.fill(written,(byte)0);}
        }finally{if(selected!=null)context.getContentResolver().delete(selected,null,null);if(exported!=null)context.getContentResolver().delete(exported,null,null);Arrays.fill(fixture,(byte)0);}
    }
    private static void photoRoundtrip(ActivityScenario<LaunchActivity> app,DiscoveryVerifier.Verified n,
            AccountApi.Session remote,byte[] remoteSign,byte[] remoteAgree,ChatApi peerApi,ChatApi.Peer own,
            ChatApi.Peer nativePeer,String nativeAddress,String conversation)throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Bitmap synthetic=Bitmap.createBitmap(48,40,Bitmap.Config.ARGB_8888);
        synthetic.eraseColor(0x8072a4d6);
        ByteArrayOutputStream png=new ByteArrayOutputStream();assertTrue(synthetic.compress(Bitmap.CompressFormat.PNG,100,png));synthetic.recycle();
        byte[] source=png.toByteArray();Uri selected=null,exported=null;
        String caption="CI authenticated photo",incomingCaption="CI incoming verified photo";
        try(FileAttachmentApi media=new FileAttachmentApi(n,n.nodeId,remote,remoteSign)){
            selected=document(context,"loom-ci-photo-"+UUID.randomUUID()+".png",source,"image/png");
            chooseAttachment(Activity.RESULT_OK,selected,true);
            // The actual original PhotoViewer local mode must show the exact
            // normalized immutable preview before the user explicitly sends it.
            fill(org.telegram.messenger.R.string.AddCaption,caption);
            visible(withContentDescription(org.telegram.messenger.R.string.Send)).perform(click());
            ChatApi.Event event=awaitPhoto(peerApi,own,nativePeer,remoteAgree,nativeAddress,caption,n);
            String content=peerApi.decryptText(event,own,nativePeer,remoteAgree);
            try(VerifiedFileAttachment descriptor=VerifiedFileAttachment.parseMedia(content,n.authority)){
                assertEquals(VerifiedFileAttachment.Kind.PHOTO,descriptor.kind());assertEquals(48,descriptor.width());assertEquals(40,descriptor.height());
                byte[] encrypted=media.download(descriptor),clear=null;
                try{
                    clear=MediaCipher.decrypt(descriptor,encrypted);
                    Bitmap decoded=android.graphics.BitmapFactory.decodeByteArray(clear,0,clear.length);
                    assertNotNull(decoded);try{assertEquals(48,decoded.getWidth());assertEquals(40,decoded.getHeight());}finally{decoded.recycle();}
                }finally{Arrays.fill(encrypted,(byte)0);if(clear!=null)Arrays.fill(clear,(byte)0);}
            }
            try(MediaCipher.Sealed sealed=MediaCipher.encrypt(source)){
                byte[] encrypted=sealed.ciphertext();
                try{
                    FileAttachmentApi.Receipt receipt=media.upload(conversation,encrypted,source.length);
                    String incomingContent=VerifiedFileAttachment.encodePhoto(incomingCaption,receipt.url,n.authority,sealed,"image/png",48,40);
                    peerApi.send(peerApi.prepareText(conversation,own,nativePeer,incomingContent,UUID.randomUUID().toString(),null));
                }finally{Arrays.fill(encrypted,(byte)0);}
            }
            // No automatic download. Explicit tap obtains authenticated media;
            // the actual upstream cell must hold a bounded immutable preview.
            visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(incomingCaption)))).perform(click());
            visible(authenticatedPhotoCell(incomingCaption)).perform(click());
            visible(withContentDescription(org.telegram.messenger.R.string.Save));
            exported=document(context,"loom-ci-export-photo-"+UUID.randomUUID()+".png",new byte[0],"image/png");
            Intents.init();
            try{
                Intent result=new Intent().setData(exported).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                intending(hasAction(Intent.ACTION_CREATE_DOCUMENT)).respondWith(new Instrumentation.ActivityResult(Activity.RESULT_OK,result));
                visible(withContentDescription(org.telegram.messenger.R.string.Save)).perform(click());awaitIntent(Intent.ACTION_CREATE_DOCUMENT);
            }finally{Intents.release();}
            visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(incomingCaption)),
                withContentDescription(containsString(context.getString(io.loom.next.session.core.R.string.loom_file_saved)))));
            byte[] written=readDocument(context,exported);try{assertArrayEquals(source,written);}finally{Arrays.fill(written,(byte)0);}
        }finally{
            if(selected!=null)context.getContentResolver().delete(selected,null,null);
            if(exported!=null)context.getContentResolver().delete(exported,null,null);
            Arrays.fill(source,(byte)0);
        }
    }
    static void fragment(ActivityScenario<LaunchActivity> app,Class<?> expected)throws Exception{
        long deadline=System.currentTimeMillis()+90000;
        do{
            AtomicReference<Class<?>> actual=new AtomicReference<>();
            app.onActivity(a->{if(a.actionBarLayout!=null&&!a.actionBarLayout.getFragmentStack().isEmpty()){
                BaseFragment last=a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);actual.set(last.getClass());
            }});
            if(expected.equals(actual.get()))return;Thread.sleep(300);
        }while(System.currentTimeMillis()<deadline);
        throw new AssertionError("Actual upstream fragment not reached: "+expected.getSimpleName());
    }
    /** Actual same native renderer; exact approved background, four nodes,
     * alternating crossing gaps and start/settled frames, no image fixture bypass. */
    private static void assertApprovedLoomBrandGeometry(){
        android.graphics.Bitmap first=android.graphics.Bitmap.createBitmap(512,512,android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Bitmap settled=android.graphics.Bitmap.createBitmap(512,512,android.graphics.Bitmap.Config.ARGB_8888);
        try{
            org.telegram.ui.Components.LoomBrandMarkView.renderNormalized(new android.graphics.Canvas(first),0f);
            org.telegram.ui.Components.LoomBrandMarkView.renderNormalized(new android.graphics.Canvas(settled),2.4f);
            assertEquals(0,android.graphics.Color.alpha(settled.getPixel(0,0)));
            assertEquals(0xff2493dd,settled.getPixel(256,30));
            int[][] nodes={{168,356},{124,273},{388,239},{344,156}};
            for(int[] node:nodes){assertEquals(0xff2493dd,first.getPixel(node[0],node[1]));assertEquals(0xffffffff,settled.getPixel(node[0],node[1]));}
            assertEquals(0xffffffff,settled.getPixel(201,285));assertEquals(0xffffffff,settled.getPixel(311,227));
            int[][] gaps={{215,291},{326,232}};
            for(int[] gap:gaps){int pixel=settled.getPixel(gap[0],gap[1]);assertEquals(255,android.graphics.Color.alpha(pixel));assertTrue(android.graphics.Color.red(pixel)<80&&android.graphics.Color.green(pixel)<180&&android.graphics.Color.blue(pixel)>190);}
        }finally{first.recycle();settled.recycle();}
    }
    private static void stageEvidence(String stage){Bundle b=new Bundle();b.putString("LoomStage",stage);InstrumentationRegistry.getInstrumentation().sendStatus(1,b);}
    @Test public void genuineTelegramLauncherAndBidirectionalDirectText()throws Exception{
        Bundle args=InstrumentationRegistry.getArguments();String endpoint=args.getString("loomTestNode"),certificate=args.getString("loomTestCa");
        assertEquals("No production URL is allowed",ORIGIN,endpoint);assertNotNull(certificate);stageEvidence("start");
        assertTrue(BuildConfig.LOOM_NATIVE);assertEquals(0,BuildVars.APP_ID);assertEquals("",BuildVars.APP_HASH);assertEquals("",BuildVars.GOOGLE_AUTH_CLIENT_ID);assertEquals("",BuildVars.SAFETYNET_KEY);assertEquals("",BuildVars.HUAWEI_APP_ID);
        try{ConnectionsManager.getInstance(0);fail("Telegram transport must not instantiate");}catch(IllegalStateException expected){}
        Certificate cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(certificate,Base64.DEFAULT)));
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("disposable-node",cert);
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,managers.getTrustManagers(),null);
        SSLSocketFactory prior=HttpsURLConnection.getDefaultSSLSocketFactory();HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        byte[] remoteIdentity=DeviceBundle.generateSecret(),remoteSign=DeviceBundle.generateSecret(),remoteAgree=DeviceBundle.generateSecret();
        try{
            JSONObject raw=new JSONObject(NodeTransport.fetchDiscovery(ORIGIN));
            DiscoveryVerifier.Verified n=DiscoveryVerifier.verify(ORIGIN,raw.getString("endpoint"),raw.getString("protocol"),
                raw.getString("nodeId"),raw.getString("publicKey"),raw.getString("signature"));
            AccountApi account=new AccountApi(n,n.nodeId);
            String remoteName=unique("peer"),nativeName=unique("native");
            AccountIdentity remoteKey=AccountIdentity.fromEntropy(remoteIdentity);
            AccountApi.Session remote=account.register(remoteName,PEER_NAME,PASSWORD,"CI peer",remoteKey).session;
            assertNotNull(remote);
            account.publishInitialBundle(remote,DeviceBundle.create(remoteIdentity,remoteSign,remoteAgree,remote.deviceId,"CI peer",System.currentTimeMillis()),remoteSign);
            String nativeAddress="@"+nativeName+":"+n.authority;stageEvidence("disposable-peer-ready");
            try(ChatApi peerApi=new ChatApi(n,n.nodeId,remote,remoteSign);ActivityScenario<LaunchActivity> app=ActivityScenario.launch(LaunchActivity.class)){
                app.onActivity(a->{
                    assertEquals(LaunchActivity.class,a.getClass());assertNotNull(a.actionBarLayout);
                    assertEquals(org.telegram.ui.ActionBar.DrawerLayoutContainer.class,a.frameLayout.getClass());
                    // Regression: the real upstream LocaleController must initialize exactly
                    // once without recursive singleton construction or a Telegram account.
                    org.telegram.messenger.LocaleController locale=org.telegram.messenger.LocaleController.getInstance();
                    assertNotNull(locale.getSystemDefaultLocale());
                    assertSame(locale,org.telegram.messenger.LocaleController.getInstance());
                    assertFalse(org.telegram.messenger.LocaleController.getSystemLocaleStringIso639().isEmpty());
                });
                fragment(app,LoginActivity.class);stageEvidence("real-launcher-ready");
                visible(new org.hamcrest.TypeSafeMatcher<View>() {
                    @Override protected boolean matchesSafely(View view){return view instanceof org.telegram.ui.Components.LoomBrandMarkView && ((org.telegram.ui.Components.LoomBrandMarkView)view).isMotionSettled();}
                    @Override public void describeTo(org.hamcrest.Description description){description.appendText("Actual visible approved Loom brand after natural motion or reduced-motion settle");}
                });
                assertApprovedLoomBrandGeometry();
                captureScreen(app,"setup",LoginActivity.class,"setup-node-field",null,org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Components.OutlineTextContainerView.class),hasDescendant(withHint(R.string.loom_node_address))));stageEvidence("visual-setup");
                LoomLoginUiHarness admission=new LoomLoginUiHarness(app);
                admission.node(ORIGIN);admission.pressContinue();admission.trust(n.fingerprint);admission.chooseCreate();
                captureScreen(app,"account",LoginActivity.class,"account-username-field",null,org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Components.OutlineTextContainerView.class),hasDescendant(withHint(R.string.loom_username))));stageEvidence("visual-account");
                admission.credentials(nativeName,"Loom Android CI",PASSWORD);admission.submitCreate();
                // Genuine initial backup-now dialog followed by actual protected Later action.
                // No recovery words read or captured by this setup harness.
                admission.backupNow();admission.backupLater(true);
                fragment(app,DialogsActivity.class);stageEvidence("enrolled-after-later");
                // Deferred backup really was optional. Reopen through actual upstream ActionBar settings.
                assertBelowStatusBar(withContentDescription(org.telegram.messenger.R.string.AccDescrOpenMenu));
                assertBelowStatusBar(withContentDescription(org.telegram.messenger.R.string.Search));
                visible(withContentDescription(org.telegram.messenger.R.string.AccDescrOpenMenu)).perform(click());
                visible(withText(nativeAddress));
                visible(org.hamcrest.Matchers.allOf(withText(org.telegram.messenger.R.string.Settings),isDescendantOfA(isAssignableFrom(org.telegram.ui.Cells.DrawerActionCell.class)))).perform(click());
                fragment(app,SettingsActivity.class);
                visible(withText("Loom Android CI"));
                visible(withText(io.loom.next.session.core.R.string.loom_profile_edit_name)).perform(click());
                fragment(app,ChangeNameActivity.class);
                fill(org.telegram.messenger.R.string.loom_profile_display_name_label,"Loom Android CI Renamed");
                waitFor(withContentDescription(org.telegram.messenger.R.string.Done),true).perform(click());
                fragment(app,SettingsActivity.class);
                visible(withText("Loom Android CI Renamed"));
                assertEquals("Loom Android CI Renamed",peerApi.resolvePeer(nativeAddress).displayName);
                captureScreen(app,"settings",SettingsActivity.class,"settings-display-name",null,withText("Loom Android CI Renamed"));stageEvidence("visual-settings");
                // Actual recovery words stay inside the bounded protected UI harness;
                // later peer verification below still checks their independently derived identity.
                AccountIdentity expected=admission.revealAndConfirmRecovery();
                androidx.test.espresso.Espresso.pressBack();fragment(app,DialogsActivity.class);
                visible(org.hamcrest.Matchers.allOf(withContentDescription(org.telegram.messenger.R.string.NewMessageTitle),isAssignableFrom(org.telegram.ui.Components.FragmentFloatingButton.class))).perform(click());
                fragment(app,ContactsActivity.class);
                app.onActivity(a->assertTrue(hasAdapter(a.frameLayout,org.telegram.ui.Adapters.ContactsAdapter.class)));
                app.onActivity(a->{
                    final android.content.Context localeContext=org.telegram.messenger.ApplicationLoader.applicationContext;
                    assertEquals(localeContext.getString(org.telegram.messenger.R.string.LoomContactSearchHint),org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.LoomContactSearchHint));
                    final String lookupTemplate=localeContext.getString(org.telegram.messenger.R.string.LoomContactLookupTitle);
                    final java.util.Locale locale=org.telegram.messenger.LocaleController.getInstance().getCurrentLocale();
                    assertNotNull(locale);
                    assertEquals(String.format(locale,lookupTemplate,remote.address),org.telegram.messenger.LocaleController.formatString(org.telegram.messenger.R.string.LoomContactLookupTitle,remote.address));
                });
                visible(withContentDescription(org.telegram.messenger.R.string.SearchContacts)).perform(click());
                fill(org.telegram.messenger.R.string.LoomContactSearchHint,remote.address);
                final java.util.concurrent.atomic.AtomicReference<View> contactsHeader=new java.util.concurrent.atomic.AtomicReference<>();
                app.onActivity(a->{
                    BaseFragment active=a.getActionBarLayout().getLastFragment();
                    assertEquals(ContactsActivity.class,active.getClass());
                    contactsHeader.set(active.getActionBar());
                });
                ViewInteraction lookupRow=visible(org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Cells.TextCell.class),withContentDescription(InstrumentationRegistry.getInstrumentation().getTargetContext().getString(org.telegram.messenger.R.string.LoomContactLookupTitle,remote.address))));
                lookupRow.check((row,error)->{
                    if(error!=null)throw error;
                    View header=contactsHeader.get();
                    assertNotNull(header);assertTrue(header.isShown());assertTrue(row.isShown());
                    android.graphics.Rect headerBounds=new android.graphics.Rect(),rowBounds=new android.graphics.Rect();
                    assertTrue(header.getGlobalVisibleRect(headerBounds));assertTrue(row.getGlobalVisibleRect(rowBounds));
                    assertTrue("Actual Loom lookup row must lie below the genuine ActionBar, not under its glass overlay",
                            rowBounds.top>=headerBounds.bottom);
                });
                lookupRow.perform(click());
                visible(withText(containsString(remoteKey.fingerprint)));dialogPositive(R.string.loom_chat_pin_peer).perform(click());
                fragment(app,ChatActivity.class);
                app.onActivity(a->{BaseFragment f=a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                    assertEquals(ChatActivity.class,f.getClass());ChatActivity chat=(ChatActivity)f;
                    assertNotNull(chat.getLoomMessageList());
                    assertTrue(chat.getLoomMessageList().getAdapter() instanceof ChatActivity.ChatActivityAdapter);
                    assertTrue(chat.getLoomMessageList().getAdapter().hasStableIds());
                    assertEquals(ChatActivityEnterView.class,chat.getLoomComposer().getClass());});
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Components.ChatAvatarContainer.class),
                    withContentDescription(PEER_NAME+", "+remote.address))).perform(click());
                fragment(app,ProfileActivity.class);
                app.onActivity(a->{BaseFragment f=a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                    assertNotNull(((ProfileActivity)f).getLoomPeerList());});
                visible(withContentDescription(InstrumentationRegistry.getInstrumentation().getTargetContext().getString(org.telegram.messenger.R.string.LoomPeerAddress)+": "+remote.address));
                visible(withContentDescription(InstrumentationRegistry.getInstrumentation().getTargetContext().getString(org.telegram.messenger.R.string.LoomPeerPinnedFingerprint)+": "+remoteKey.fingerprint));
                visible(withContentDescription(org.telegram.messenger.R.string.SendMessage)).perform(click());fragment(app,ChatActivity.class);
                // Reuse the same outgoing real Direct-v1 message: the Unicode is inserted by
                // the actual original EmojiView cell at the actual Android draft selection.
                String paddedBefore="  "+OUTGOING_PREFIX+OUTGOING_SUFFIX+"  ", paddedAfter="  "+OUTGOING+"  ";
                int insertionIndex=2+OUTGOING_PREFIX.length();
                waitFor(org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(org.telegram.ui.Components.ChatActivityEnterView.class))),true).perform(replaceText(paddedBefore),closeSoftKeyboard());
                app.onActivity(a->{ChatActivity current=(ChatActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);assertTrue(current.isLoomSendReady());ChatActivityEnterView composer=current.getLoomComposer();assertEquals(paddedBefore,composer.getLoomDraft());composer.getEditField().setSelection(insertionIndex);});
                waitFor(withContentDescription(org.telegram.messenger.R.string.AccDescrEmojiButton),true).perform(click());
                app.onActivity(a->{ChatActivity current=(ChatActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);ChatActivityEnterView composer=current.getLoomComposer();assertTrue(composer.hasLoomEmojiPicker());assertEquals(org.telegram.ui.Components.EmojiView.class,composer.getLoomEmojiPicker().getClass());assertTrue(composer.getLoomEmojiPicker().isLoomUnicodeOnly());assertNotNull(composer.getLoomEmojiPicker().getLoomEmojiGrid());assertEquals(insertionIndex,composer.getEditField().getSelectionStart());});
                // The original bundled artwork, not a blank placeholder, must finish decoding.
                org.hamcrest.Matcher<View> originalEmoji=org.hamcrest.Matchers.allOf(withContentDescription(PICKED_EMOJI),new org.hamcrest.TypeSafeMatcher<View>(){
                    @Override protected boolean matchesSafely(View view){if(!(view instanceof org.telegram.ui.Components.EmojiView.ImageViewEmoji))return false;android.graphics.drawable.Drawable drawable=((org.telegram.ui.Components.EmojiView.ImageViewEmoji)view).getDrawable();return drawable instanceof org.telegram.messenger.Emoji.EmojiDrawable&&((org.telegram.messenger.Emoji.EmojiDrawable)drawable).isLoaded();}
                    @Override public void describeTo(org.hamcrest.Description description){description.appendText("Actual original bundled Unicode emoji artwork loaded");}
                });
                ViewInteraction realEmojiCell=waitFor(org.hamcrest.Matchers.allOf(originalEmoji,isDisplayed()),true);
                final java.util.concurrent.atomic.AtomicReference<View> observedEmojiCell=new java.util.concurrent.atomic.AtomicReference<>();
                final java.util.concurrent.atomic.AtomicInteger emojiDown=new java.util.concurrent.atomic.AtomicInteger(),emojiUp=new java.util.concurrent.atomic.AtomicInteger(),emojiCancel=new java.util.concurrent.atomic.AtomicInteger();
                final Bundle emojiTouchEvidence=new Bundle();
                emojiTouchEvidence.putString("LoomStage","emoji-touch-observed");
                realEmojiCell.check((cell,error)->{
                    if(error!=null)throw error;
                    assertTrue("Actual original emoji cell owns its accessible tap",cell.isClickable());
                    assertTrue(cell.getParent() instanceof org.telegram.ui.Components.RecyclerListView);
                    View grid=(View)cell.getParent();
                    assertTrue(grid.getParent() instanceof org.telegram.ui.Components.EmojiView);
                    org.telegram.ui.Components.EmojiView picker=(org.telegram.ui.Components.EmojiView)grid.getParent();
                    assertTrue(picker.isLoomUnicodeOnly());assertTrue(picker.isShown());
                    android.graphics.Rect glyphBounds=new android.graphics.Rect(),gridBounds=new android.graphics.Rect(),pickerBounds=new android.graphics.Rect();
                    assertTrue(cell.getGlobalVisibleRect(glyphBounds));
                    assertTrue(grid.getGlobalVisibleRect(gridBounds));
                    assertTrue(picker.getGlobalVisibleRect(pickerBounds));
                    assertTrue("Actual glyph visible center must be inside original grid and picker",
                            gridBounds.contains(glyphBounds.centerX(),glyphBounds.centerY())
                            && pickerBounds.contains(glyphBounds.centerX(),glyphBounds.centerY()));
                    emojiTouchEvidence.putInt("LoomEmojiCellWidth",glyphBounds.width());
                    emojiTouchEvidence.putInt("LoomEmojiCellHeight",glyphBounds.height());
                    emojiTouchEvidence.putInt("LoomEmojiGridHeight",gridBounds.height());
                    emojiTouchEvidence.putInt("LoomEmojiPickerHeight",pickerBounds.height());
                    observedEmojiCell.set(cell);
                    // Non-consuming observation of the genuine real child dispatch only.
                    cell.setOnTouchListener((v,event)->{
                        switch(event.getActionMasked()){
                            case android.view.MotionEvent.ACTION_DOWN:emojiDown.incrementAndGet();break;
                            case android.view.MotionEvent.ACTION_UP:emojiUp.incrementAndGet();break;
                            case android.view.MotionEvent.ACTION_CANCEL:emojiCancel.incrementAndGet();break;
                        }
                        return false;
                    });
                });
                try{
                    realEmojiCell.perform(click());
                }finally{
                    app.onActivity(a->{View observed=observedEmojiCell.getAndSet(null);if(observed!=null)observed.setOnTouchListener(null);});
                    emojiTouchEvidence.putInt("LoomEmojiTouchDown",emojiDown.get());
                    emojiTouchEvidence.putInt("LoomEmojiTouchUp",emojiUp.get());
                    emojiTouchEvidence.putInt("LoomEmojiTouchCancel",emojiCancel.get());
                    InstrumentationRegistry.getInstrumentation().sendStatus(1,emojiTouchEvidence);
                }
                assertTrue("Genuine real child received touch DOWN and UP",emojiDown.get()>0&&emojiUp.get()>0);
                // Only the genuine loaded cell tap may insert. Allow a bounded UI
                // dispatch interval; still require the exact untrimmed draft and cursor.
                final long emojiSelectionDeadline=android.os.SystemClock.elapsedRealtime()+5000L;
                final java.util.concurrent.atomic.AtomicBoolean observedEmojiSelection=new java.util.concurrent.atomic.AtomicBoolean(false);
                do {
                    app.onActivity(a->{
                        ChatActivity current=(ChatActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                        ChatActivityEnterView composer=current.getLoomComposer();
                        observedEmojiSelection.set(paddedAfter.equals(composer.getLoomDraft())
                                && composer.getEditField().getSelectionStart()==insertionIndex+PICKED_EMOJI.length()
                                && composer.getEditField().getSelectionEnd()==insertionIndex+PICKED_EMOJI.length()
                                && composer.hasLoomEmojiPicker());
                    });
                    if(!observedEmojiSelection.get())Thread.sleep(100);
                }while(!observedEmojiSelection.get()&&android.os.SystemClock.elapsedRealtime()<emojiSelectionDeadline);
                app.onActivity(a->{ChatActivity current=(ChatActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);ChatActivityEnterView composer=current.getLoomComposer();assertEquals(paddedAfter,composer.getLoomDraft());assertEquals(insertionIndex+PICKED_EMOJI.length(),composer.getEditField().getSelectionStart());assertEquals(insertionIndex+PICKED_EMOJI.length(),composer.getEditField().getSelectionEnd());assertTrue(composer.hasLoomEmojiPicker());});
                // System Back consumes the picker before the chat route, without losing the draft.
                androidx.test.espresso.Espresso.pressBack();fragment(app,ChatActivity.class);
                app.onActivity(a->{ChatActivity current=(ChatActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);assertFalse(current.getLoomComposer().hasLoomEmojiPicker());assertEquals(paddedAfter,current.getLoomComposer().getLoomDraft());});
                // The original keyboard glyph returns to the actual focused editable field, preserving selection/draft.
                waitFor(withContentDescription(org.telegram.messenger.R.string.AccDescrEmojiButton),true).perform(click());
                waitFor(withContentDescription(org.telegram.messenger.R.string.LoomEmojiShowKeyboard),true).perform(click());
                app.onActivity(a->{ChatActivity current=(ChatActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);ChatActivityEnterView composer=current.getLoomComposer();assertFalse(composer.hasLoomEmojiPicker());assertTrue(composer.getEditField().hasFocus());assertTrue(composer.getEditField().getShowSoftInputOnFocus());assertEquals(paddedAfter,composer.getLoomDraft());assertEquals(insertionIndex+PICKED_EMOJI.length(),composer.getEditField().getSelectionStart());});
                waitFor(org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(org.telegram.ui.Components.ChatActivityEnterView.class))),true).perform(closeSoftKeyboard());
                waitFor(withContentDescription(org.telegram.messenger.R.string.Send),true).perform(click());
                ChatApi.Event incoming=awaitIncoming(peerApi,nativeAddress);
                ChatApi.Peer nativePeer=peerApi.resolvePeer(nativeAddress),own=peerApi.resolvePeer(remote.address);nativePeer.requirePin(expected.identityId,expected.publicKey);
                assertEquals(OUTGOING,peerApi.decryptText(incoming,own,nativePeer,remoteAgree));
                String cid=incoming.payload.getString("clientId"),conversation=incoming.payload.getString("conversationId");
                peerApi.ackReceived(Collections.singletonList(cid));peerApi.markRead(conversation,incoming.payload.getLong("serverOrder"));
                String incomingClientId=UUID.randomUUID().toString();
                ChatApi.SendReceipt incomingReceipt=peerApi.send(peerApi.prepareText(conversation,own,nativePeer,INCOMING,incomingClientId,null));
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(startsWith(INCOMING))));
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(startsWith(OUTGOING))));
                // Genuine upstream cell context popup and reply panel, backed by an
                // authenticated same-conversation server target, not a local draft.
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(startsWith(INCOMING)))).perform(longClick());
                visible(withText(org.telegram.messenger.R.string.Reply)).perform(click());
                visible(withContentDescription(org.telegram.messenger.R.string.AccDescrCancelReply));
                String replyText="پاسخ واقعی از تلگرام لوم 🌿";
                waitFor(org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Components.EditTextCaption.class),isDescendantOfA(isAssignableFrom(ChatActivityEnterView.class))),true).perform(replaceText(replyText),closeSoftKeyboard());
                waitFor(withContentDescription(org.telegram.messenger.R.string.Send),true).perform(click());
                ChatApi.Event nativeReply=awaitAnotherIncoming(peerApi,nativeAddress,incoming.payload.getLong("serverOrder"));
                assertEquals("rmsg_"+incomingReceipt.messageId.substring("msg_".length()),nativeReply.payload.getString("replyToMessageId"));
                String replyDocument=peerApi.decryptText(nativeReply,own,nativePeer,remoteAgree);
                assertTrue(replyDocument.startsWith(io.loom.next.session.LoomContentProjection.PREFIX));
                JSONObject replyJson=new JSONObject(replyDocument.substring(io.loom.next.session.LoomContentProjection.PREFIX.length()));
                assertEquals(replyText,replyJson.getString("text"));
                assertEquals(incomingClientId,replyJson.getJSONObject("reply").getString("clientId"));
                String replyBack="پاسخ برگشتی واقعی 🌙";
                String replyBackDocument=io.loom.next.session.LoomContentProjection.encodeReply(replyBack,nativeReply.payload.getString("clientId"),replyText,nativeAddress);
                peerApi.send(peerApi.prepareText(conversation,own,nativePeer,replyBackDocument,UUID.randomUUID().toString(),nativeReply.payload.getString("id")));
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(containsString(replyBack)),withContentDescription(containsString(replyText))));
                stageEvidence("file-start");fileRoundtrip(app,n,remote,remoteSign,remoteAgree,peerApi,own,nativePeer,nativeAddress,conversation,nativeReply.payload.getLong("serverOrder"));stageEvidence("file-end");
                stageEvidence("photo-start");photoRoundtrip(app,n,remote,remoteSign,remoteAgree,peerApi,own,nativePeer,nativeAddress,conversation);stageEvidence("photo-end");
                stageEvidence("voice-start");LoomVoiceEndToEnd.run(app,n,remote,remoteSign,remoteAgree,peerApi,own,nativePeer,nativeAddress,conversation);stageEvidence("voice-end");
                stageEvidence("music-start");LoomMusicEndToEnd.run(app,n,remote,remoteSign,remoteAgree,peerApi,own,nativePeer,nativeAddress,conversation);stageEvidence("music-end");
                stageEvidence("video-start");videoRoundtrip(app,n,remote,remoteSign,remoteAgree,peerApi,own,nativePeer,nativeAddress,conversation);stageEvidence("video-end");
                // Exercise real upstream grouping/date row, stable IDs and original page-down control
                // with genuine Node messages (no fixture-only rows in the UI).
                for(int index=0;index<10;index++)peerApi.send(peerApi.prepareText(conversation,own,nativePeer,"CI scroll message "+index,UUID.randomUUID().toString(),null));
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(startsWith("CI scroll message 9"))));
                app.onActivity(a->{ChatActivity current=(ChatActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                    androidx.recyclerview.widget.RecyclerView.Adapter adapter=current.getLoomMessageList().getAdapter();
                    assertTrue(adapter instanceof ChatActivity.ChatActivityAdapter);assertTrue(adapter.hasStableIds());
                    assertEquals(1,adapter.getItemViewType(0));java.util.HashSet<Long> ids=new java.util.HashSet<>();
                    for(int pos=0;pos<adapter.getItemCount();pos++)assertTrue(ids.add(adapter.getItemId(pos)));
                    current.getLoomMessageList().scrollToPosition(0);
                });
                visible(withContentDescription(org.telegram.messenger.R.string.AccDescrPageDown)).perform(click());
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(startsWith("CI scroll message 9"))));
                app.recreate();fragment(app,DialogsActivity.class);
                visible(isAssignableFrom(DialogCell.class));
                app.onActivity(a->assertTrue(hasAdapter(a.frameLayout,org.telegram.ui.Adapters.DialogsAdapter.class)));
                assertBelowStatusBar(withContentDescription(org.telegram.messenger.R.string.Search));
                captureScreen(app,"dialogs",DialogsActivity.class,"dialogs-title",InstrumentationRegistry.getInstrumentation().getTargetContext().getString(R.string.loom_welcome),null);stageEvidence("visual-dialogs");
                visible(org.hamcrest.Matchers.allOf(withContentDescription(org.telegram.messenger.R.string.NewMessageTitle),isAssignableFrom(org.telegram.ui.Components.FragmentFloatingButton.class))).perform(click());
                fragment(app,ContactsActivity.class);
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Cells.UserCell.class),withContentDescription(PEER_NAME+", "+remote.address)));
                captureScreen(app,"contacts",ContactsActivity.class,"contacts-title",org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.NewMessageTitle),null);stageEvidence("visual-contacts");
                androidx.test.espresso.Espresso.pressBack();fragment(app,DialogsActivity.class);
                visible(withContentDescription(org.telegram.messenger.R.string.AccDescrOpenMenu)).perform(click());
                visible(org.hamcrest.Matchers.allOf(withText(org.telegram.messenger.R.string.Settings),isDescendantOfA(isAssignableFrom(org.telegram.ui.Cells.DrawerActionCell.class))));
                visible(withText(nativeAddress));
                captureScreen(app,"drawer",DialogsActivity.class,"drawer-address",null,org.hamcrest.Matchers.allOf(withText(nativeAddress),isDescendantOfA(isAssignableFrom(org.telegram.ui.Cells.DrawerProfileCell.class))));stageEvidence("visual-drawer");
                androidx.test.espresso.Espresso.pressBack();
                visible(isAssignableFrom(DialogCell.class)).perform(click());fragment(app,ChatActivity.class);
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(startsWith("CI scroll message 9"))));
                app.onActivity(a->{ChatActivity current=(ChatActivity)a.actionBarLayout.getFragmentStack().get(a.actionBarLayout.getFragmentStack().size()-1);
                    current.getLoomMessageList().scrollToPosition(0);});
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(startsWith(INCOMING))));
                visible(org.hamcrest.Matchers.allOf(isAssignableFrom(ChatMessageCell.class),withContentDescription(startsWith(OUTGOING))));
                captureScreen(app,"chat",ChatActivity.class,"chat-title",null,org.hamcrest.Matchers.allOf(upstreamTitle(PEER_NAME),isDescendantOfA(org.hamcrest.Matchers.allOf(isAssignableFrom(org.telegram.ui.Components.ChatAvatarContainer.class),withContentDescription(PEER_NAME+", "+remote.address)))));stageEvidence("visual-chat");
                assertEquals(nativePeer.requireDevice(nativePeer.devices.get(0).deviceId).fingerprint,
                    peerApi.resolvePeer(nativeAddress).requireDevice(nativePeer.devices.get(0).deviceId).fingerprint);
                Bundle markers=new Bundle();
                for(String marker:new String[]{"LoomGateLaunchActivity","LoomGateDialogsActivity","LoomGateChatActivity","LoomGateNoTelegramCredentials","LoomGateEncryptedRoundtrip","LoomGateRestart","LoomGateFileAttachmentRoundtrip","LoomGateRecoveryLater","LoomGateVisualLayout","LoomGateOwnProfileUpdate","LoomGateAuthenticatedReply","LoomGateContactsAdapter","LoomGateLoginActivity","LoomGatePeerProfile","LoomGateChatFidelity","LoomGateAuthenticatedPhotoRoundtrip","LoomGateAuthenticatedVoiceRoundtrip","LoomGateAuthenticatedMusicRoundtrip","LoomGateAuthenticatedVideoRoundtrip","LoomGateOriginalEmojiPicker"})markers.putString(marker,"pass");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,markers);
            }
        }finally{HttpsURLConnection.setDefaultSSLSocketFactory(prior);Arrays.fill(remoteIdentity,(byte)0);Arrays.fill(remoteSign,(byte)0);Arrays.fill(remoteAgree,(byte)0);}
    }
}
