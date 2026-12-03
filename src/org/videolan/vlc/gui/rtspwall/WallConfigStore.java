package org.videolan.vlc.gui.rtspwall;

import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** App-private, size-bounded storage for the wall configuration. */
final class WallConfigStore {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_BYTES = WallConfig.MAX_CONFIG_LENGTH * 4;
    private final AtomicFile legacy;
    private final AtomicFile encrypted;

    WallConfigStore(Context context) {
        File directory = Build.VERSION.SDK_INT >= 21 ?
                context.getNoBackupFilesDir() : context.getFilesDir();
        legacy = new AtomicFile(new File(directory, "rtsp-wall.ini"));
        encrypted = new AtomicFile(new File(directory, "rtsp-wall.enc"));
    }

    WallConfig load() throws IOException, GeneralSecurityException {
        if (Build.VERSION.SDK_INT >= 23) {
            byte[] bytes;
            try {
                bytes = read(encrypted, MAX_BYTES + 64);
            } catch (FileNotFoundException missing) {
                String text = decodeText(read(legacy, MAX_BYTES));
                WallConfig config = WallConfig.parse(text);
                save(text, config);
                return config;
            }
            return WallConfig.parse(decodeText(Encrypted.decode(bytes)));
        }
        return WallConfig.parse(decodeText(read(legacy, MAX_BYTES)));
    }

    void save(String text, WallConfig config) throws IOException, GeneralSecurityException {
        byte[] data = text.getBytes(UTF8);
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                write(encrypted, Encrypted.encode(data));
                legacy.delete();
            } else {
                for (WallConfig.Stream stream : config.streams)
                    if (!stream.username.isEmpty())
                        throw new IOException("Saving credentials requires Android 6 or newer");
                write(legacy, data);
            }
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    private static String decodeText(byte[] plain) {
        try {
            return new String(plain, UTF8);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private static byte[] read(AtomicFile file, int limit) throws IOException {
        try (FileInputStream source = file.openRead();
             ByteArrayOutputStream result = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[4096];
            int count;
            while ((count = source.read(bytes)) != -1) {
                if (count > limit - result.size())
                    throw new IOException("Stream configuration exceeds the storage limit");
                result.write(bytes, 0, count);
            }
            return result.toByteArray();
        }
    }

    private static void write(AtomicFile file, byte[] bytes) throws IOException {
        FileOutputStream sink = file.startWrite();
        try {
            sink.write(bytes);
            file.finishWrite(sink);
        } catch (IOException error) {
            file.failWrite(sink);
            throw error;
        }
    }

    @android.annotation.TargetApi(23)
    private static final class Encrypted {
        private static final String ALIAS = "rtsp-wall-configuration-v1";
        private static final String TRANSFORMATION = "AES/GCM/NoPadding";
        private static final byte[] HEADER = {'R', 'T', 'W', 1};
        private static final int IV_BYTES = 12;
        private static final int TAG_BITS = 128;

        private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
            KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
            keys.load(null);
            SecretKey existing = (SecretKey) keys.getKey(ALIAS, null);
            if (existing != null) return existing;
            if (!create) throw new GeneralSecurityException("Configuration key unavailable");
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return generator.generateKey();
        }

        static byte[] encode(byte[] plain) throws GeneralSecurityException, IOException {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            byte[] iv = cipher.getIV();
            if (iv.length != IV_BYTES) throw new GeneralSecurityException("Unexpected GCM IV length");
            cipher.updateAAD(HEADER);
            byte[] ciphertext = cipher.doFinal(plain);
            byte[] result = new byte[HEADER.length + IV_BYTES + ciphertext.length];
            System.arraycopy(HEADER, 0, result, 0, HEADER.length);
            System.arraycopy(iv, 0, result, HEADER.length, IV_BYTES);
            System.arraycopy(ciphertext, 0, result, HEADER.length + IV_BYTES, ciphertext.length);
            return result;
        }

        static byte[] decode(byte[] bytes) throws GeneralSecurityException, IOException {
            int start = HEADER.length + IV_BYTES;
            if (bytes.length < start + TAG_BITS / 8 ||
                    !Arrays.equals(HEADER, Arrays.copyOf(bytes, HEADER.length)))
                throw new GeneralSecurityException("Unsupported configuration format");
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key(false),
                    new GCMParameterSpec(TAG_BITS, bytes, HEADER.length, IV_BYTES));
            cipher.updateAAD(HEADER);
            return cipher.doFinal(bytes, start, bytes.length - start);
        }
    }
}
