# RTSP Wall for Android

RTSP Wall plays several live RTSP feeds with VideoLAN LibVLC 3.7.7. This package contains the standalone, least-privilege Android app and an overlay that adds the same wall screen to a custom VLC for Android source build.

## Install the signed Android app

1. On an Android 6.0 or newer device, open the release, expand **Assets**, and download **RTSP-Wall-1.7-release.apk**. GitHub Version 2.0 ships the verified Android build 1.7 (version code 8). [Version 2.0 release and APK](https://github.com/CanticleOfErrors/RTSPViewer-Android/releases/tag/v2.0)
2. Tap the downloaded APK. On Android 8 or newer, if prompted, tap **Settings**, enable **Allow from this source** for the browser or file manager opening the file, then go back. On Android 6 or 7, use **Settings → Security → Unknown sources** or allow the single installation if offered.
3. Tap **Install** or **Update**, then **Open**. Turn the installation permission back off if you enabled it. On Android 8 or newer, search Settings for **Install unknown apps** and select the same browser or file manager. [Android installation guidance](https://developer.android.com/distribute/marketing-tools/alternative-distribution)

Installing over signed 1.6 preserves the saved camera configuration. The release verification covers the APK signature, token privacy, camera sessions during edits, and Android compatibility. [Test results](docs/verification-1.7.md)

## Use the wall

Open **Streams** to configure the first camera. **Connection** takes its name, camera IP address, RTSP port, and stream path. Tap **Next** for optional credentials, audio, and watchdog settings. **Back** returns to the connection fields and keeps your draft. Tap **Add stream** to stage it in the list. Use **Add New Stream** for additional cameras, or tap a name to edit it. **Apply** saves the entire list and wall settings together. Editing a camera replaces only its player. Other feeds keep their RTSP connections, mute selections, and watchdog history. A change to the shared network cache or effective transport reconnects all feeds. **Cancel** on the list discards staged edits. The form supports up to 16 streams and opens one camera editor at a time.

Tap a camera video to focus it. The **‹** and **›** buttons step through configured cameras in order and wrap at either end. The name and position appear between them. Switching cameras keeps each feed’s audio selection, player, and watchdog running. Pinch to zoom from 1× to 4× and drag to pan. **Reset zoom** returns to 1× and **All cameras** returns to the grid. To magnify every tile together, choose **Fullscreen** on the grid and pinch the wall itself. Entering or leaving focus resets that mode’s zoom.

Use **Reconnect if audio stalls** for feeds with audio and clear it for video-only feeds. A positive **Frozen image timeout** enables a separate watchdog for frames that keep arriving with the same image. The image check compares a 48 × 27 view of newly rendered frames. The wall samples at most four tiles in each 250 ms poll, so larger grids have a longer gap between samples. A small timestamp or noise can reset the timeout, and a genuinely static scene can trigger it. **Wall settings** contains transport, cache, startup, retry, worker-stall, and fullscreen options.

The wall disables native LibVLC logging on its own playback engine because connection errors can contain signed camera URLs. Each tile still displays connection and watchdog failures.

Android keeps the screen on while the wall is visible, including while a configured camera reconnects. When you leave the wall, Android resumes its normal screen timeout. A native worker that stops responding consumes its playback slot until cleanup finishes or the process is restarted.

## Audio in the standalone APK

Version 1.5 sends decoded PCM from each LibVLC player to an Android AudioTrack at the decoded sample rate. Android mixes the tracks for the current output device. The renderer accepts mono or stereo PCM and can negotiate 48 kHz if the device rejects the original format. Each reconnect creates a fresh track with a bounded startup buffer. Narrowband cameras often deliver multiple AAC frames together. The wall queues these samples and honors the first presentation deadline before starting the speaker. Muting also silences that camera in Android playback capture. Its decoder and watchdog keep running.

The RTSP forwarder uses the first known RTP clock to translate camera sender-report times to the receiver's initial clock origin. It preserves the shared audio/video time base and reverses the corresponding receiver-report echoes to the camera. Streams with an unknown initial clock retain their original reports. This audio renderer and clock translation ship in the standalone app. The full VLC overlay uses the host player's audio output.

## Camera firewall in the standalone APK

The standalone app opens the Android VPN consent screen before starting playback. Configure numeric unicast IPv4 or IPv6 addresses in **Streams**. Replace any saved hostnames with camera IPs. Audio, video and RTCP travel over the configured RTSP TCP connection. Changing or removing an endpoint closes its existing forwarded connections. Playback, watchdog reconnects and camera authentication all use the same rules.

The foreground VPN captures both IP families for the standalone wall package. A local, authenticated forwarding service opens protected TCP sockets only for the current camera IP and port pairs. It checks RTSP redirects and SDP control URLs before giving them to LibVLC. A camera that redirects to a different endpoint needs its final address entered directly in Streams. DNS forwarding, separate UDP media ports, multicast and IPv6 addresses requiring a scope ID are unsupported.

Only one VPN can operate per Android user or work profile. Approving the wall VPN can replace an existing VPN. Android Settings provides always-on VPN and “Block connections without VPN” on supported devices. System lockdown can also take other apps in that profile offline because only the wall is included in this VPN. [Android per-app and always-on VPN behavior](https://developer.android.com/develop/connectivity/vpn#blocked-connections) Disconnecting the VPN terminates the wall process. Android's VPN routing covers network traffic. Device-local sockets, including the wall's own authenticated loopback connection, are outside that routing boundary. The VPN runs under the wall’s UID and trusts its forwarding code to protect only approved sockets. Containment of arbitrary code execution inside that UID would require an independent enforcement point. The full VLC overlay uses the host VLC package's network policy. The firewall is packaged in the standalone APK.

## Build the standalone APK

The Android 6+ release app declares `INTERNET`, `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_SYSTEM_EXEMPTED`. Its VPN service requires Android’s `BIND_VPN_SERVICE` permission for callers. It disables Android backup. On Android 6 and newer, camera settings are stored in the app’s private no-backup directory and encrypted with an AES-GCM key managed by Android Keystore. Valid legacy configuration in the same app is migrated on first load. The standalone app has a separate app ID from the full VLC debug APK, so enter those cameras in the standalone app’s Streams form. The RTSP backend uses native sockets. Credentials are protected at rest. Plain RTSP still travels unencrypted on the camera network. [Android Keystore guidance](https://developer.android.com/privacy-and-security/cryptography)

Install JDK 21, Gradle 9.6.0, Android SDK Platform 36 and Build Tools 36.0.0. Set `ANDROID_HOME` and run the following from the unpacked source directory.

```sh
cd release
gradle assembleRelease
```

The four prebuilt tunnel libraries are included under `release/src/main/jniLibs`. To reproduce them, set `ANDROID_NDK_HOME` to NDK r28c and run `release/build-tunnel.sh`. It verifies the SHA-256 of the hev-socks5-tunnel 2.20.0 source release and builds for API 23. License notices are in `release/src/main/assets/licenses`.

The four audio bridge libraries are included in the same ABI directories. To reproduce them, set `ANDROID_NDK_HOME` and set `LIBVLC_AAR` to the Maven `org.videolan.android:libvlc-all:3.7.7` AAR (SHA-256 `b48dab96e0e90e34cce3861963500c144a5aadb1b249d501d6a4b104d849e61b`), then run `sh release/build-audio.sh`. The bridge uses LibVLC's public PCM callbacks. Android handles playback without a microphone permission. [LibVLC media-player API](https://videolan.videolan.me/vlc-3.0/group__libvlc__media__player.html) · [Android AudioTrack API](https://developer.android.com/reference/android/media/AudioTrack)

The unsigned APK is in `release/build/outputs/apk/release/`. Sign it with your deployment key using Android Build Tools’ `apksigner`. Updates to an installed copy must use the same signing key as that copy.

## Build into VLC for Android

The overlay targets the VLC Android 3.7.2 phone and tablet app at the revision below. The full VLC build retains VLC’s broader permission set. Open **⋮ → RTSP Wall** to use the integrated screen. [VideoLAN VLC for Android source](https://github.com/videolan/vlc-android)

```sh
git clone https://github.com/videolan/vlc-android.git
git -C vlc-android switch --detach 2066508ddb51b5bec96d72f0ac9c2c80082b3b51
git clone --branch libvlcjni-3.x https://code.videolan.org/videolan/libvlcjni.git vlc-android/libvlcjni
git -C vlc-android/libvlcjni switch --detach 0b8dc65efb203c86a0476bc337ddd99ecf1c0ef6
python3 apply.py vlc-android
cd vlc-android
printf 'sdk.dir=%s\n' "$ANDROID_HOME" | tee local.properties libvlcjni/local.properties
gradle :application:app:assembleDebug
```

The overlay supports older Android versions for unauthenticated feeds. Saving credentials requires Android 6 or newer.
