package org.videolan.vlc.gui.rtspwall;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;

import java.util.Collections;
import hev.htproxy.TProxyService;

public final class SecureWallActivity extends RtspWallActivity {
    private static final int CONSENT = 1702;
    private Button enable;
    private boolean configured, invalid, requested, resumed;

    @Override CameraAudio createCameraAudio(org.videolan.libvlc.MediaPlayer player, boolean audible) {
        return new WallAudio(player, audible);
    }

    @Override boolean cameraFirewall() { return true; }
    @Override void addNetworkControls(LinearLayout layout) {
        enable = new Button(this);
        enable.setAllCaps(false);
        enable.setText("Enable camera firewall");
        enable.setOnClickListener(v -> authorize());
        layout.addView(enable);
    }

    @Override void validateNetworkConfig(WallConfig next) { CameraGate.endpoints(next); }

    @Override void networkConfigChanged(WallConfig next) {
        configured = true;
        try {
            CameraGate.replace(CameraGate.endpoints(next));
            invalid = false;
        } catch (IllegalArgumentException oldHostname) {
            CameraGate.replace(Collections.emptySet());
            invalid = true;
        }
        if (resumed && !invalid && !requested && !CameraVpn.ready) authorize();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (configured && !invalid && !requested && !CameraVpn.ready) authorize();
    }

    @Override protected void onPause() { resumed = false; super.onPause(); }

    private void authorize() {
        requested = true;
        Intent consent = VpnService.prepare(this);
        if (consent == null) startFirewall();
        else startActivityForResult(consent, CONSENT);
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request == CONSENT && result == Activity.RESULT_OK) startFirewall();
    }

    private void startFirewall() {
        Intent service = new Intent(this,CameraVpn.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
        else startService(service);
    }

    @Override String playbackBlockReason() {
        boolean active = CameraVpn.ready && TProxyService.TProxyIsRunning();
        enable.setVisibility(configured && !invalid && !active ? View.VISIBLE : View.GONE);
        if (invalid) return "Enter numeric camera IPs in Streams";
        if (!active) return CameraVpn.failed ? "Firewall unavailable" : "Waiting for camera firewall";
        return null;
    }
}
