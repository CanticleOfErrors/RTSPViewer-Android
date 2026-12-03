package org.videolan.vlc.gui.rtspwall;

import android.app.Activity;
import android.content.Context;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ToggleButton;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.interfaces.IMedia;
import org.videolan.libvlc.interfaces.IVLCVout;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class RtspWallActivity extends Activity {
    private static final String TAG = "VlcRtspWall";
    private static final int POLL_MS = 250;
    private static final int SAMPLES_PER_POLL = 4;
    // Capacity covers active, partially initialized, queued, and stuck attempts across activities.
    private static final Semaphore PLAYER_SLOTS = new Semaphore(WallConfig.MAX_STREAMS);
    private static final ThreadPoolExecutor TEARDOWN = new ThreadPoolExecutor(
            4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(WallConfig.MAX_STREAMS));
    private static final ConcurrentLinkedQueue<Attempt> QUARANTINED = new ConcurrentLinkedQueue<>();
    private static final ThreadPoolExecutor STATS = new ThreadPoolExecutor(
            0, 4, 15, TimeUnit.SECONDS, new SynchronousQueue<>());
    private static final int SAMPLE_WIDTH = 48, SAMPLE_HEIGHT = 27;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor();
    private final List<Tile> tiles = new ArrayList<>();
    private volatile long heartbeat = -1, workerTimeout = 45000;
    private long reportedStall = -1; // Monitor thread only.
    private boolean visible, fullscreen;
    // The shared engine uses application context and lives until process exit.
    private static final ExecutorService ENGINE_WORKER = Executors.newSingleThreadExecutor();
    private static volatile LibVLC engine;
    private static volatile boolean engineStarting;
    private static volatile long engineRetryAt;
    private int nextTile;
    private TileGrid grid;
    private ZoomFrame wallViewport;
    private Tile focused;
    private Object zoomBackCallback;
    private TextView title;
    private Button settingsButton, screenButton, backButton, resetButton;
    private LinearLayout stepper;
    private Button previousCamera, nextCamera;
    private TextView cameraPosition, cameraName;
    private TextView empty;
    private WallConfigStore configStore;
    private WallConfig activeConfig;
    private AlertDialog streamEditor;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            long now = SystemClock.uptimeMillis();
            heartbeat = now;
            String block = playbackBlockReason();
            int count = tiles.size();
            for (int i = 0; i < count; i++)
                tiles.get((nextTile + i) % count).poll(now, i < SAMPLES_PER_POLL, block);
            nextTile = count == 0 ? 0 : (nextTile + SAMPLES_PER_POLL - 1) % count;
            ui.postDelayed(this, POLL_MS);
        }
    };

    @Override protected void onCreate(Bundle state) {
        if (Build.VERSION.SDK_INT >= 21) setTheme(android.R.style.Theme_Material_NoActionBar);
        super.onCreate(state);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        createContent();
        configStore = new WallConfigStore(this);
        try {
            applyConfig(configStore.load());
        } catch (FileNotFoundException ignored) {
            // The first launch has no camera configuration.
        } catch (IOException | GeneralSecurityException | IllegalArgumentException error) {
            empty.setText("Open Streams to correct the saved configuration.");
        }
        monitor.scheduleWithFixedDelay(() -> {
            long last = heartbeat;
            if (last >= 0 && SystemClock.uptimeMillis() - last >= workerTimeout && last != reportedStall) {
                reportedStall = last;
                Log.e(TAG, "Wall UI heartbeat stalled");
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        // Initialization starts inside the heartbeat loop so a blocked LibVLC call is observable.
        poll.run();
    }

    @Override protected void onStop() {
        visible = false;
        ui.removeCallbacks(poll);
        for (Tile tile : tiles) tile.suspend();
        heartbeat = -1;
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (streamEditor != null) streamEditor.dismiss();
        if (Build.VERSION.SDK_INT >= 33) setZoomBackCallback(false);
        for (Tile tile : tiles) tile.dispose();
        monitor.shutdownNow();
        super.onDestroy();
    }

    private static void prepareEngine(Context context, long now) {
        if (engineStarting || engine != null || now < engineRetryAt) return;
        engineStarting = true;
        Context application = context.getApplicationContext();
        ENGINE_WORKER.execute(() -> {
            LibVLC candidate = null;
            try {
                // Native errors can include the full RTSP URL, including access tokens.
                candidate = new LibVLC(application, new ArrayList<>(Arrays.asList(
                        "--verbose=-1", "--quiet", "--audio-resampler=soxr", "--stats", "--no-volume-save", "--no-video-title-show")));
                // Warming fontconfig avoids blocking the first video output on the system font scan.
                candidate.buildFontCache();
                engine = candidate;
            } catch (RuntimeException error) {
                engineRetryAt = SystemClock.uptimeMillis() + 5000;
                if (candidate != null) candidate.release();
                Log.w(TAG, "Could not initialize LibVLC");
            } finally {
                engineStarting = false;
            }
        });
    }

    private void createContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        title = new TextView(this);
        title.setText("RTSP Wall");
        title.setTextSize(20);
        title.setPadding(dp(12), 0, 0, 0);
        backButton = button("All cameras");
        backButton.setOnClickListener(view -> focusCamera(null));
        header.addView(backButton);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        settingsButton = button("Streams");
        settingsButton.setOnClickListener(view -> editStreams());
        header.addView(settingsButton);
        resetButton = button("Reset zoom");
        resetButton.setOnClickListener(view -> {
            if (focused == null) wallViewport.reset();
            else focused.viewport.reset();
        });
        header.addView(resetButton);
        screenButton = button("Fullscreen");
        screenButton.setOnClickListener(view -> setFullscreen(!fullscreen));
        header.addView(screenButton);
        root.addView(header);

        addNetworkControls(root);
        FrameLayout content = new FrameLayout(this);
        wallViewport = new ZoomFrame(this);
        grid = new TileGrid();
        wallViewport.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        wallViewport.setTarget(grid);
        content.addView(wallViewport, new FrameLayout.LayoutParams(-1, -1));
        empty = new TextView(this);
        empty.setText("Open Streams to add RTSP feeds.");
        empty.setGravity(Gravity.CENTER);
        content.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        stepper = new LinearLayout(this);
        stepper.setGravity(Gravity.CENTER_VERTICAL);
        stepper.setBackgroundColor(StepperStyle.PANEL);
        stepper.setPadding(dp(12), dp(2), dp(12), dp(2));
        previousCamera = stepButton("‹", "Previous camera", -1);
        stepper.addView(previousCamera, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout caption = new LinearLayout(this);
        caption.setOrientation(LinearLayout.VERTICAL);
        caption.setGravity(Gravity.CENTER);
        cameraName = new TextView(this);
        cameraName.setGravity(Gravity.CENTER);
        cameraName.setSingleLine();
        cameraName.setEllipsize(TextUtils.TruncateAt.END);
        cameraName.setTextSize(16);
        cameraPosition = new TextView(this);
        cameraPosition.setTextSize(12);
        cameraPosition.setTextColor(StepperStyle.MUTED);
        caption.addView(cameraName);
        caption.addView(cameraPosition);
        stepper.addView(caption, new LinearLayout.LayoutParams(0, -2, 1));
        nextCamera = stepButton("›", "Next camera", 1);
        stepper.addView(nextCamera, new LinearLayout.LayoutParams(dp(48), dp(48)));
        root.addView(stepper);
        setContentView(root);
        updateZoomMode();
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        return button;
    }

    private Button stepButton(String glyph, String description, int direction) {
        Button arrow = button(glyph);
        arrow.setTextSize(26);
        arrow.setTextColor(StepperStyle.ACCENT);
        StepperStyle.surface(arrow, StepperStyle.CONTROL, 24, 0);
        arrow.setPadding(0, 0, 0, 0);
        arrow.setContentDescription(description);
        arrow.setOnClickListener(view -> {
            int index = tiles.indexOf(focused), count = tiles.size();
            if (index >= 0 && count > 1)
                focusCamera(tiles.get((index + direction + count) % count));
        });
        return arrow;
    }

    void addNetworkControls(LinearLayout root) {}
    void validateNetworkConfig(WallConfig next) {}
    void networkConfigChanged(WallConfig next) {}
    String playbackBlockReason() { return null; }
    boolean cameraFirewall() { return false; }

    interface CameraAudio {
        void setAudible(boolean audible);
        boolean failed();
        void retire();
        void release();
    }

    CameraAudio createCameraAudio(MediaPlayer player, boolean audible) { return null; }

    private void editStreams() {
        if (streamEditor != null) return;
        streamEditor = new CameraEditor(this, activeConfig, cameraFirewall()).show((text, next) -> {
            validateNetworkConfig(next);
            if (next.sameAs(activeConfig)) return;
            configStore.save(text, next);
            applyConfig(next);
        });
        streamEditor.setOnDismissListener(ignored -> streamEditor = null);
    }

    private void applyConfig(WallConfig next) {
        networkConfigChanged(next);
        WallConfig previous = activeConfig;
        activeConfig = next;
        workerTimeout = next.workerMs;
        boolean keepPlayers = previous != null && previous.cachingMs == next.cachingMs &&
                (cameraFirewall() || previous.tcp == next.tcp);
        List<Tile> unused = new ArrayList<>(tiles);
        tiles.clear();
        for (WallConfig.Stream camera : next.streams) {
            Tile match = null;
            if (keepPlayers) {
                for (int i = 0; i < unused.size(); i++) {
                    if (unused.get(i).camera.sameAs(camera)) {
                        match = unused.remove(i);
                        break;
                    }
                }
            }
            tiles.add(match != null ? match : new Tile(camera));
        }
        if (unused.contains(focused)) focusCamera(null);
        for (Tile tile : unused) {
            tile.dispose();
            grid.removeView(tile.view);
        }
        // Reorder attached children in place. Detaching a TextureView would retire its player.
        for (Tile tile : tiles) {
            if (tile.view.getParent() == null) grid.addView(tile.view);
            else grid.bringChildToFront(tile.view);
        }
        empty.setVisibility(View.GONE);
        if (previous == null || previous.fullscreen != next.fullscreen) setFullscreen(next.fullscreen);
        else updateZoomMode();
    }

    private void setFullscreen(boolean enabled) {
        fullscreen = enabled;
        updateZoomMode();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if (enabled) controller.hide(WindowInsets.Type.systemBars());
                else controller.show(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(enabled ? View.SYSTEM_UI_FLAG_FULLSCREEN |
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY : 0);
        }
    }

    private void focusCamera(Tile selected) {
        if (focused == selected) return;
        focused = selected;
        for (Tile tile : tiles) {
            boolean active = tile == selected;
            tile.view.setBackgroundColor(active ? Color.BLACK : Color.TRANSPARENT);
            tile.view.setClickable(active);
            tile.view.setImportantForAccessibility(selected != null && !active ?
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS :
                    View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            tile.viewport.enableGestures(active);
            tile.viewport.setContentDescription(active ? tile.camera.name + " video" :
                    "Focus " + tile.camera.name);
        }
        grid.requestLayout();
        grid.invalidate();
        updateZoomMode();
    }

    private void updateZoomMode() {
        boolean inFocus = focused != null;
        wallViewport.enableGestures(fullscreen && !inFocus);
        backButton.setVisibility(inFocus ? View.VISIBLE : View.GONE);
        settingsButton.setVisibility(inFocus || fullscreen ? View.GONE : View.VISIBLE);
        resetButton.setVisibility(inFocus || fullscreen ? View.VISIBLE : View.GONE);
        screenButton.setVisibility(inFocus ? View.GONE : View.VISIBLE);
        screenButton.setText(fullscreen ? "Exit fullscreen" : "Fullscreen");
        stepper.setVisibility(inFocus ? View.VISIBLE : View.GONE);
        if (inFocus) {
            cameraName.setText(focused.camera.name);
            cameraPosition.setText((tiles.indexOf(focused) + 1) + " of " + tiles.size());
            previousCamera.setEnabled(tiles.size() > 1);
            nextCamera.setEnabled(tiles.size() > 1);
            previousCamera.setAlpha(tiles.size() > 1 ? 1f : .45f);
            nextCamera.setAlpha(tiles.size() > 1 ? 1f : .45f);
            stepper.announceForAccessibility(focused.camera.name + ", " + cameraPosition.getText());
        }
        if (Build.VERSION.SDK_INT >= 33) setZoomBackCallback(inFocus || fullscreen);
    }

    @android.annotation.TargetApi(33)
    private void setZoomBackCallback(boolean enabled) {
        if (enabled && zoomBackCallback == null) {
            OnBackInvokedCallback callback = this::leaveZoomMode;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            zoomBackCallback = callback;
        } else if (!enabled && zoomBackCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                    (OnBackInvokedCallback) zoomBackCallback);
            zoomBackCallback = null;
        }
    }

    private void leaveZoomMode() {
        if (focused != null) focusCamera(null);
        else if (fullscreen) setFullscreen(false);
    }

    @android.annotation.SuppressLint("GestureBackNavigation") // Android 12 and earlier.
    @Override public void onBackPressed() {
        if (focused != null || fullscreen) leaveZoomMode();
        else super.onBackPressed();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class TileGrid extends ViewGroup {
        private int columns = 1, rows = 1;
        private final int gap = dp(4);

        TileGrid() {
            super(RtspWallActivity.this);
            setChildrenDrawingOrderEnabled(true);
        }

        @Override protected int getChildDrawingOrder(int count, int position) {
            if (focused == null) return position;
            int selected = indexOfChild(focused.view);
            if (selected < 0) return position;
            if (position == count - 1) return selected;
            return position == selected ? count - 1 : position;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
            int count = getChildCount();
            setMeasuredDimension(width, height);
            if (count == 0) return;
            double best = -1;
            for (int c = 1; c <= count; c++) {
                int r = (count + c - 1) / c;
                double tileWidth = (width - (c - 1) * gap) / (double)c;
                double tileHeight = (height - (r - 1) * gap) / (double)r - dp(40);
                double fit = Math.max(0, Math.min(tileWidth, tileHeight * 16 / 9));
                if (fit > best) {
                    best = fit;
                    columns = c;
                    rows = r;
                }
            }
            int usableWidth = Math.max(0, width - gap * (columns - 1));
            int usableHeight = Math.max(0, height - gap * (rows - 1));
            for (int i = 0; i < count; i++) {
                int col = i % columns, row = i / columns;
                int w = usableWidth * (col + 1) / columns - usableWidth * col / columns;
                int h = usableHeight * (row + 1) / rows - usableHeight * row / rows;
                if (focused != null && getChildAt(i) == focused.view) {
                    w = width;
                    h = height;
                }
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int usableWidth = Math.max(0, r - l - gap * (columns - 1));
            int usableHeight = Math.max(0, b - t - gap * (rows - 1));
            for (int i = 0; i < getChildCount(); i++) {
                int col = i % columns, row = i / columns;
                int x = usableWidth * col / columns + col * gap;
                int y = usableHeight * row / rows + row * gap;
                View child = getChildAt(i);
                if (focused != null && child == focused.view) {
                    x = 0;
                    y = 0;
                }
                child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
            }
        }
    }

    private static final class Attempt {
        final PlaybackWatch watch;
        private final Object mediaLock = new Object();
        Media media;
        MediaPlayer player;
        Surface surface;
        CameraAudio audio;
        boolean frameUpdated;
        volatile boolean retired, cleaned;
        private volatile boolean statsInFlight;
        private volatile IMedia.Stats latestStats;
        private IMedia.Stats consumedStats;

        Attempt(PlaybackWatch watch) {
            this.watch = watch;
        }

        void pollStats(long now) {
            IMedia.Stats stats = latestStats;
            if (stats != null && stats != consumedStats) {
                consumedStats = stats;
                watch.progress(now, stats.displayedPictures, stats.decodedAudio);
            }
            if (statsInFlight) return;
            statsInFlight = true;
            try {
                STATS.execute(() -> {
                    try {
                        if (!retired) {
                            synchronized (mediaLock) {
                                if (!retired) latestStats = media.getStats();
                            }
                        }
                    } catch (RuntimeException error) {
                        Log.w(TAG, "Could not read playback statistics");
                    } finally {
                        statsInFlight = false;
                    }
                });
            } catch (RejectedExecutionException busy) {
                statsInFlight = false;
            }
        }

        void cleanup() {
            try {
                synchronized (mediaLock) {
                    if (player != null) {
                        try {
                            player.stop();
                        } catch (RuntimeException error) {
                            Log.w(TAG, "Player stop failed; attempting release");
                        }
                        player.release();
                        if (audio != null) audio.release();
                    }
                    // If release above fails, retain the producer and its owner in quarantine.
                    try {
                        if (media != null) media.release();
                    } finally {
                        if (surface != null) surface.release();
                    }
                }
                PLAYER_SLOTS.release();
                cleaned = true;
            } catch (RuntimeException error) {
                QUARANTINED.add(this);
                Log.e(TAG, "Player cleanup failed; its playback slot remains unavailable");
            }
        }
    }

    private final class Tile implements TextureView.SurfaceTextureListener {
        final WallConfig.Stream camera;
        final LinearLayout view = new LinearLayout(RtspWallActivity.this);
        final TextView state = new TextView(RtspWallActivity.this);
        final TextureView video = new TextureView(RtspWallActivity.this);
        final ZoomFrame viewport = new ZoomFrame(RtspWallActivity.this);
        final FrameLayout image = new FrameLayout(RtspWallActivity.this);
        final Bitmap sample;
        final int[] pixels;
        Attempt attempt;
        Attempt retiring;
        boolean audible, disposed, fitPending;
        long retryAt, retryMs = 1000, retiringSince;
        double aspect = 16.0 / 9;

        Tile(WallConfig.Stream camera) {
            this.camera = camera;
            audible = camera.audio;
            sample = camera.imageFreezeMs == 0 ? null :
                    Bitmap.createBitmap(SAMPLE_WIDTH, SAMPLE_HEIGHT, Bitmap.Config.ARGB_8888);
            pixels = sample == null ? null : new int[SAMPLE_WIDTH * SAMPLE_HEIGHT];
            view.setOrientation(LinearLayout.VERTICAL);
            LinearLayout bar = new LinearLayout(RtspWallActivity.this);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout labels = new LinearLayout(RtspWallActivity.this);
            labels.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(RtspWallActivity.this);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setText(camera.name);
            state.setSingleLine();
            state.setEllipsize(TextUtils.TruncateAt.END);
            state.setText("Connecting");
            labels.addView(name);
            labels.addView(state);
            bar.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            ToggleButton audio = new ToggleButton(RtspWallActivity.this);
            audio.setTextOn("Sound");
            audio.setTextOff("Muted");
            audio.setPadding(dp(2), 0, dp(2), 0);
            audio.setChecked(audible);
            audio.setContentDescription("Audio for " + camera.name);
            audio.setOnCheckedChangeListener((button, checked) -> {
                audible = checked;
                if (attempt != null) setSound(attempt);
            });
            bar.addView(audio, new LinearLayout.LayoutParams(dp(66), dp(40)));
            view.addView(bar, new LinearLayout.LayoutParams(-1, dp(40)));
            video.setSurfaceTextureListener(this);
            image.addView(video, new FrameLayout.LayoutParams(-1, -1));
            viewport.addView(image, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            viewport.setTarget(image);
            viewport.setContentDescription("Focus " + camera.name);
            viewport.setOnClickListener(ignored -> {
                if (focused == null) focusCamera(this);
            });
            viewport.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> queueVideoFit());
            view.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        }

        void poll(long now, boolean canSample, String block) {
            if (block != null) {
                if (attempt != null) suspend();
                setState(block);
                return;
            }
            if (retiring != null && retiring.cleaned) retiring = null;
            if (retiring != null) {
                if (now - retiringSince >= activeConfig.workerMs &&
                        !"Worker stalled".contentEquals(state.getText())) {
                    state.setText("Worker stalled");
                    Log.e(TAG, "A wall player's teardown stalled");
                }
                return;
            }
            if (attempt == null) {
                if (visible && !disposed && video.isAvailable() && now >= retryAt) start(now);
                return;
            }
            Attempt current = attempt;
            if (current.audio != null && current.audio.failed()) {
                retry("Audio output unavailable");
                return;
            }
            current.pollStats(now);
            if (canSample && sample != null && current.frameUpdated && video.isAvailable()) {
                current.frameUpdated = false;
                if (video.getBitmap(sample) != null) {
                    sample.getPixels(pixels, 0, SAMPLE_WIDTH, 0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT);
                    current.watch.image(now, pixels);
                }
            }
            if (current.watch.isLive()) {
                setState("Live");
                retryMs = 1000;
            }
            String failure = current.watch.failure(now, activeConfig);
            if (failure != null) retry(failure);
        }

        private void start(long now) {
            SurfaceTexture texture = video.getSurfaceTexture();
            if (texture == null) return;
            LibVLC playbackEngine = engine;
            if (playbackEngine == null) {
                setState("Preparing VLC");
                prepareEngine(RtspWallActivity.this, now);
                return;
            }
            if (!PLAYER_SLOTS.tryAcquire()) {
                setState("Waiting for playback capacity");
                return;
            }
            setState("Connecting");
            Attempt current = new Attempt(new PlaybackWatch(now, camera));
            attempt = current;
            try {
                current.media = new Media(playbackEngine, Uri.parse(camera.url));
                current.media.addOption(":network-caching=" + activeConfig.cachingMs);
                if (!camera.username.isEmpty()) {
                    current.media.addOption(":rtsp-user=" + camera.username);
                    current.media.addOption(":rtsp-pwd=" + camera.password);
                }
                current.media.addOption((cameraFirewall() || activeConfig.tcp) ? ":rtsp-tcp" : ":no-rtsp-tcp");
                current.media.setHWDecoderEnabled(true, false);
                MediaPlayer player = new MediaPlayer(playbackEngine);
                current.player = player;
                current.audio = createCameraAudio(player, audible);
                player.setMedia(current.media);
                player.setEventListener(event -> {
                    if (attempt != current) return;
                    if (event.type == MediaPlayer.Event.Playing) setSound(current);
                    if (event.type == MediaPlayer.Event.EndReached ||
                            event.type == MediaPlayer.Event.EncounteredError ||
                            event.type == MediaPlayer.Event.Stopped) retry("Playback ended");
                });
                IVLCVout output = player.getVLCVout();
                current.surface = new Surface(texture);
                output.setVideoSurface(current.surface, null);
                output.attachViews((vout, w, h, visibleW, visibleH, sarNum, sarDen) -> {
                    if (attempt != current || visibleW <= 0 || visibleH <= 0) return;
                    double pixelRatio = sarNum > 0 && sarDen > 0 ? (double)sarNum / sarDen : 1;
                    aspect = (double)visibleW / visibleH * pixelRatio;
                    queueVideoFit();
                });
                output.setWindowSize(Math.max(1, video.getWidth()), Math.max(1, video.getHeight()));
                setSound(current);
                player.play();
            } catch (RuntimeException error) {
                retry("Playback unavailable");
            }
        }

        private void setSound(Attempt current) {
            if (current.audio != null) current.audio.setAudible(audible);
            else current.player.setVolume(audible ? 100 : 0);
        }

        private void retry(String reason) {
            setState(reason + " · retrying");
            retryAt = SystemClock.uptimeMillis() + retryMs;
            retryMs = Math.min(retryMs * 2, activeConfig.retryMaxMs);
            retire();
        }

        private void setState(String text) {
            if (!text.contentEquals(state.getText())) state.setText(text);
        }

        private void queueVideoFit() {
            if (fitPending || disposed) return;
            fitPending = true;
            viewport.post(() -> {
                fitPending = false;
                if (!disposed) fitVideo();
            });
        }

        private void fitVideo() {
            int availableW = viewport.getWidth(), availableH = viewport.getHeight();
            if (availableW <= 0 || availableH <= 0) return;
            int w = Math.max(1, Math.min(availableW, (int)Math.round(availableH * aspect)));
            int h = Math.max(1, Math.min(availableH, (int)Math.round(availableW / aspect)));
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) image.getLayoutParams();
            if (params.width == w && params.height == h) return;
            image.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        }

        private void retire() {
            Attempt old = attempt;
            if (old == null) return;
            attempt = null;
            retiring = old;
            retiringSince = SystemClock.uptimeMillis();
            old.retired = true;
            if (old.audio != null) old.audio.retire();
            try {
                if (old.player != null) {
                    old.player.setEventListener(null);
                    IVLCVout output = old.player.getVLCVout();
                    if (output.areViewsAttached()) output.detachViews();
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not detach the retiring player's views");
            } finally {
                // Every task owns a slot until it exits, so the queue cannot overflow.
                TEARDOWN.execute(old::cleanup);
            }
        }

        void suspend() {
            retire();
            retryAt = 0;
            retryMs = 1000;
        }

        void dispose() {
            disposed = true;
            suspend();
            video.setSurfaceTextureListener(null);
            if (sample != null) sample.recycle();
        }

        @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {}

        @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int w, int h) {
            if (attempt != null) {
                attempt.player.getVLCVout().setWindowSize(w, h);
                attempt.watch.resetImage();
                attempt.frameUpdated = false;
            }
        }

        @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
            retire();
            return true;
        }

        @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
            if (attempt != null) attempt.frameUpdated = true;
        }
    }
}
