package org.videolan.vlc.gui.rtspwall;

import java.util.Arrays;

final class PlaybackWatch {
    private final long started;
    private final WallConfig config;
    private final WallConfig.Stream stream;
    private long videoAt = -1, audioAt = -1, imageChanged = -1, imageSampleAt = -1;
    private int displayed, decodedAudio;
    private int[] previousImage;

    PlaybackWatch(long now, WallConfig config, WallConfig.Stream stream) {
        started = now;
        this.config = config;
        this.stream = stream;
    }

    void progress(long now, int videoCount, int audioCount) {
        if (displayed != videoCount) videoAt = now;
        if (decodedAudio != audioCount) audioAt = now;
        displayed = videoCount;
        decodedAudio = audioCount;
    }

    void image(long now, int[] pixels) {
        if (!Arrays.equals(previousImage, pixels)) {
            if (previousImage == null) previousImage = pixels.clone();
            else System.arraycopy(pixels, 0, previousImage, 0, pixels.length);
            imageChanged = now;
        }
        imageSampleAt = now;
    }

    void resetImage() {
        previousImage = null;
        imageChanged = imageSampleAt = -1;
    }

    boolean isLive() {
        return videoAt >= 0 && (!stream.watchAudio || audioAt >= 0);
    }

    String failure(long now) {
        if (stalled(now, videoAt)) return "Video stalled";
        if (stream.watchAudio && stalled(now, audioAt)) return "Audio stalled";
        if (stream.imageFreezeMs > 0 && videoAt >= 0 && imageSampleAt >= 0 &&
                imageSampleAt - imageChanged >= stream.imageFreezeMs)
            return "Image frozen";
        return null;
    }

    private boolean stalled(long now, long lastProgress) {
        return lastProgress < 0 ? now - started >= config.startupMs
                                : now - lastProgress >= config.freezeMs;
    }
}
