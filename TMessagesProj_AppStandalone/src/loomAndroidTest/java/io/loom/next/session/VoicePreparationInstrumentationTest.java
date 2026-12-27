package io.loom.next.session;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.app.Activity;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.util.Arrays;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class VoicePreparationInstrumentationTest {
    @Test public void actualAacTrackAndBoundedMemoryPlayback()throws Exception{
        byte[] bytes;
        try(InputStream input=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("loom-voice-test.m4a");ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] block=new byte[4096];int n;while((n=input.read(block))!=-1)out.write(block,0,n);bytes=out.toByteArray();
        }
        assertTrue(VoicePreparation.validateAuthenticated(bytes,1200)>=1100);
        MediaDataSource source=VoicePreparation.authenticatedSource(bytes,1200);
        byte original=bytes[0];Arrays.fill(bytes,(byte)0);byte[] first=new byte[1];assertEquals(1,source.readAt(0,first,0,1));assertEquals(original,first[0]);
        MediaPlayer player=new MediaPlayer();try{player.setDataSource(source);player.prepare();assertTrue(player.getDuration()>=1100);}
        finally{player.release();source.close();}
        try{source.readAt(0,first,0,1);fail();}catch(IOException expected){}
    }
    // Actual emulator microphone capture, not a byte fixture or a fake backend.
    // Require RECORD_AUDIO in the genuine Loom variant and API 28+ CI device.
    @Test public void realMicrophoneCaptureAndCancelLeavesNoPlaintextFile()throws Exception{
        Context app=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(Build.VERSION.SDK_INT>=28);
        InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(app.getPackageName(),Manifest.permission.RECORD_AUDIO);
        // The real launcher must be resumed: modern Android prohibits a
        // background UID from acquiring microphone input even with permission.
        Intent launch=new Intent().setClassName(app.getPackageName(),"org.telegram.ui.LaunchActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity foreground=InstrumentationRegistry.getInstrumentation().startActivitySync(launch);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        File dir=new File(app.getNoBackupFilesDir(),"loom-voice-capture-v1");
        try {
        try(VoicePreparation.Recorder recorder=new VoicePreparation.Recorder(app)){
            recorder.start();assertTrue(recorder.isRecording());assertNotNull(dir.list());assertEquals(0,dir.list().length);
            SystemClock.sleep(1600);
            try(VoicePreparation.Prepared prepared=recorder.stop()){
                assertTrue(prepared.durationMillis()>=VoicePreparation.MIN_MS);assertTrue(prepared.durationMillis()<=VoicePreparation.MAX_MS);
                assertTrue(prepared.waveform().length>0);assertTrue(prepared.waveform().length<=64);
                for(double sample:prepared.waveform())assertTrue(Double.isFinite(sample)&&sample>=0&&sample<=1);
                byte[] bytes=prepared.copyBytes();try{assertEquals(prepared.durationMillis(),VoicePreparation.validateAuthenticated(bytes,prepared.durationMillis()));}finally{Arrays.fill(bytes,(byte)0);}
            }
        }
        try(VoicePreparation.Recorder canceled=new VoicePreparation.Recorder(app)){canceled.start();canceled.cancel();assertFalse(canceled.isRecording());try{canceled.stop();fail();}catch(IOException expected){}}
        assertEquals(0,dir.list().length);
        }finally{InstrumentationRegistry.getInstrumentation().runOnMainSync(foreground::finish);}
    }
}
