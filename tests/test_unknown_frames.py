"""Exercise the real continuous gate with synthetic, non-biometric frame keys."""
from pathlib import Path
import subprocess
import tempfile

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
harness = r"""
package com.lingluren.yikatong.terminal;
import java.util.Arrays;
public class FrameKeys {
    static void check(boolean b){if(!b)throw new AssertionError();}
    static byte[] previous;
    static int compareCount;
    public static void main(String[] args)throws Exception{
        TerminalUnknownFrames frames = new TerminalUnknownFrames((a,b)->{
            previous=a;compareCount++;return a[0]==b[0]?95:10;
        });
        TerminalAttemptGate gate=new TerminalAttemptGate();
        int denials=0;
        byte[] erased=new byte[512],probe=new byte[512];
        long t=100;
        for(int visitor=0;visitor<10000;visitor++){
            for(int i=0;i<20;i++){
                probe[0]=(byte)(1+visitor%7);
                long token=frames.observe(probe,80,t);
                check(token>0);
                if(previous!=null)check(Arrays.equals(previous,erased));
                Arrays.fill(probe,(byte)0);
                boolean emit=gate.decision(0,"NO_MATCH",t,token);
                check(emit==(i==2));
                if(emit){denials++;gate.presented(false);}
                check(!gate.claimRepeat());
                t+=100;
            }
        }
        check(denials==10000 && compareCount==199999);
        java.lang.reflect.Field memory=TerminalUnknownFrames.class.getDeclaredField("previous");
        memory.setAccessible(true);
        byte[] last=(byte[])memory.get(frames);check(!Arrays.equals(last,erased));
        frames.clear();check(Arrays.equals(last,erased)&&memory.get(frames)==null);
        // A long interruption or an unavailable auxiliary comparison cannot
        // create a fresh report for the same unknown on its own.
        int n=compareCount;
        check(!gate.decision(0,"NO_MATCH",t+2000,frames.observe(probe,80,t+2000)));
        check(compareCount==n);
        TerminalUnknownFrames missing=new TerminalUnknownFrames((a,b)->{throw new IllegalStateException("unavailable");});
        long id=missing.observe(probe,80,t);
        check(missing.observe(probe,80,t+200)==id);
        gate.reset();
        check(!gate.decision(0,"LIVENESS_FAILED",0,0));
        check(!gate.decision(0,"LIVENESS_FAILED",300,0));
        check(gate.decision(0,"LIVENESS_FAILED",600,0));gate.presented(false);
        check(!gate.decision(0,"NO_MATCH",700,1));
        check(gate.decision(0,"NO_MATCH",900,1));gate.presented(false);
        check(!gate.decision(7,"",1000));check(gate.decision(7,"",1200));
        gate.memberUpdated(7);gate.presented(true);
        for(int i=0;i<5;i++)check(!gate.decision(7,"",1300+i*200));
        check(gate.claimRepeat());
        System.out.println("PASS: 200000 synthetic frames, 10000 unknown visitors, no extra reports, stale sample cleared, deny and live update races");
    }
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-unknown-") as temp:
    src = Path(temp) / "FrameKeys.java"
    src.write_text(harness, encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", temp, str(src),
                    str(base / "TerminalUnknownFrames.java"), str(base / "TerminalAttemptGate.java")], check=True)
    subprocess.run(["java", "-Xmx48m", "-cp", temp, "com.lingluren.yikatong.terminal.FrameKeys"], check=True, timeout=25)
