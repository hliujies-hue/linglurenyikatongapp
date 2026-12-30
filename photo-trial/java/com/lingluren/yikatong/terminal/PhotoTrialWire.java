package com.lingluren.yikatong.terminal;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** One USB stream, one in-flight portrait. The reply can only hold a result code. */
final class PhotoTrialWire {
    static final int MAGIC=0x594b5431;
    static final int LIMIT=300*1024;
    static final int PASS=0, NO_FACE=1, MANY=2, POSE=3, BLUR=4, LIGHT=5, OCCLUDED=6, FILE=7, ENGINE=8;
    interface Checker { int check(byte[] jpeg) throws Exception; }
    interface Events { void connected(); void checked(int status, int millis); }
    private PhotoTrialWire(){}

    static void serve(DataInputStream in, DataOutputStream out, int pin, Checker checker, Events events) throws IOException {
        if(pin<10000000 || pin>99999999) throw new IOException("Invalid trial code");
        out.writeInt(MAGIC); out.writeInt(pin); out.flush();
        boolean ready=false;
        while(!Thread.currentThread().isInterrupted()){
            int seq=in.readInt(), size=in.readInt();
            if(seq==0 && size==0) {
                out.writeInt(0);out.writeInt(0);out.writeInt(0);out.flush();
                if(!ready){ready=true;events.connected();}
                continue;
            }
            if(!ready || seq<=0 || size<4 || size>LIMIT) throw new IOException("Invalid trial packet");
            byte[] image=new byte[size];
            int result=ENGINE;
            int elapsed;
            try {
                in.readFully(image);
                long start=System.nanoTime();
                if((image[0]&255)!=255 || (image[1]&255)!=216)result=FILE;
                else {
                    try { result=checker.check(image); }
                    catch(Exception|LinkageError failure){result=ENGINE;}
                }
                elapsed=(int)Math.min(60000,(System.nanoTime()-start)/1000000);
            }finally{Arrays.fill(image,(byte)0);}
            if(result<0 || result>ENGINE)result=ENGINE;
            out.writeInt(seq);out.writeInt(result);out.writeInt(elapsed);out.flush();
            events.checked(result, elapsed);
            if(result==ENGINE)throw new IOException("Trial engine unavailable");
        }
    }
}
