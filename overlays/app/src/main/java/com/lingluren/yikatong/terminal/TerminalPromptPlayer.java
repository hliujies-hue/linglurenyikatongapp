package com.lingluren.yikatong.terminal;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.SystemClock;

import java.io.IOException;

/** One foreground announcement at a time. Called on the activity's main thread. */
final class TerminalPromptPlayer {
    interface Listener {
        boolean canPlay();
        void finished(String error);
    }

    private final Handler main;
    private final AssetManager assets;
    private final AudioManager audio;
    private Playback current;

    TerminalPromptPlayer(Context context, Handler main) {
        this.main = main;
        assets = context.getAssets();
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    boolean busy() { return current != null; }

    void stop() {
        if (current != null) current.release();
    }

    void play(TerminalVoice.Clip clip, Listener listener) {
        stop();
        if (clip == null || !listener.canPlay()) return;
        current = new Playback(listener);
        current.prepare(clip);
    }

    // Each playback owns its callbacks and audio focus. A late error, completion
    // or focus change from one visitor must never interrupt the next visitor.
    private final class Playback implements AudioManager.OnAudioFocusChangeListener {
        private final Listener listener;
        private final long submitted = SystemClock.elapsedRealtime();
        private final Runnable timeout = () -> finish("语音播放超时");
        private MediaPlayer player;
        private boolean focused;

        Playback(Listener listener) { this.listener = listener; }

        void prepare(TerminalVoice.Clip clip) {
            try {
                player = new MediaPlayer();
                player.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                try (AssetFileDescriptor fd = assets.openFd(clip.file)) {
                    player.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
                }
                player.setOnPreparedListener(p -> start());
                player.setOnCompletionListener(p -> finish(null));
                player.setOnErrorListener((p, what, extra) -> {
                    finish("内置语音播放失败");
                    return true;
                });
                main.postDelayed(timeout, 1500);
                player.prepareAsync();
            } catch (IOException | RuntimeException unavailable) {
                finish("无法读取内置语音");
            }
        }

        private void start() {
            if (current != this) return;
            // A delayed pass must not be heard after an interruption or account switch.
            if (!listener.canPlay() || SystemClock.elapsedRealtime() - submitted >= 1500) {
                finish("本次语音已取消");
                return;
            }
            try {
                if (audio == null || audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                    finish("请按手机音量键调高媒体音量");
                    return;
                }
                focused = audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                if (!focused) {
                    finish("其他应用正在使用声音，请稍后再试");
                    return;
                }
                main.removeCallbacks(timeout);
                main.postDelayed(timeout, Math.min(6000, Math.max(1000, player.getDuration()) + 1000));
                player.start();
            } catch (RuntimeException failure) {
                finish("语音播放失败，请检查声音输出");
            }
        }

        @Override public void onAudioFocusChange(int change) {
            if (change < 0) main.post(() -> finish("语音已暂停"));
        }

        private void finish(String error) {
            if (current != this) return;
            release();
            listener.finished(error);
        }

        private void release() {
            current = null;
            main.removeCallbacks(timeout);
            if (player != null) {
                try { player.release(); } catch (RuntimeException ignored) {}
                player = null;
            }
            if (focused) {
                try { audio.abandonAudioFocus(this); } catch (RuntimeException ignored) {}
                focused = false;
            }
        }
    }
}
