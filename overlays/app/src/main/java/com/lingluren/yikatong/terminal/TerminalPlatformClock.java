package com.lingluren.yikatong.terminal;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class TerminalPlatformClock {
    private final long serverMillis;
    private final long receivedElapsed;

    private TerminalPlatformClock(long serverMillis,long receivedElapsed){
        this.serverMillis=serverMillis;
        this.receivedElapsed=receivedElapsed;
    }

    static TerminalPlatformClock fromHeartbeat(String serverTime,long receivedElapsed){
        if(!serverTime.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(Z|[+-][0-9]{2}:[0-9]{2})")){
            throw new IllegalArgumentException("平台未返回有效核验时间");
        }
        String normalized=serverTime.replaceFirst("Z$","+0000").replaceFirst("([+-][0-9]{2}):([0-9]{2})$","$1$2");
        SimpleDateFormat format=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ",Locale.US);
        format.setLenient(false);
        ParsePosition position=new ParsePosition(0);
        Date parsed=format.parse(normalized,position);
        if(parsed==null||position.getIndex()!=normalized.length())throw new IllegalArgumentException("平台核验时间格式无效");
        return new TerminalPlatformClock(parsed.getTime(),receivedElapsed);
    }

    long at(long elapsed){
        return serverMillis+Math.max(0,elapsed-receivedElapsed);
    }
}
