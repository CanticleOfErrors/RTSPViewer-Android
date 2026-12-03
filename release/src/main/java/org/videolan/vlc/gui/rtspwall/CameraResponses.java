package org.videolan.vlc.gui.rtspwall;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/** Check camera-supplied control URLs before VLC sees them. Android routes device-local IPs outside TUN. */
final class CameraResponses {
    private static final int HEADER_LIMIT = 32768;
    private static final int BODY_LIMIT = 262144;

    static void forward(InputStream input, OutputStream out, InetSocketAddress camera,
                        CameraClock clock, boolean incoming) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(input,32768));
        byte[] media = new byte[4 + 65535];
        ByteArrayOutputStream header = new ByteArrayOutputStream(512);
        int first;
        while ((first = in.read()) >= 0) {
            if (first == '$') {
                int channel = in.readUnsignedByte();
                int length = in.readUnsignedShort();
                media[0] = '$';
                media[1] = (byte) channel;
                media[2] = (byte) (length >>> 8);
                media[3] = (byte) length;
                in.readFully(media, 4, length);
                if (incoming) clock.incoming(channel, media, 4, 4 + length);
                else clock.reports(channel, media, 4, 4 + length, false);
                out.write(media, 0, 4 + length);
                continue;
            }
            header.reset();
            int c = first, tail = 0;
            while (true) {
                if (header.size() == HEADER_LIMIT || c == 0) throw new IOException("Invalid RTSP header");
                header.write(c);
                tail = (tail << 8) | c;
                if (tail == 0x0d0a0d0a) break;
                c = in.read();
                if (c < 0) throw new EOFException();
            }
            String[] lines = new String(header.toByteArray(),StandardCharsets.ISO_8859_1).split("\r\n");
            if (incoming && !lines[0].startsWith("RTSP/1.0 ")) {
                // Server requests (e.g. keepalive or REDIRECT) carry their own request URI.
                String[] request = lines[0].split(" ",3);
                if (request.length != 3 || !"RTSP/1.0".equals(request[2])) throw new IOException("Expected RTSP");
                checkUrl(request[1],camera);
            }
            int length = -1;
            for (int i=1; i<lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0 || Character.isWhitespace(lines[i].charAt(0))) throw new IOException("Ambiguous RTSP header");
                String key=lines[i].substring(0,colon).trim(), value=lines[i].substring(colon+1).trim();
                if ("Content-Length".equalsIgnoreCase(key)) {
                    if (length>=0 || !value.matches("[0-9]{1,8}")) throw new IOException("Invalid RTSP body length");
                    length=Integer.parseInt(value);
                    if (length>BODY_LIMIT) throw new IOException("RTSP body too large");
                } else if (incoming && ("Location".equalsIgnoreCase(key) || "Content-Base".equalsIgnoreCase(key)
                        || "Content-Location".equalsIgnoreCase(key))) {
                    checkUrl(value,camera);
                } else if (incoming && "Transport".equalsIgnoreCase(key)) {
                    String protocol = value.split(";", 2)[0].trim();
                    if (!"RTP/AVP/TCP".equalsIgnoreCase(protocol) || value.indexOf(',') >= 0)
                        throw new IOException("Camera requested a separate media transport");
                    clock.transport(value);
                } else if ("Transfer-Encoding".equalsIgnoreCase(key)) throw new IOException("Unexpected RTSP encoding");
            }
            byte[] body = new byte[Math.max(0,length)];
            in.readFully(body);
            if (incoming && body.length != 0) {
                for (String line : new String(body,StandardCharsets.ISO_8859_1).split("[\r\n]+")) {
                    if (line.regionMatches(true,0,"a=rtpmap:",0,9)) clock.describe(line);
                    if (line.regionMatches(true,0,"a=control:",0,10)) checkUrl(line.substring(10).trim(),camera);
                }
            }
            header.writeTo(out);
            if (body.length != 0) out.write(body);
        }
    }

    private static void checkUrl(String text, InetSocketAddress camera) throws IOException {
        try {
            URI uri=URI.create(text);
            if (!uri.isAbsolute() && uri.getRawAuthority()==null && !text.startsWith("//")) return;
            if ((uri.isAbsolute() && !"rtsp".equalsIgnoreCase(uri.getScheme())) || uri.getRawUserInfo()!=null
                    || uri.getHost()==null || !camera.equals(CameraGate.endpoint(uri)))
                throw new IOException("Camera control destination changed");
        } catch (IllegalArgumentException invalid) { throw new IOException("Invalid camera control URL",invalid); }
    }
}
