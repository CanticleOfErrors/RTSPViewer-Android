package org.videolan.vlc.gui.rtspwall;

import android.net.VpnService;
import android.system.Os;
import android.system.OsConstants;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Only this gate can open a VPN-protected upstream socket. */
final class CameraGate implements Closeable {
    private static final int LIMIT = WallConfig.MAX_STREAMS * 2;
    private static Set<InetSocketAddress> rules = Collections.emptySet();
    private static final Set<Flow> flows = new HashSet<>();
    private final VpnService vpn;
    private final ServerSocket listener = new ServerSocket();
    final String token = UUID.randomUUID().toString();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 2 * LIMIT, 20,
            TimeUnit.SECONDS, new SynchronousQueue<>());
    private boolean closed;

    static Set<InetSocketAddress> endpoints(WallConfig config) {
        Set<InetSocketAddress> next = new HashSet<>();
        for (WallConfig.Stream stream : config.streams) {
            URI uri = URI.create(stream.url);
            try { next.add(endpoint(uri)); }
            catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Enter a numeric unicast camera IP address for " + stream.name);
            }
        }
        return Collections.unmodifiableSet(next);
    }

    static InetSocketAddress endpoint(URI uri) {
        String host = uri.getHost();
        if (host == null) throw new IllegalArgumentException("Missing IP address");
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length()-1);
        InetAddress ip = Os.inet_pton(host.contains(":") ? OsConstants.AF_INET6 : OsConstants.AF_INET, host);
        if (ip == null || ip.isAnyLocalAddress() || ip.isMulticastAddress() || ip.isLoopbackAddress()
                || (ip.getAddress().length == 16 && ip.isLinkLocalAddress())
                || ip.getHostAddress().equals("255.255.255.255"))
            throw new IllegalArgumentException("Invalid unicast IP address");
        return new InetSocketAddress(ip, uri.getPort() < 0 ? 554 : uri.getPort());
    }

    static synchronized void replace(Set<InetSocketAddress> next) {
        rules = next;
        for (Flow f : flows)
            if (f.destination != null && !rules.contains(f.destination)) f.close();
    }

    CameraGate(VpnService vpn) throws IOException {
        this.vpn = vpn;
        listener.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127,0,0,1}), 0), LIMIT);
    }

    int port() { return listener.getLocalPort(); }

    void start() {
        new Thread(() -> {
            try {
                while (!listener.isClosed()) {
                    Flow f = new Flow(listener.accept());
                    synchronized (CameraGate.class) {
                        if (closed || flows.size() >= LIMIT) { f.close(); continue; }
                        flows.add(f);
                    }
                    try { workers.execute(() -> handle(f)); }
                    catch (RejectedExecutionException stopped) { finish(f); }
                }
            } catch (IOException ignored) {
                // Closing the listener wakes accept.
            }
        }, "camera-vpn-accept").start();
    }

    private static byte[] bytes(DataInputStream input, int size) throws IOException {
        byte[] value = new byte[size];
        input.readFully(value);
        return value;
    }

    private void handle(Flow f) {
        try {
            f.client.setSoTimeout(4000);
            DataInputStream input = new DataInputStream(f.client.getInputStream());
            OutputStream reply = f.client.getOutputStream();
            if (input.readUnsignedByte() != 5) return;
            boolean auth = false;
            for (byte method : bytes(input, input.readUnsignedByte())) if (method == 2) auth = true;
            reply.write(new byte[] {5, (byte)(auth ? 2 : 255)});
            if (!auth || input.readUnsignedByte() != 1) return;
            byte[] user = bytes(input,input.readUnsignedByte());
            byte[] pass = bytes(input,input.readUnsignedByte());
            boolean valid = MessageDigest.isEqual("wall".getBytes(StandardCharsets.US_ASCII),user)
                    && MessageDigest.isEqual(token.getBytes(StandardCharsets.US_ASCII),pass);
            reply.write(new byte[] {1,(byte)(valid ? 0 : 1)});
            if (!valid || input.readUnsignedByte() != 5) return;
            int cmd = input.readUnsignedByte();
            if (input.readUnsignedByte() != 0) return;
            int type = input.readUnsignedByte();
            int error = 2;
            if (cmd == 1 && (type == 1 || type == 4)) {
                InetAddress ip = InetAddress.getByAddress(bytes(input,type == 1 ? 4 : 16));
                InetSocketAddress peer = new InetSocketAddress(ip,input.readUnsignedShort());
                boolean permitted;
                synchronized (CameraGate.class) {
                    permitted = !closed && rules.contains(peer);
                    if (permitted) f.destination = peer;
                }
                // Android creates the socket descriptor lazily. Bind before handing it to protect().
                if (permitted) f.camera.bind(new InetSocketAddress(0));
                if (permitted && vpn.protect(f.camera)) {
                    // Revocation closes this exact socket, including during a pending connect.
                    f.camera.connect(peer, 6000);
                    error = 0;
                }
            }
            reply.write(new byte[] {5,(byte)error,0,1,0,0,0,0,0,0});
            if (error != 0) return;
            f.client.setSoTimeout(0);
            f.camera.setTcpNoDelay(true);
            workers.execute(() -> {
                try {
                    CameraResponses.forward(f.camera.getInputStream(), f.client.getOutputStream(), f.destination, f.clock, true);
                } catch (IOException ignored) {
                    // Peer disconnected or supplied an invalid RTSP control message.
                } finally { f.close(); }
            });
            CameraResponses.forward(input, f.camera.getOutputStream(), f.destination, f.clock, false);
        } catch (IOException | RuntimeException ignored) {
            // Denials and camera disconnects are normal. Never log addresses or RTSP credentials.
        } finally { finish(f); }
    }

    private static synchronized void finish(Flow f) {
        f.close();
        flows.remove(f);
    }

    @Override public void close() {
        synchronized (CameraGate.class) {
            closed = true;
            for (Flow f : new ArrayList<>(flows)) f.close();
        }
        closeQuietly(listener);
        workers.shutdownNow();
    }

    private static void closeQuietly(Closeable socket) {
        try { socket.close(); } catch (IOException ignored) {}
    }

    private static final class Flow {
        final CameraClock clock = new CameraClock();
        final Socket client;
        final Socket camera = new Socket();
        InetSocketAddress destination;
        Flow(Socket client) { this.client=client; }
        void close() { closeQuietly(camera); closeQuietly(client); }
    }
}
