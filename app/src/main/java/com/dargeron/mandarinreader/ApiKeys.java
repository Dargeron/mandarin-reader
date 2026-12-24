package com.dargeron.mandarinreader;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** API keys, encrypted with a key that never leaves the Android Keystore, outside any backup. */
final class ApiKeys {
    private static final String STORE = "AndroidKeyStore";
    private final File directory;

    ApiKeys(Context context) {
        directory = context.getNoBackupFilesDir();
    }

    static boolean isProvider(String provider) {
        for (com.dargeron.mandarinreader.engine.EngineSpec engine : com.dargeron.mandarinreader.engine.Engines.all()) {
            if (engine.online() && engine.key().equals(provider)) return true;
        }
        return false;
    }

    private AtomicFile file(String provider) {
        // The name becomes part of a path, so only known providers pass.
        if (!isProvider(provider)) throw new IllegalArgumentException(provider);
        return new AtomicFile(new File(directory, provider + ".key"));
    }

    private SecretKey secret(String provider, boolean create) throws Exception {
        String alias = "mandarin.reader." + provider;
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(alias, null);
        if (existing != null || !create) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        generator.init(new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return generator.generateKey();
    }

    synchronized boolean has(String provider) {
        return file(provider).getBaseFile().exists();
    }

    synchronized void forget(String provider) throws Exception {
        file(provider).delete();
        if (has(provider)) throw new java.io.IOException();
    }

    synchronized void save(String provider, String value) throws Exception {
        AtomicFile target = file(provider);
        if (value == null || !value.matches("[!-~]{1,4096}")) throw new IllegalArgumentException();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, secret(provider, true));
        byte[] ciphertext = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new java.security.GeneralSecurityException();
        FileOutputStream out = target.startWrite();
        try {
            out.write(iv);
            out.write(ciphertext);
            target.finishWrite(out);
        } catch (Exception e) {
            target.failWrite(out);
            throw e;
        }
    }

    synchronized String read(String provider) throws Exception {
        byte[] data = file(provider).readFully();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, secret(provider, false),
                new GCMParameterSpec(128, Arrays.copyOf(data, 12)));
        return new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
    }
}
