package io.loom.next.session;
import java.io.*;
import java.util.ArrayList;
import org.junit.Test;
import static org.junit.Assert.*;

public class VoicePreparationBoundsTest {
    @Test public void actualPeaksCompressedToBoundedNormalizedWaveform(){
        assertEquals(0,VoicePreparation.normalizedAmplitude(0),0);assertEquals(1,VoicePreparation.normalizedAmplitude(32767),0);
        assertTrue(VoicePreparation.normalizedAmplitude(100)<VoicePreparation.normalizedAmplitude(1000));
        ArrayList<Double> samples=new ArrayList<>();for(int i=0;i<1000;i++)samples.add(i==993?1.0:0.0);
        double[] peaks=VoicePreparation.waveform(samples);assertEquals(64,peaks.length);assertEquals(1,peaks[63],0);assertEquals(0,peaks[0],0);
        assertEquals(0,VoicePreparation.waveform(new ArrayList<>()).length);
    }
    @Test public void rejectsTruncatedAndOversizeContainer()throws Exception{
        for(byte[] malformed:new byte[][]{new byte[24],new byte[VoicePreparation.MAX_BYTES+1],new byte[]{0,0,0,20,'f','t','y','p'}}){
            try{VoicePreparation.checkContainer(malformed);fail();}catch(IOException expected){}
        }
        byte[] boxOverflow=new byte[32];boxOverflow[3]=16;boxOverflow[4]='f';boxOverflow[5]='t';boxOverflow[6]='y';boxOverflow[7]='p';boxOverflow[16]=(byte)255;
        try{VoicePreparation.checkContainer(boxOverflow);fail();}catch(IOException expected){}
    }
}
