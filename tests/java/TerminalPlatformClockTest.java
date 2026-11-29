package com.lingluren.yikatong.terminal;

public final class TerminalPlatformClockTest {
    public static void main(String[] args){
        TerminalPlatformClock utc=TerminalPlatformClock.fromHeartbeat("2026-11-29T07:00:00Z",1000);
        TerminalPlatformClock local=TerminalPlatformClock.fromHeartbeat("2026-11-29T15:00:00+08:00",1000);
        if(utc.at(1000)!=local.at(1000))throw new AssertionError("offset conversion");
        if(utc.at(2500)-utc.at(1000)!=1500)throw new AssertionError("monotonic progression");
        if(utc.at(900)!=utc.at(1000))throw new AssertionError("match just before heartbeat");
        for(String invalid:new String[]{"","2026-02-29T07:00:00Z","2026-11-29T07:00:00","2026-11-29T07:00:00+99:30"}){
            try{TerminalPlatformClock.fromHeartbeat(invalid,1000);throw new AssertionError("invalid platform time accepted");}
            catch(IllegalArgumentException expected){}
        }
        System.out.println("PASS: platform time anchor, numeric offset, monotonic elapsed time, malformed response");
    }
}
