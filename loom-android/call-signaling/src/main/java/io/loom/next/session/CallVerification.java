package io.loom.next.session;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Original Loom human-comparable short call verification code. This is a
 * user comparison, not a certificate exchange or automatic peer authentication.
 * Do not show a code before actual negotiated WebRTC local/remote SDP. */
public final class CallVerification {
    private static final String[] EMOJI={"🐢","🦊","🐙","🦉","🐝","🦋","🐳","🐋","🦈","🐬","🦩","🦔","🌵","🌲","🍁","🌻","🍀","🍄","⚡","🔥","🌙","💫","🎈","🎲","🎧","🎸","🥁","🎺","⛵","🚀","🧭","💎"};
    private static final Pattern FINGERPRINT=Pattern.compile("(?m)^a=fingerprint:(sha-256|sha-384|sha-512)[ \\t]+([0-9A-Fa-f:]+)[ \\t]*\\r?$");
    public final String digits;
    public final List<String> emoji;
    private CallVerification(String digits,List<String> emoji){this.digits=digits;this.emoji=Collections.unmodifiableList(emoji);}
    private static CallVerification derive(byte[] transcript){
        byte[] digest;
        try{digest=MessageDigest.getInstance("SHA-256").digest(transcript);}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        int value=((digest[0]&255)<<16)|((digest[1]&255)<<8)|(digest[2]&255);
        return new CallVerification(String.format(Locale.ROOT,"%04d",value%10000),Arrays.asList(EMOJI[digest[3]&31],EMOJI[digest[4]&31],EMOJI[digest[5]&31]));
    }
    /** The original code sorts label and two certificate fingerprints.
     * Reject inconsistent or malformed SDP instead of displaying false assurance. */
    public static CallVerification fromDtlsFingerprints(String localSdp,String remoteSdp){
        String local=dtls(localSdp),remote=dtls(remoteSdp);if(local==null||remote==null)return null;
        List<String> lines=new ArrayList<>(Arrays.asList("Loom-CallVerify-v1",local,remote));Collections.sort(lines);
        return derive((lines.get(0)+"\n"+lines.get(1)+"\n"+lines.get(2)).getBytes(StandardCharsets.UTF_8));
    }
    /** Group media key must be the actual native MLS exporter for the pinned
     * group epoch and room UUID, never a server/session secret or typed string. */
    public static CallVerification fromGroupCallKey(String callId,byte[] key){
        if(callId==null||!callId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")||key==null||key.length!=32)
            throw new IllegalArgumentException("Invalid MLS call verification material");
        byte[] prefix=("Loom-GroupCallVerify-v1:"+callId+"\n").getBytes(StandardCharsets.UTF_8),input=Arrays.copyOf(prefix,prefix.length+32);
        System.arraycopy(key,0,input,prefix.length,32);try{return derive(input);}finally{Arrays.fill(input,(byte)0);}
    }
    private static String dtls(String sdp){
        if(!DirectCallSignalApi.validSdp(sdp))return null;
        Matcher m=FINGERPRINT.matcher(sdp);String first=null;
        while(m.find()){
            int length="sha-256".equals(m.group(1))?32:"sha-384".equals(m.group(1))?48:64;
            String value=m.group(2);if(!value.matches("(?:[0-9A-Fa-f]{2}:){"+(length-1)+"}[0-9A-Fa-f]{2}"))return null;
            String code=value.replace(":","").toUpperCase(Locale.ROOT);
            if(first!=null&&!first.equals(code))return null;
            first=code;
        }
        return first;
    }
}
