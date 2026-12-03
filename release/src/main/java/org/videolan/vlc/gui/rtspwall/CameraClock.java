package org.videolan.vlc.gui.rtspwall;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One clock origin per interleaved RTSP session, shared by all its audio and video tracks. */
final class CameraClock {
    private static final Pattern RTPMAP = Pattern.compile("(?i)^a=rtpmap:(\\d{1,3})\\s+[^/\\s]+/(\\d{1,7})(?:/\\d+)?\\s*$");
    private static final Pattern CHANNELS = Pattern.compile("(?i)(?:^|;)\\s*interleaved=(\\d{1,3})-(\\d{1,3})\\s*(?:;|$)");
    private final int[] rates = new int[128];
    private final Track[] rtp = new Track[256], rtcp = new Track[256];
    private boolean calibrated;
    // NTP units, rounded to 16.16 precision so a receiver's LSR echo is exactly reversible.
    private long offset;

    private static final class Track {
        boolean anchored, translated;
        int source, firstTimestamp, rate, sender;
        long firstTime;
    }

    void describe(String line) {
        Matcher m = RTPMAP.matcher(line);
        if (!m.matches()) return;
        int pt = Integer.parseInt(m.group(1)), rate = Integer.parseInt(m.group(2));
        if (pt >= rates.length || rate == 0) return;
        // The same payload type can mean different things on two media lines.
        rates[pt] = rates[pt] == 0 || rates[pt] == rate ? rate : -1;
    }

    synchronized void transport(String value) {
        Matcher m = CHANNELS.matcher(value);
        if (!m.find()) return;
        int data = Integer.parseInt(m.group(1)), control = Integer.parseInt(m.group(2));
        if (data > 255 || control > 255 || data == control) return;
        Track track = new Track();
        rtp[data] = track;
        rtcp[control] = track;
    }

    private static int read32(byte[] b, int pos) {
        return ((b[pos] & 255) << 24) | ((b[pos + 1] & 255) << 16)
                | ((b[pos + 2] & 255) << 8) | (b[pos + 3] & 255);
    }

    private static void put32(byte[] b, int pos, int n) {
        b[pos] = (byte)(n >>> 24);
        b[pos + 1] = (byte)(n >>> 16);
        b[pos + 2] = (byte)(n >>> 8);
        b[pos + 3] = (byte)n;
    }

    private static long ntpMillis(long ms) {
        return ((ms / 1000 + 2208988800L) << 32) + ((ms % 1000) << 32) / 1000;
    }

    // The camera reader alone changes RTP anchors. The second direction only reads RTCP state.
    void incoming(int channel, byte[] b, int start, int end) {
        Track t = rtp[channel];
        if (t == null) {
            reports(channel, b, start, end, true);
            return;
        }
        if (end - start < 12 || (b[start] & 0xc0) != 0x80 || calibrated) return;
        int source = read32(b, start + 8);
        int rate = rates[b[start + 1] & 127];
        if (rate <= 0 || (t.anchored && t.source == source && t.rate == rate)) return;
        t.source = source;
        t.firstTime = ntpMillis(System.currentTimeMillis());
        t.firstTimestamp = read32(b, start + 4);
        t.rate = rate;
        t.anchored = true;
    }

    synchronized void reports(int channel, byte[] b, int pos, int end, boolean incoming) {
        Track t = rtcp[channel];
        if (t == null) return;
        while (end - pos >= 4 && (b[pos] & 0xc0) == 0x80) {
            int length = 4 * (1 + ((b[pos + 2] & 255) << 8) + (b[pos + 3] & 255));
            if (length > end - pos) return;
            int type = b[pos + 1] & 255;
            if (incoming && type == 200 && length >= 28) {
                long senderTime = ((long)read32(b, pos + 8) << 32) | (read32(b, pos + 12) & 0xffffffffL);
                int source = read32(b, pos + 4);
                if (!calibrated) {
                    if (t.anchored && t.source == source) {
                        // Signed subtraction unwraps the RTP clock near its first sample.
                        int ticks = read32(b, pos + 16) - t.firstTimestamp;
                        long elapsed = ((long)(ticks / t.rate) << 32) + (((long)(ticks % t.rate) << 32) / t.rate);
                        offset = (t.firstTime + elapsed - senderTime) & ~0xffffL;
                    }
                    // If the first SR has no known anchor retain the sender's original clock.
                    calibrated = true;
                }
                long local = senderTime + offset;
                put32(b, pos + 8, (int)(local >>> 32));
                put32(b, pos + 12, (int)local);
                t.sender = source;
                t.translated = true;
            } else if (!incoming && (type == 200 || type == 201) && offset != 0) {
                int block = pos + (type == 200 ? 28 : 8);
                int count = b[pos] & 31;
                for (int i = 0; i < count && block + 24 <= pos + length; i++, block += 24) {
                    int echo = read32(b, block + 16);
                    if (echo != 0 && t.translated && read32(b, block) == t.sender)
                        put32(b, block + 16, echo - (int)(offset >>> 16));
                }
            }
            pos += length;
        }
    }
}
