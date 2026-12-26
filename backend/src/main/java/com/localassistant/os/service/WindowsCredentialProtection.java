package com.localassistant.os.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import com.localassistant.os.platform.HostPlatform;

/**
 * Credential protection that keeps plaintext out of the bridge. Windows: current-user DPAPI inside the
 * JVM through JNI. macOS: a separate helper process (stdin/stdout only, never argv) that seals values
 * with AES-GCM under a random key held in the user's login Keychain.
 */
final class WindowsCredentialProtection {
    private static boolean loaded;

    private static synchronized void load(Path installRoot) throws IOException {
        if (loaded) return;
        Path library = installRoot.toAbsolutePath().normalize().resolve("native/build/Release/live-desktop-credentials.dll");
        if (!Files.isRegularFile(library)) throw new IOException("Build the native Windows components before saving credentials.");
        try { System.load(library.toString()); loaded = true; }
        catch (UnsatisfiedLinkError error) { throw new IOException("Windows credential library could not load; build matching x64 native components.", error); }
    }

    static String protect(Path installRoot, String value) throws IOException {
        if (HostPlatform.isMac()) return runMacHelper(installRoot, "protect", value);
        load(installRoot);
        byte[] plaintext = value.getBytes(StandardCharsets.UTF_8);
        try { return Base64.getEncoder().encodeToString(crypt(plaintext, true)); }
        finally { Arrays.fill(plaintext, (byte) 0); }
    }

    static String unprotect(Path installRoot, String value) throws IOException {
        if (HostPlatform.isMac()) return runMacHelper(installRoot, "unprotect", value);
        load(installRoot);
        byte[] encrypted;
        try { encrypted = Base64.getDecoder().decode(value); }
        catch (IllegalArgumentException error) { throw new IOException("Invalid protected credential encoding."); }
        byte[] plaintext = crypt(encrypted, false);
        try { return new String(plaintext, StandardCharsets.UTF_8); }
        finally { Arrays.fill(plaintext, (byte) 0); }
    }

    private static String runMacHelper(Path installRoot, String mode, String value) throws IOException {
        Path helper = installRoot.toAbsolutePath().normalize().resolve("native-macos/.build/release/live-desktop-credentials");
        if (!Files.isRegularFile(helper)) throw new IOException("Build the native macOS components before saving credentials.");
        byte[] input = value.getBytes(StandardCharsets.UTF_8);
        Process process = new ProcessBuilder(helper.toString(), mode)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            try (var stdin = process.getOutputStream()) { stdin.write(input); }
            byte[] output = process.getInputStream().readNBytes(1024 * 1024);
            if (!process.waitFor(30, TimeUnit.SECONDS)) { process.destroyForcibly(); throw new IOException("Credential helper timed out."); }
            if (process.exitValue() != 0) throw new IOException("Credential helper could not " + mode + " the value.");
            try { return new String(output, StandardCharsets.UTF_8); }
            finally { Arrays.fill(output, (byte) 0); }
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Credential helper was interrupted.");
        } finally {
            Arrays.fill(input, (byte) 0);
        }
    }

    private static native byte[] crypt(byte[] input, boolean protect) throws IOException;
}
