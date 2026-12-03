package org.videolan.vlc.gui.rtspwall;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;

import org.videolan.libvlc.MediaPlayer;
import java.nio.ByteBuffer;

/** One live PCM clock per player. No network sockets are opened by this renderer. */
final class WallAudio implements RtspWallActivity.CameraAudio {
    static { System.loadLibrary("wall-audio"); }

    private final long owner;
    private volatile boolean retired, failed;
    private volatile boolean audible;
    private Track current;

    WallAudio(MediaPlayer player, boolean audible) {
        this.audible = audible;
        owner = install(player.getInstance());
        if (owner == 0) throw new IllegalStateException("Cannot initialize wall audio");
    }

    private native long install(long player);
    private static native void freeOwner(long owner);

    @Override public boolean failed() { return failed; }

    @Override public synchronized void setAudible(boolean enabled) {
        audible = enabled;
        if (current != null && current.output.setVolume(enabled && !retired ? 1f : 0f) != AudioTrack.SUCCESS) failed = true;
    }

    @Override public synchronized void retire() {
        retired = true;
        if (current != null) current.output.setVolume(0f);
    }

    // The caller has synchronously released the LibVLC player and its callbacks.
    @Override public void release() { freeOwner(owner); }

    private Track open(int rate, int channels) {
        if (retired) return null;
        try {
            return buildTrack(rate, channels);
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            return null;
        }
    }

    private void outputFailed() { failed = true; }

    private Track buildTrack(int rate, int channels) {
        if (rate < 4000 || rate > 192000) throw new IllegalArgumentException("Unsupported sample rate");
        int mask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        int min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) throw new IllegalArgumentException("Unsupported PCM format");
        int frameBytes = channels * 2;
        int primeFrames = rate <= 16000 ? rate * 1024 / 1000 : rate / 5;
        int capacity = Math.max(min, (primeFrames + rate / 8) * frameBytes);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate).setChannelMask(mask).build())
                .setBufferSizeInBytes(capacity).setTransferMode(AudioTrack.MODE_STREAM).build();
        if (track.getState() != AudioTrack.STATE_INITIALIZED) { track.release(); throw new IllegalStateException("Uninitialized track"); }
        synchronized (this) {
            if (!retired) {
                current = new Track(track, Math.min(primeFrames, track.getBufferSizeInFrames()) * frameBytes);
                setAudible(audible);
                return current;
            }
        }
        track.release();
        return null;
    }

    final class Track {
        final AudioTrack output;
        private final int primeBytes;
        // Playback capture can tap PCM before AudioTrack applies its per-track volume.
        private final ByteBuffer silence = ByteBuffer.allocateDirect(8192);
        private int primed;
        private boolean playing;
        private long firstDueNs;

        Track(AudioTrack output, int primeBytes) {
            this.output = output;
            this.primeBytes = primeBytes;
        }

        private void write(ByteBuffer samples, long leadUs) {
            if (failed || retired) return;
            try {
                if (firstDueNs == 0) firstDueNs = System.nanoTime() + Math.max(0, Math.min(leadUs, 2000000L)) * 1000;
                writeSamples(samples);
            } catch (IllegalArgumentException | IllegalStateException unavailable) {
                failed = true;
            }
        }

        private void writeSamples(ByteBuffer samples) {
            long lastProgress = SystemClock.elapsedRealtime();
            while (samples.hasRemaining() && !retired) {
                int n;
                if (audible) {
                    n = output.write(samples, samples.remaining(), AudioTrack.WRITE_NON_BLOCKING);
                } else {
                    silence.clear();
                    silence.limit(Math.min(silence.capacity(), samples.remaining()));
                    n = output.write(silence, silence.remaining(), AudioTrack.WRITE_NON_BLOCKING);
                    if (n > 0) samples.position(samples.position() + n);
                }
                if (n < 0) throw new IllegalStateException("Audio output failed");
                if (n == 0) {
                    if (SystemClock.elapsedRealtime() - lastProgress > 2000) throw new IllegalStateException("Audio output stalled");
                    SystemClock.sleep(3);
                } else {
                    lastProgress = SystemClock.elapsedRealtime();
                    if (!playing) {
                        primed += n;
                        if (primed >= primeBytes) {
                            long delayMs;
                            while (!retired && (delayMs = (firstDueNs - System.nanoTime()) / 1000000) > 0)
                                SystemClock.sleep(Math.min(delayMs, 10));
                            if (retired) return;
                            output.play();
                            playing = true;
                        }
                    }
                }
            }
        }

        private void close() {
            synchronized (WallAudio.this) {
                if (current == this) current = null;
            }
            output.release();
        }
    }
}
