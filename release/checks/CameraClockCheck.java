package org.videolan.vlc.gui.rtspwall;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Run with javac alongside CameraClock and then java -ea. */
public final class CameraClockCheck {
    private static byte[] report(int source, long ntp, int ticks) {
        return ByteBuffer.allocate(28).putInt(0x80c80006).putInt(source).putLong(ntp)
                .putInt(ticks).putLong(0).array();
    }

    public static void main(String[] args) {
        CameraClock clock = new CameraClock();
        clock.describe("a=rtpmap:110 MPEG4-GENERIC/8000/1");
        clock.describe("a=rtpmap:111 H264/90000");
        clock.transport("RTP/AVP/TCP;unicast;interleaved=8-13");
        clock.transport("RTP/AVP/TCP;interleaved=33-44;mode=play");
        int source = 31, first = 0xfffffc00;
        byte[] data = ByteBuffer.allocate(12).putInt(0x806e0001).putInt(first).putInt(source).array();
        clock.incoming(8, data, 0, data.length);
        // Wrapped RTP timestamp and a sender clock in a different NTP era.
        long remote = 0x02123456abcd9876L;
        byte[] sr = report(source, remote, first + 24000);
        clock.incoming(13, sr, 0, sr.length);
        long adjusted = ByteBuffer.wrap(sr).getLong(8);
        long delta = adjusted - remote;
        assert delta != 0 && (delta & 65535) == 0;
        long localSeconds = System.currentTimeMillis() / 1000 + 2208988800L + 3;
        assert Math.abs((int)((adjusted >>> 32) - localSeconds)) <= 1;
        byte[] video = report(59, remote + (1L << 31), 821);
        clock.incoming(44, video, 0, video.length);
        assert ByteBuffer.wrap(video).getLong(8) - adjusted == (1L << 31);

        byte[] rr = ByteBuffer.allocate(32).putInt(0x81c90007).putInt(93).putInt(source).array();
        ByteBuffer.wrap(rr).putInt(24, (int)(adjusted >>> 16));
        clock.reports(13, rr, 0, rr.length, false);
        assert ByteBuffer.wrap(rr).getInt(24) == (int)(remote >>> 16);
        byte[] sdes = {(byte)0x80, (byte)202, 0, 1, 0, 0, 0, 0};
        byte[] compound = Arrays.copyOf(sdes, sdes.length + sr.length);
        System.arraycopy(report(source, remote + (1L << 32), first + 32000), 0, compound, 8, 28);
        clock.incoming(13, compound, 0, compound.length);
        assert ByteBuffer.wrap(compound).getLong(16) == adjusted + (1L << 32);
        assert Arrays.equals(sdes, Arrays.copyOf(compound, 8));

        CameraClock unknown = new CameraClock();
        unknown.transport("RTP/AVP/TCP;interleaved=0-1");
        byte[] original = report(2, remote, 0);
        byte[] unchanged = original.clone();
        unknown.incoming(1, unchanged, 0, unchanged.length);
        assert Arrays.equals(original, unchanged);
        for (int size = 0; size < sr.length; size++) clock.incoming(13, sr, 0, size);
        System.out.println("CameraClock checks passed");
    }
}
