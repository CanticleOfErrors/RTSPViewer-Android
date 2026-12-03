package org.videolan.vlc.gui.rtspwall;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.Log;
import hev.htproxy.TProxyService;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class CameraVpn extends VpnService {
    static volatile boolean ready, failed;
    private ParcelFileDescriptor tun;
    private CameraGate gate;

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (ready) {
            if (!TProxyService.TProxyIsRunning()) {
                File config = new File(getNoBackupFilesDir(),"tunnel.yml");
                failed = !TProxyService.TProxyStartService(config.getPath(),tun.getFd());
            }
            return START_STICKY;
        }
        failed = false;
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            String channel = "camera-firewall";
            Notification.Builder notice;
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(new NotificationChannel(channel, "Camera firewall",
                        NotificationManager.IMPORTANCE_LOW));
                notice = new Notification.Builder(this, channel);
            } else notice = new Notification.Builder(this);
            PendingIntent open = PendingIntent.getActivity(this,0,
                    new Intent(this,SecureWallActivity.class),PendingIntent.FLAG_IMMUTABLE);
            startForeground(802, notice.setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("RTSP Wall firewall").setContentText("Camera connections only")
                    .setContentIntent(open).setOngoing(true).build());
            Builder builder = new Builder().setSession("RTSP Wall cameras").setMtu(1500)
                    .addAllowedApplication(getPackageName())
                    .addAddress("192.0.2.1",32).addAddress("2001:db8::1",128)
                    .addRoute("0.0.0.0",0).addRoute("::",0)
                    .addDnsServer("192.0.2.2");
            tun = builder.establish();
            if (tun == null) throw new IOException("VPN authorization required");
            gate = new CameraGate(this);
            gate.start();
            File config = new File(getNoBackupFilesDir(),"tunnel.yml");
            String yaml = "tunnel:\n  mtu: 1500\n" +
                    "socks5:\n  address: 127.0.0.1\n  port: " + gate.port() +
                    "\n  username: wall\n  password: '" + gate.token + "'\n" +
                    "misc:\n  max-session-count: 64\n  connect-timeout: 7000\n  log-level: error\n";
            try (FileOutputStream out = new FileOutputStream(config)) {
                out.write(yaml.getBytes(StandardCharsets.US_ASCII));
            }
            if (!TProxyService.TProxyStartService(config.getPath(),tun.getFd()))
                throw new IOException("Tunnel startup failed");
            ready = true;
            return START_STICKY;
        } catch (Exception | LinkageError error) {
            failed = true;
            Log.e("WallFirewall","Could not activate camera firewall",error);
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    @Override public void onRevoke() {
        // Android has withdrawn the route. Terminate native players and pending reconnects together.
        ready = false;
        Process.killProcess(Process.myPid());
    }

    @Override public void onDestroy() {
        boolean hadPlayers = ready;
        ready = false;
        if (hadPlayers) Process.killProcess(Process.myPid());
        if (gate != null) gate.close();
        if (tun != null) try { tun.close(); } catch (IOException ignored) {}
        super.onDestroy();
    }
}
