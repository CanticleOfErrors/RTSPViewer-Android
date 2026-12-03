package org.videolan.vlc.gui.rtspwall;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class WallConfig {
    static final int MAX_STREAMS = 16;
    static final int MAX_CONFIG_LENGTH = 32768;

    static WallConfig defaults() {
        return new WallConfig(Collections.emptyList(), new Settings());
    }

    final List<Stream> streams;
    final long startupMs, freezeMs, retryMaxMs, workerMs;
    final int cachingMs;
    final boolean tcp, fullscreen;

    private WallConfig(List<Stream> streams, Settings settings) {
        this.streams = Collections.unmodifiableList(streams);
        startupMs = settings.startup * 1000L;
        freezeMs = settings.freeze * 1000L;
        retryMaxMs = settings.retryMax * 1000L;
        workerMs = settings.worker * 1000L;
        cachingMs = settings.caching;
        tcp = settings.tcp;
        fullscreen = settings.fullscreen;
    }

    static final class Stream {
        final String name;
        String url;
        String username = "", password = "";
        boolean audio, watchAudio = true;
        long imageFreezeMs;

        Stream(String name, boolean audio) {
            this.name = name;
            this.audio = audio;
        }

        boolean sameAs(Stream other) {
            return name.equals(other.name) && url.equals(other.url) &&
                    username.equals(other.username) && password.equals(other.password) &&
                    audio == other.audio && watchAudio == other.watchAudio && imageFreezeMs == other.imageFreezeMs;
        }
    }

    private static final class Settings {
        int startup = 20, freeze = 8, retryMax = 30, worker = 45, caching = 1000;
        boolean tcp = true, fullscreen;
    }

    static WallConfig parse(String text) {
        if (text.length() > MAX_CONFIG_LENGTH)
            throw new IllegalArgumentException("Configuration exceeds 32,768 characters");
        Settings settings = new Settings();
        List<Stream> streams = new ArrayList<>();
        Set<String> sections = new HashSet<>();
        Set<String> keys = new HashSet<>();
        Stream stream = null;
        boolean inWall = false;
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue;
            try {
                if (line.startsWith("[") && line.endsWith("]")) {
                    String section = line.substring(1, line.length() - 1);
                    if (!sections.add(section)) throw new IllegalArgumentException("Duplicate section");
                    keys.clear();
                    inWall = section.equals("wall");
                    stream = null;
                    if (!inWall) {
                        if (!section.startsWith("stream ") || section.substring(7).trim().isEmpty())
                            throw new IllegalArgumentException("Expected [wall] or [stream NAME]");
                        if (streams.size() == MAX_STREAMS)
                            throw new IllegalArgumentException("At most 16 streams are supported");
                        stream = new Stream(section.substring(7).trim(), streams.isEmpty());
                        streams.add(stream);
                    }
                    continue;
                }

                int equals = line.indexOf('=');
                if (equals < 1 || (!inWall && stream == null))
                    throw new IllegalArgumentException("Expected key=value inside a section");
                String key = line.substring(0, equals).trim();
                String value = line.substring(equals + 1).trim();
                if (!keys.add(key)) throw new IllegalArgumentException("Duplicate setting");
                if (inWall) readWall(settings, key, value);
                else readStream(stream, key, value);
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("Line " + (i + 1) + ". " + error.getMessage());
            }
        }
        if (streams.isEmpty()) throw new IllegalArgumentException("Add at least one [stream NAME]");
        for (Stream camera : streams)
            if (camera.url == null) throw new IllegalArgumentException("Each stream requires a URL");
        return new WallConfig(streams, settings);
    }

    private static void readWall(Settings settings, String key, String value) {
        switch (key) {
            case "startup_seconds": settings.startup = number(value, 1, 3600); break;
            case "freeze_seconds": settings.freeze = number(value, 1, 3600); break;
            case "retry_max_seconds": settings.retryMax = number(value, 1, 3600); break;
            case "worker_seconds": settings.worker = number(value, 5, 3600); break;
            case "network_caching_ms": settings.caching = number(value, 0, 60000); break;
            case "rtsp_tcp": settings.tcp = bool(value); break;
            case "fullscreen": settings.fullscreen = bool(value); break;
            default: throw new IllegalArgumentException("Unknown wall setting");
        }
    }

    private static void readStream(Stream stream, String key, String value) {
        switch (key) {
            case "url":
                URI uri;
                try {
                    uri = URI.create(value);
                } catch (IllegalArgumentException error) {
                    throw new IllegalArgumentException("Expected an rtsp:// URL with a host");
                }
                if (!"rtsp".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                        uri.getPort() == 0 || uri.getPort() > 65535)
                    throw new IllegalArgumentException("Expected an rtsp:// URL with a host and valid port");
                String userInfo = uri.getRawUserInfo();
                if (userInfo == null) {
                    stream.url = value;
                } else {
                    int colon = userInfo.indexOf(':');
                    stream.username = decode(colon < 0 ? userInfo : userInfo.substring(0, colon));
                    stream.password = colon < 0 ? "" : decode(userInfo.substring(colon + 1));
                    checkCredentials(stream.username, stream.password);
                    String authority = uri.getRawAuthority();
                    stream.url = "rtsp://" + authority.substring(userInfo.length() + 1) + suffix(uri);
                }
                break;
            case "audio": stream.audio = bool(value); break;
            case "watch_audio": stream.watchAudio = bool(value); break;
            case "image_freeze_seconds": stream.imageFreezeMs = number(value, 0, 3600) * 1000L; break;
            default: throw new IllegalArgumentException("Unknown stream setting");
        }
    }

    static String cameraUrl(String host, String port, String path, String username, String password) {
        int portNumber = number(port, 1, 65535);
        checkCredentials(username, password);
        if (host.isEmpty()) throw new IllegalArgumentException("Enter an IP address or hostname");
        if (!path.isEmpty() && !path.startsWith("/") && !path.startsWith("?"))
            throw new IllegalArgumentException("Stream path must begin with / or ?");
        try {
            URI authority = new URI("rtsp", null, host, portNumber, null, null, null);
            if (authority.getHost() == null || authority.getRawUserInfo() != null ||
                    authority.getPort() != portNumber || !authority.getRawPath().isEmpty() ||
                    authority.getRawQuery() != null || authority.getRawFragment() != null)
                throw new URISyntaxException("", "Invalid host");
            URI endpoint = URI.create(new URI(authority.toString() + path).toASCIIString());
            return withCredentials(endpoint.toASCIIString(), username, password);
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException("Check the camera address and stream path");
        }
    }

    static String withCredentials(String url, String username, String password) {
        checkCredentials(username, password);
        if (username.isEmpty()) return url;
        URI endpoint = URI.create(url);
        return "rtsp://" + encode(username) + ":" + encode(password) + "@" +
                endpoint.getRawAuthority() + suffix(endpoint);
    }

    static String suffix(URI uri) {
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
        String fragment = uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment();
        return path + query + fragment;
    }

    private static void checkCredentials(String username, String password) {
        if (username.isEmpty() && !password.isEmpty())
            throw new IllegalArgumentException("Enter a username for this password");
        for (String credential : new String[] {username, password})
            for (int i = 0; i < credential.length(); i++)
                if (Character.isISOControl(credential.charAt(i)))
                    throw new IllegalArgumentException("Credentials must be single-line text");
    }

    private static String decode(String text) {
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String encode(String text) {
        try {
            return URLEncoder.encode(text, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    boolean sameAs(WallConfig other) {
        if (other == null || startupMs != other.startupMs || freezeMs != other.freezeMs ||
                retryMaxMs != other.retryMaxMs || workerMs != other.workerMs ||
                cachingMs != other.cachingMs || tcp != other.tcp || fullscreen != other.fullscreen ||
                streams.size() != other.streams.size())
            return false;
        for (int i = 0; i < streams.size(); i++) {
            if (!streams.get(i).sameAs(other.streams.get(i))) return false;
        }
        return true;
    }

    private static boolean bool(String value) {
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw new IllegalArgumentException("Expected true or false");
    }

    private static int number(String value, int minimum, int maximum) {
        try {
            int number = Integer.parseInt(value);
            if (number >= minimum && number <= maximum) return number;
        } catch (NumberFormatException ignored) {
            // Use the same message for invalid integers and out-of-range values.
        }
        throw new IllegalArgumentException("Expected an integer from " + minimum + " to " + maximum);
    }
}
