"""Exercise the packaged voice catalog and Android playback callbacks without a real admission."""
from array import array
from pathlib import Path
import subprocess
import sys
import tempfile
import wave

root = Path(__file__).resolve().parents[1]
main = root / "overlays/app/src/main"
src = main / "java/com/lingluren/yikatong/terminal"
assets = main / "assets"
activity = (src / "TerminalEntryActivity.java").read_text(encoding="utf8")
assert "TextToSpeech" not in activity and "initSpeech" not in activity and "heardEngine" not in activity
assert 'speakResult("repeat",' in activity and 'speakResult("nextVisitor",' in activity
assert activity.count("speakResult(type,voice,open);") == 2
assert "runtime.voiceAllowed()" in activity and "localVoice()&&runtime.voiceAllowed()" in activity
assert "if(voicePlayer.busy()&&!voiceEnabled())stopSpeech()" in activity
assert "stopSpeech();" in activity[activity.index("protected void onPause()"):]
assert "page==pageVersion&&voiceEnabled()&&session.equals(runtime.currentSessionId())" in activity
voice = assets / "voice"
masters = {p.stem for p in voice.glob("*.wav")}
assert len(masters) == 21 and masters == {p.stem for p in voice.glob("*.mp3")}
for file in voice.glob("*.wav"):
    data = file.with_suffix(".mp3").read_bytes()
    # MPEG-2 Layer III, 80 kbps, 24 kHz mono, unpadded 240-byte frames.
    assert len(data) % 240 == 0 and all(data[i:i+3] == bytes.fromhex("fff394") and data[i+3] & 0xc0 == 0xc0 for i in range(0, len(data), 240)), file.name
    with wave.open(str(file), "rb") as sound:
        assert sound.getframerate() == 24000 and sound.getsampwidth() == 2 and sound.getnchannels() == 1
        assert 0.5 < sound.getnframes() / sound.getframerate() < 4.9
        assert abs(len(data) / 10000 - sound.getnframes() / 24000) < 0.1, file.name
        pcm = array("h", sound.readframes(sound.getnframes()))
        if sys.byteorder != "little":
            pcm.byteswap()
        assert 5000 < max(map(abs, pcm)) < 32767, file.name
        assert max(map(abs, pcm[:240] + pcm[-240:])) < 100, file.name

