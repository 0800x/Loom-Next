package io.loom.next.auth;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** BIP39 256-bit entropy encoding for Loom Identity v1, NOT PBKDF2 wallet seed.
 * Recovery phrases contain secret identity material. Never log or send to a node.
 */
public final class RecoveryPhrase {
    private static final List<String> WORDS=load();
    private RecoveryPhrase(){}
    private static List<String> load(){
        ArrayList<String> words=new ArrayList<>(2048);
        try(InputStream in=RecoveryPhrase.class.getResourceAsStream("bip39-english.txt")){
            if(in==null)throw new IllegalStateException("Missing recovery word list");
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(in,StandardCharsets.UTF_8))){
                String line;while((line=reader.readLine())!=null)words.add(line);
            }
        }catch(IOException e){throw new IllegalStateException("Recovery word list unavailable",e);}
        if(words.size()!=2048)throw new IllegalStateException("Invalid recovery word list");
        for(int i=1;i<words.size();i++)if(words.get(i-1).compareTo(words.get(i))>=0)throw new IllegalStateException("Invalid recovery word list ordering");
        return Collections.unmodifiableList(words);
    }
    private static byte checksum(byte[] entropy){
        try{return MessageDigest.getInstance("SHA-256").digest(entropy)[0];}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public static List<String> encode(byte[] entropy){
        if(entropy==null || entropy.length!=32)throw new IllegalArgumentException("Expected 32-byte recovery entropy");
        byte[] bits=Arrays.copyOf(entropy,33);bits[32]=checksum(entropy);
        try{
            List<String> words=new ArrayList<>(24);
            for(int i=0;i<24;i++){
                int index=0;
                for(int j=0;j<11;j++){int bit=i*11+j;index=(index<<1)|((bits[bit/8]>>>(7-bit%8))&1);}
                words.add(WORDS.get(index));
            }
            return Collections.unmodifiableList(words);
        }finally{Arrays.fill(bits,(byte)0);}
    }
    public static byte[] decode(String phrase){
        if(phrase==null || phrase.length()>512)throw new IllegalArgumentException("Invalid recovery phrase");
        String[] words=phrase.trim().toLowerCase(Locale.ROOT).split("\\s+");
        if(words.length!=24)throw new IllegalArgumentException("Expected 24 recovery words");
        byte[] bits=new byte[33];
        try{
            for(int i=0;i<words.length;i++){
                int index=Collections.binarySearch(WORDS,words[i]);
                if(index<0)throw new IllegalArgumentException("Invalid recovery word");
                for(int j=0;j<11;j++){int bit=i*11+j;bits[bit/8]|=(byte)(((index>>>(10-j))&1)<<(7-bit%8));}
            }
            byte[] entropy=Arrays.copyOf(bits,32);
            if(checksum(entropy)!=bits[32]){Arrays.fill(entropy,(byte)0);throw new IllegalArgumentException("Recovery phrase checksum mismatch");}
            return entropy;
        }finally{Arrays.fill(bits,(byte)0);Arrays.fill(words,null);}
    }
}
