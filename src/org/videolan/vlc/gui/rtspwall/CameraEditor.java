package org.videolan.vlc.gui.rtspwall;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;

/** Edits one camera at a time. Only Apply commits the staged stream list and wall settings. */
final class CameraEditor {
    interface SaveListener {
        void save(String text, WallConfig config) throws IOException, GeneralSecurityException;
    }

    private static final int ACCENT = StepperStyle.ACCENT, SECONDARY = StepperStyle.MUTED;
    private static final int TEXT = InputType.TYPE_CLASS_TEXT;
    private static final int URL = TEXT | InputType.TYPE_TEXT_VARIATION_URI;
    private final RtspWallActivity activity;
    private final boolean firewall;
    private final List<WallConfig.Stream> streams = new ArrayList<>();
    private final LinearLayout body, content;
    private final ScrollView scroll;
    private final TextView error;
    private WallConfig wall;
    private Draft draft;
    private int editing;
    private AlertDialog dialog;
    private SaveListener listener;
    private Runnable back;

    CameraEditor(RtspWallActivity activity, WallConfig current, boolean firewall) {
        this.activity = activity;
        this.firewall = firewall;
        wall = current == null ? WallConfig.defaults() : current;
        streams.addAll(wall.streams);
        body = column();
        body.setPadding(dp(20), dp(4), dp(20), 0);
        body.setFocusableInTouchMode(true);
        scroll = new ScrollView(activity);
        content = column();
        scroll.addView(content);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        error = new TextView(activity);
        error.setTextColor(0xffffb4a9);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT)
            error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(error);
    }

    AlertDialog show(SaveListener listener) {
        this.listener = listener;
        dialog = new AlertDialog.Builder(activity).setTitle("Streams").setView(body)
                .setNeutralButton("Remove", null).setNegativeButton("Back", null)
                .setPositiveButton("Next", null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE |
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnShowListener(ignored -> {
            if (streams.isEmpty()) edit(-1); else showList();
            if (Build.VERSION.SDK_INT >= 33) installBackCallback();
        });
        dialog.setOnKeyListener((ignored, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK || Build.VERSION.SDK_INT >= 33) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) back.run();
            return true;
        });
        dialog.show();
        return dialog;
    }

    @android.annotation.TargetApi(33)
    private void installBackCallback() {
        android.window.OnBackInvokedDispatcher dispatcher = dialog.getOnBackInvokedDispatcher();
        android.window.OnBackInvokedCallback callback = () -> back.run();
        dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
        body.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) {
                dispatcher.unregisterOnBackInvokedCallback(callback);
                view.removeOnAttachStateChangeListener(this);
            }
        });
    }

    private void page(String title, String step) {
        InputMethodManager ime = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (ime != null) ime.hideSoftInputFromWindow(body.getWindowToken(), 0);
        body.requestFocus();
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        error.setVisibility(View.GONE);
        dialog.setTitle(title);
        action(AlertDialog.BUTTON_NEUTRAL, null, null);
        if (step != null) {
            TextView text = label(step, 14, ACCENT);
            text.setPadding(0, dp(4), 0, dp(8));
            content.addView(text);
        }
    }

    private void action(int which, String caption, Runnable run) {
        Button b = dialog.getButton(which);
        b.setAllCaps(false);
        boolean primary = which == AlertDialog.BUTTON_POSITIVE;
        b.setTextColor(primary ? 0xff342015 : SECONDARY);
        if (primary) StepperStyle.surface(b, ACCENT, 10, 0);
        b.setVisibility(run == null ? View.GONE : View.VISIBLE);
        b.setText(caption);
        b.setOnClickListener(run == null ? null : v -> {
            error.setVisibility(View.GONE);
            try {
                run.run();
            } catch (IllegalArgumentException invalid) {
                showError(invalid.getMessage());
            }
        });
    }

    private void showError(String message) {
        error.setText(message);
        error.setVisibility(View.VISIBLE);
    }

    private void showList() {
        draft = null;
        page("Streams", null);
        for (int i = 0; i < streams.size(); i++) {
            final int index = i;
            WallConfig.Stream stream = streams.get(i);
            URI uri = URI.create(stream.url);
            Button row = listButton(stream.name + "\n" + uri.getHost() + " · " + port(uri),
                    () -> edit(index));
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setMaxLines(2);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setContentDescription("Edit " + stream.name);
        }
        Button add = listButton("Add New Stream", () -> edit(-1));
        add.setTextColor(ACCENT);
        add.setEnabled(streams.size() < WallConfig.MAX_STREAMS);
        listButton("Wall settings", this::wallSettings);
        back = dialog::cancel;
        action(AlertDialog.BUTTON_NEGATIVE, "Cancel", back);
        action(AlertDialog.BUTTON_POSITIVE, "Apply", () -> {
            String text = serialize(wallSection(wall));
            WallConfig next = WallConfig.parse(text);
            try {
                listener.save(text, next);
                dialog.dismiss();
            } catch (IOException | GeneralSecurityException unavailable) {
                showError("Could not securely save the camera configuration");
            }
        });
    }

    private void edit(int index) {
        editing = index;
        draft = new Draft(index < 0 ? null : streams.get(index), streams.isEmpty());
        connection();
    }

    private String editTitle() { return editing < 0 ? "New stream" : "Edit stream"; }

    private void connection() {
        page(editTitle(), "1 of 2  ·  Connection");
        EditText name = field(content, "Camera name", "Entrance", draft.name, TEXT, 96);
        LinearLayout endpoint = new LinearLayout(activity);
        content.addView(endpoint);
        LinearLayout address = column(), portGroup = column();
        endpoint.addView(address, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams portSize = new LinearLayout.LayoutParams(dp(82), -2);
        portSize.leftMargin = dp(8);
        endpoint.addView(portGroup, portSize);
        EditText host = field(address, firewall ? "Camera IP address" : "IP address or hostname",
                "192.0.2.31", draft.host, URL, 253);
        EditText portField = amount(portGroup, "RTSP port", draft.port);
        EditText path = field(content, "Stream path", "/live", draft.path, URL, 2048);
        back = () -> { if (streams.isEmpty()) dialog.cancel(); else showList(); };
        action(AlertDialog.BUTTON_NEGATIVE, "Cancel", back);
        if (editing >= 0 && streams.size() > 1)
            action(AlertDialog.BUTTON_NEUTRAL, "Remove", () -> { streams.remove(editing); showList(); });
        action(AlertDialog.BUTTON_POSITIVE, "Next", () -> {
            draft.name = value(name).trim();
            draft.host = value(host).trim();
            draft.port = value(portField).trim();
            draft.path = value(path).trim();
            if (draft.name.isEmpty()) draft.name = "Camera " + (editing < 0 ? streams.size()+1 : editing+1);
            if (draft.name.indexOf('[') >= 0 || draft.name.indexOf(']') >= 0 ||
                    draft.name.indexOf('\r') >= 0 || draft.name.indexOf('\n') >= 0)
                throw new IllegalArgumentException("Enter a camera name without brackets or line breaks");
            for (int i = 0; i < streams.size(); i++)
                if (i != editing && streams.get(i).name.equals(draft.name))
                    throw new IllegalArgumentException("Another stream already uses this camera name");
            String url = WallConfig.cameraUrl(draft.host, draft.port, draft.path, "", "");
            // Preserve an existing implicit port or URL spelling on a credentials-only edit.
            if (editing >= 0) {
                String original = streams.get(editing).url;
                URI uri = URI.create(original);
                if (uri.getHost().equals(draft.host) && port(uri).equals(draft.port) &&
                        WallConfig.suffix(uri).equals(draft.path)) url = original;
            }
            draft.url = url;
            activity.validateNetworkConfig(WallConfig.parse("[stream " + draft.name + "]\nurl=" + url));
            playback();
        });
    }

    private void playback() {
        page(editTitle(), "2 of 2  ·  Credentials & playback");
        EditText username = field(content, "Username", "Optional", draft.username, TEXT, 256);
        EditText password = field(content, "Password", "Optional", draft.password,
                TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 512);
        CheckBox audio = checkbox("Play audio", draft.audio);
        CheckBox watch = checkbox("Reconnect if audio stalls", draft.watch);
        EditText timeout = amount(content, "Frozen image timeout (seconds, 0 disables)", draft.timeout);
        Runnable collect = () -> {
            draft.username = value(username);
            draft.password = value(password);
            draft.audio = audio.isChecked();
            draft.watch = watch.isChecked();
            draft.timeout = value(timeout).trim();
        };
        back = () -> { collect.run(); connection(); };
        action(AlertDialog.BUTTON_NEGATIVE, "Back", back);
        action(AlertDialog.BUTTON_POSITIVE, editing < 0 ? "Add stream" : "Save changes", () -> {
            collect.run();
            StringBuilder text = new StringBuilder("[stream ").append(draft.name).append("]\n");
            setting(text, "url", WallConfig.withCredentials(draft.url, draft.username, draft.password));
            setting(text, "audio", draft.audio);
            setting(text, "watch_audio", draft.watch);
            setting(text, "image_freeze_seconds", draft.timeout);
            WallConfig.Stream stream = WallConfig.parse(text.toString()).streams.get(0);
            if (editing < 0) streams.add(stream); else streams.set(editing, stream);
            showList();
        });
    }

    private void wallSettings() {
        page("Wall settings", null);
        EditText startup = amount(content, "Startup timeout (seconds)", Long.toString(wall.startupMs / 1000));
        EditText freeze = amount(content, "Transport freeze timeout (seconds)", Long.toString(wall.freezeMs / 1000));
        EditText retry = amount(content, "Maximum reconnect delay (seconds)", Long.toString(wall.retryMaxMs / 1000));
        EditText worker = amount(content, "Worker stall timeout (seconds)", Long.toString(wall.workerMs / 1000));
        EditText cache = amount(content, "Network cache (milliseconds)", Integer.toString(wall.cachingMs));
        CheckBox tcp = checkbox("Use RTP over RTSP/TCP", firewall || wall.tcp);
        if (firewall) tcp.setVisibility(View.GONE);
        CheckBox fullscreen = checkbox("Start fullscreen", wall.fullscreen);
        back = this::showList;
        action(AlertDialog.BUTTON_NEGATIVE, "Cancel", back);
        action(AlertDialog.BUTTON_POSITIVE, "Save changes", () -> {
            StringBuilder section = new StringBuilder("[wall]\n");
            setting(section, "startup_seconds", value(startup));
            setting(section, "freeze_seconds", value(freeze));
            setting(section, "retry_max_seconds", value(retry));
            setting(section, "worker_seconds", value(worker));
            setting(section, "network_caching_ms", value(cache));
            setting(section, "rtsp_tcp", tcp.isChecked());
            setting(section, "fullscreen", fullscreen.isChecked());
            wall = WallConfig.parse(serialize(section));
            showList();
        });
    }

    private StringBuilder wallSection(WallConfig config) {
        StringBuilder text = new StringBuilder("[wall]\n");
        setting(text, "startup_seconds", config.startupMs / 1000);
        setting(text, "freeze_seconds", config.freezeMs / 1000);
        setting(text, "retry_max_seconds", config.retryMaxMs / 1000);
        setting(text, "worker_seconds", config.workerMs / 1000);
        setting(text, "network_caching_ms", config.cachingMs);
        setting(text, "rtsp_tcp", firewall || config.tcp);
        setting(text, "fullscreen", config.fullscreen);
        return text;
    }

    private String serialize(StringBuilder text) {
        for (WallConfig.Stream stream : streams) {
            text.append("\n[stream ").append(stream.name).append("]\n");
            setting(text, "url", WallConfig.withCredentials(stream.url, stream.username, stream.password));
            setting(text, "audio", stream.audio);
            setting(text, "watch_audio", stream.watchAudio);
            setting(text, "image_freeze_seconds", stream.imageFreezeMs / 1000);
        }
        return text.toString();
    }

    private static final class Draft {
        String name = "", host = "", port = "554", path = "/live", username = "", password = "", timeout = "0", url;
        boolean audio, watch = true;
        Draft(WallConfig.Stream stream, boolean first) {
            audio = first;
            if (stream == null) return;
            URI uri = URI.create(stream.url);
            name = stream.name;
            host = uri.getHost();
            port = port(uri);
            path = WallConfig.suffix(uri);
            username = stream.username;
            password = stream.password;
            audio = stream.audio;
            watch = stream.watchAudio;
            timeout = Long.toString(stream.imageFreezeMs / 1000);
        }
    }

    private static String port(URI uri) { return Integer.toString(uri.getPort() < 0 ? 554 : uri.getPort()); }

    private EditText amount(LinearLayout parent, String label, String initial) {
        return field(parent, label, "", initial, InputType.TYPE_CLASS_NUMBER, 5);
    }

    private EditText field(LinearLayout parent, String label, String hint, String initial, int type, int max) {
        TextView caption = label(label, 13, SECONDARY);
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(caption);
        EditText input = new EditText(activity);
        input.setContentDescription(label);
        input.setSingleLine(true);
        input.setInputType(type | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint(hint);
        input.setText(initial);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(Math.max(initial.length(), max))});
        input.setSaveEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        StepperStyle.surface(input, StepperStyle.PANEL, 8, StepperStyle.BORDER);
        input.setPadding(dp(10), dp(6), dp(10), dp(6));
        input.setMinHeight(dp(48));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.topMargin = dp(3);
        size.bottomMargin = dp(8);
        parent.addView(input, size);
        return input;
    }

    private CheckBox checkbox(String label, boolean checked) {
        CheckBox box = new CheckBox(activity);
        box.setText(label);
        box.setChecked(checked);
        content.addView(box);
        return box;
    }

    private Button listButton(String text, Runnable action) {
        Button button = new Button(activity);
        button.setText(text);
        button.setAllCaps(false);
        StepperStyle.surface(button, StepperStyle.CONTROL, 8, 0);
        button.setPadding(dp(12), dp(6), dp(12), dp(6));
        button.setMinHeight(dp(48));
        button.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(-1, -2);
        row.bottomMargin = dp(6);
        content.addView(button, row);
        return button;
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(activity);
        label.setText(text);
        label.setTextColor(color);
        label.setTextSize(size);
        return label;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private int dp(int pixels) {
        return Math.round(pixels * activity.getResources().getDisplayMetrics().density);
    }

    private static String value(EditText field) { return field.getText().toString(); }

    private static void setting(StringBuilder result, String name, Object value) {
        result.append(name).append('=').append(value).append('\n');
    }
}