stubs = {
"content/Context": """public class Context {
    public static final String AUDIO_SERVICE="audio";
    public final android.media.AudioManager audio=new android.media.AudioManager();
    public final android.content.res.AssetManager assets=new android.content.res.AssetManager();
    public Object getSystemService(String name){return audio;}
    public android.content.res.AssetManager getAssets(){return assets;}
}""",
"content/res/AssetFileDescriptor": """public class AssetFileDescriptor implements java.io.Closeable {
    public static int closed;
    public java.io.FileDescriptor getFileDescriptor(){return null;}
    public long getStartOffset(){return 80;}
    public long getLength(){return 500;}
    public void close(){closed++;}
}""",
"content/res/AssetManager": """public class AssetManager {
    public boolean missing;
    public AssetFileDescriptor openFd(String file) throws java.io.IOException {
        if(missing) throw new java.io.IOException();
        return new AssetFileDescriptor();
    }
}""",
"os/SystemClock": """public class SystemClock {
    public static long now;
    public static long elapsedRealtime(){return now;}
}""",
"os/Handler": """public class Handler {
    public Runnable timer;
    public void post(Runnable r){r.run();}
    public void postDelayed(Runnable r,long ms){if(timer!=null)throw new AssertionError("leaked timer"); timer=r;}
    public void removeCallbacks(Runnable r){if(timer==r)timer=null;}
}""",
"media/AudioAttributes": """public class AudioAttributes {
    public static final int USAGE_MEDIA=1, CONTENT_TYPE_SPEECH=1;
    public static class Builder {
        public Builder setUsage(int i){return this;}
        public Builder setContentType(int i){return this;}
        public AudioAttributes build(){return new AudioAttributes();}
    }
}""",
"media/AudioManager": """public class AudioManager {
    public static final int STREAM_MUSIC=3,AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK=3,AUDIOFOCUS_REQUEST_GRANTED=1;
    public int volume=8;
    public boolean available=true;
    public interface OnAudioFocusChangeListener{void onAudioFocusChange(int change);}
    public OnAudioFocusChangeListener focus;
    public int getStreamVolume(int stream){return volume;}
    public int requestAudioFocus(OnAudioFocusChangeListener listener,int stream,int duration){
        if(!available)return 0;
        if(focus!=null)throw new AssertionError("leaked focus");
        focus=listener;return 1;
    }
    public void abandonAudioFocus(OnAudioFocusChangeListener listener){
        if(focus!=listener)throw new AssertionError("abandoned new playback");focus=null;
    }
}""",
"media/MediaPlayer": """public class MediaPlayer {
    public static MediaPlayer last;
    public boolean playing,released;
    public MediaPlayer(){last=this;}
    public interface Prepared{void accept(MediaPlayer p);}
    public interface Error{boolean accept(MediaPlayer p,int a,int b);}
    public Prepared ready,done;
    public Error error;
    public void setAudioAttributes(AudioAttributes attrs){}
    public void setDataSource(java.io.FileDescriptor fd,long start,long len){if(start!=80||len!=500)throw new AssertionError();}
    public void setOnPreparedListener(Prepared listener){ready=listener;}
    public void setOnCompletionListener(Prepared listener){done=listener;}
    public void setOnErrorListener(Error listener){error=listener;}
    public void prepareAsync(){}
    public int getDuration(){return 1200;}
    public void start(){if(released)throw new AssertionError("stale start");playing=true;}
    public void release(){if(released)throw new AssertionError("double release");released=true;playing=false;}
}"""
}
harness = """
package com.lingluren.yikatong.terminal;
import android.content.Context;
import android.media.*;
import android.os.*;
import java.io.File;
import java.util.*;

public class VoiceTest implements TerminalPromptPlayer.Listener {
    Context c=new Context();
    Handler h=new Handler();
    TerminalPromptPlayer player=new TerminalPromptPlayer(c,h);
    int callbacks,success;
    boolean enabled=true;
    public boolean canPlay(){return enabled;}
    public void finished(String error){callbacks++;if(error==null)success++;}
    void check(boolean ok){if(!ok)throw new AssertionError();}
    MediaPlayer play(TerminalVoice cue){player.play(cue.primary,this);return MediaPlayer.last;}
    void idle(){check(!player.busy()&&c.audio.focus==null&&h.timer==null&&MediaPlayer.last.released);}
    void exercise(File assets){
        Set<String> keys=new HashSet<>(),files=new HashSet<>();
        files.add(TerminalVoice.TEST.file);
        for(TerminalVoice v:TerminalVoice.values()){
            check(keys.add(v.key));
            boolean open=v==TerminalVoice.PASS;
            check(TerminalVoice.decision(v.key,v.primary.words,open)==v.primary);
            check(TerminalVoice.decision(v.key,"  ",open)==null&&v.select(null)==null);
            check(TerminalVoice.decision(v.key,"正常通行",!open)==null);
            if(!open)check(TerminalVoice.decision(v.key,"正常通行",false)!=TerminalVoice.PASS.primary);
            files.add(v.primary.file);
            if(v.alternate!=null){files.add(v.alternate.file);check(v.select(v.alternate.words)==v.alternate);}
        }
        check(TerminalVoice.decision("dailyLimit","已达到入园次数限制",false)==TerminalVoice.DAILY.primary);
  check(TerminalVoice.DAILY.primary.words.equals("您今天已入园，请勿重复入园"));
  check(TerminalVoice.decision("quota","已达到入园次数限制",false)==TerminalVoice.QUOTA.alternate);
  check(TerminalVoice.POINT.select("其他单点规则")==TerminalVoice.POINT.alternate);
        check(keys.equals(new HashSet<>(Arrays.asList("pass","nextVisitor","repeat","interval","noMatch","liveness",
            "notOpened","notEffective","expired","quota","dailyLimit","singlePoint","restricted","denied","network","sdk"))));
        for(String file:files)check(new File(assets,file).isFile());
        check(files.size()==new File(assets,"voice").listFiles((dir,name)->name.endsWith(".mp3")).length);
        for(String key:Arrays.asList("duplicate","review","reviewedPass","guidance","unknown","../pass"))
            check(TerminalVoice.decision(key,"正常通行",false)==null);
        MediaPlayer old=play(TerminalVoice.PASS);
        Runnable oldTimer=h.timer;
        MediaPlayer next=play(TerminalVoice.DENIED);
        old.ready.accept(old);old.done.accept(old);oldTimer.run();
        check(old.released&&player.busy()&&callbacks==0);
        next.ready.accept(next);check(next.playing);
        AudioManager.OnAudioFocusChangeListener oldFocus=c.audio.focus;
        MediaPlayer current=play(TerminalVoice.NEXT);current.ready.accept(current);
        next.error.accept(next,1,2);oldFocus.onAudioFocusChange(-1);
        check(current.playing&&!next.playing&&callbacks==0);
        current.done.accept(current);current.done.accept(current);idle();check(success==1&&callbacks==1);
        current=play(TerminalVoice.PASS);current.ready.accept(current);player.play(null,this);idle();
        current=play(TerminalVoice.PASS);enabled=false;current.ready.accept(current);idle();
        enabled=true;current=play(TerminalVoice.PASS);SystemClock.now+=1600;current.ready.accept(current);idle();
        current=play(TerminalVoice.NEXT);current.ready.accept(current);c.audio.focus.onAudioFocusChange(-2);idle();
        current=play(TerminalVoice.NEXT);h.timer.run();current.ready.accept(current);idle();
        current=play(TerminalVoice.PASS);current.ready.accept(current);h.timer.run();idle();
        current=play(TerminalVoice.DENIED);current.error.accept(current,0,0);idle();
        c.audio.volume=0;current=play(TerminalVoice.LIVE);current.ready.accept(current);idle();
        c.audio.volume=5;c.audio.available=false;current=play(TerminalVoice.REPEAT);current.ready.accept(current);idle();
        c.assets.missing=true;play(TerminalVoice.EXPIRED);idle();
        check(success==1&&callbacks==10);
        c.assets.missing=false;c.audio.available=true;
        for(int i=0;i<5000;i++){
            old=play(TerminalVoice.PASS);old.ready.accept(old);current=play(TerminalVoice.DENIED);
            old.done.accept(old);current.ready.accept(current);current.done.accept(current);idle();
        }
        check(success==5001);
        System.out.println("PASS "+keys.size()+" categories, "+files.size()+" MP3s, mute, focus, late callbacks, timeout, missing asset, 5000 replacements");
    }
    public static void main(String[] args){new VoiceTest().exercise(new File(args[0]));}
}
"""
with tempfile.TemporaryDirectory() as temp:
    folder = Path(temp)
    for name, body in stubs.items():
        dest = folder / (name + ".java")
        dest.parent.mkdir(parents=True, exist_ok=True)
        package = "android." + name.rsplit("/", 1)[0].replace("/", ".")
        dest.write_text(f"package {package};\n{body}", encoding="utf8")
    (folder / "VoiceTest.java").write_text(harness, encoding="utf8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", temp, src / "TerminalVoice.java",
                    src / "TerminalPromptPlayer.java", *folder.rglob("*.java")], check=True)
    subprocess.run(["java", "-cp", temp, "com.lingluren.yikatong.terminal.VoiceTest", assets], check=True)
