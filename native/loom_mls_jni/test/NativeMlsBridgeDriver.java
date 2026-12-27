// Host-only binary-framed JNI driver, never part of the production APK.
package io.loom.next.mls;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.util.Arrays;

public final class NativeMlsBridgeDriver {
    public static void main(String[] args)throws Exception{
        if(args.length!=0)throw new IllegalArgumentException("No arguments");
        // Exercise Java boundary without loading native library or allocating huge buffers.
        try {NativeMlsBridge.request(null);throw new AssertionError("Null accepted");}
        catch(IllegalArgumentException expected){}
        try {NativeMlsBridge.request(new byte[0]);throw new AssertionError("Empty accepted");}
        catch(IllegalArgumentException expected){}
        try {NativeMlsBridge.request(new byte[NativeMlsBridge.MAX_WIRE_BYTES+1]);throw new AssertionError("Oversize accepted");}
        catch(IllegalArgumentException expected){}
        DataInputStream in=new DataInputStream(System.in);
        DataOutputStream out=new DataOutputStream(System.out);
        for(;;){
            int length;
            try{length=in.readInt();}catch(EOFException end){break;}
            if(length<1||length>NativeMlsBridge.MAX_WIRE_BYTES)throw new IllegalArgumentException("Invalid fixture size");
            byte[] request=new byte[length],response=null;
            try{
                in.readFully(request);
                response=NativeMlsBridge.request(request);
                out.writeInt(response.length);out.write(response);out.flush();
            }finally{
                Arrays.fill(request,(byte)0);
                if(response!=null)Arrays.fill(response,(byte)0);
            }
        }
    }
}
