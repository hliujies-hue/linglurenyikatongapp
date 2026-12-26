package com.lingluren.yikatong.terminal;

import java.util.Arrays;

/**
 * Short-lived comparison of adjacent live, unrecognized frames. The counter is
 * only a local denial debounce key. It is neither a user ID nor sent to storage.
 */
final class TerminalUnknownFrames {
    interface Compare { float score(byte[] a,byte[] b); }
    private byte[] previous;
    private long sequence,lastAt=-1;
    private final Compare compare;
    TerminalUnknownFrames(Compare compare){this.compare=compare;}

    long observe(byte[] probe,float threshold,long now){
        byte[] old;
        synchronized(this){
            if(now-lastAt>=1500)clear();
            old=previous;
            previous=null;
        }
        boolean changed=sequence==0;
        try{
            if(old!=null){
                float score=compare.score(old,probe);
                changed=!Float.isNaN(score)&&score>=0&&score<threshold;
            }
        }catch(RuntimeException unavailable){
            // Comparison failure must never allow admission or multiply denials.
        }finally{
            if(old!=null)Arrays.fill(old,(byte)0);
        }
        synchronized(this){
            if(changed)sequence++;
            previous=probe.clone();
            lastAt=now;
            return sequence;
        }
    }
    synchronized void clear(){
        if(previous!=null)Arrays.fill(previous,(byte)0);
        previous=null;lastAt=-1;
    }
}
