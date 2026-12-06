package com.projectx.supervisor;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * The libraries that carry native code, with everything they depend on: Kotlin, kotlinx, Skiko and Skia, sqlite-jdbc
 * and ONNX Runtime. Their native libraries take global references to their own classes when they load, and nothing
 * ever releases them. Loaded inside each engine, every unloaded engine stayed pinned for the life of the process, so
 * they load once instead, as the parent of every engine loader, and an engine reload reuses them.
 *
 * <p>They are copied out of the engine jar rather than read from it, so the engine jar can still be replaced while the
 * client runs. A new copy, and a new loader, is only made when an engine brings different versions of them.
 */
final class SharedRuntime {
    private static final String[] PACKAGES = {
        "kotlin/", "kotlinx/", "_COROUTINE/", "org/jetbrains/skiko/", "org/jetbrains/skia/", "org/sqlite/", "ai/onnxruntime/",
    };
    private static final String[] ROOT_FILES = {"icudtl.dat", "DebugProbesKt.bin"};
    private static final String[] ROOT_PREFIXES = {"skiko-", "libskiko-"};
    private static final String SERVICES = "META-INF/services/";
    private static final String KOTLIN_MODULE = ".kotlin_module";
    private static final int FINGERPRINT_CHARS = 16;

    private static ClassLoader loader;
    private static String loaderFingerprint;

    private SharedRuntime() {}

    /** The shared libraries' loader, or null before any engine has loaded them. */
    static synchronized ClassLoader loader() {
        return loader;
    }

    /** The loader the engine in [engineJar] should have as its parent: the shared libraries, or [fallback] when they cannot be prepared. */
    static synchronized ClassLoader parentFor(File engineJar, ClassLoader fallback) {
        try (ZipFile zip = new ZipFile(engineJar)) {
            List<Entry> entries = sharedEntries(zip);
            if (entries.isEmpty()) return fallback;
            String fingerprint = fingerprint(entries);
            if (fingerprint.equals(loaderFingerprint)) return loader;
            Path copy = copyFor(zip, entries, fingerprint);
            if (loader != null) {
                System.out.println("[Supervisor] this engine brings different library versions; the previous ones stay loaded until the client restarts");
            }
            loader = new URLClassLoader("projectx-runtime", new URL[] {copy.toUri().toURL()}, fallback);
            loaderFingerprint = fingerprint;
            System.out.println("[Supervisor] shared libraries loaded from " + copy);
            return loader;
        } catch (Throwable t) {
            System.err.println("[Supervisor] shared libraries unavailable, the engine loads its own: " + t);
            return fallback;
        }
    }

    static boolean isShared(String name) {
        for (String prefix : PACKAGES) {
            if (name.startsWith(prefix)) return true;
        }
        if (name.indexOf('/') >= 0) return name.startsWith("META-INF/") && name.endsWith(KOTLIN_MODULE) && name.indexOf('/', 9) < 0;
        for (String file : ROOT_FILES) {
            if (name.equals(file)) return true;
        }
        for (String prefix : ROOT_PREFIXES) {
            if (name.startsWith(prefix)) return true;
        }
        return false;
    }

    /** The lines of a service file naming implementations inside the shared libraries; any other would fail to load there. */
    static String sharedServices(String text) {
        StringBuilder kept = new StringBuilder();
        for (String line : text.split("\n")) {
            String name = line.replaceAll("#.*", "").trim();
            if (!name.isEmpty() && isShared(name.replace('.', '/') + ".class")) kept.append(name).append('\n');
        }
        return kept.toString();
    }

    private record Entry(String name, long crc, long size, byte[] replacement) {}

    private static List<Entry> sharedEntries(ZipFile zip) throws IOException {
        List<Entry> entries = new ArrayList<>();
        Enumeration<? extends ZipEntry> all = zip.entries();
        while (all.hasMoreElements()) {
            ZipEntry e = all.nextElement();
            if (e.isDirectory()) continue;
            String name = e.getName();
            if (name.startsWith(SERVICES) && name.length() > SERVICES.length()) {
                String kept;
                try (InputStream in = zip.getInputStream(e)) {
                    kept = sharedServices(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
                if (kept.isEmpty()) continue;
                byte[] bytes = kept.getBytes(StandardCharsets.UTF_8);
                CRC32 crc = new CRC32();
                crc.update(bytes);
                entries.add(new Entry(name, crc.getValue(), bytes.length, bytes));
            } else if (isShared(name)) {
                entries.add(new Entry(name, e.getCrc(), e.getSize(), null));
            }
        }
        entries.sort((a, b) -> a.name.compareTo(b.name));
        return entries;
    }

    private static String fingerprint(List<Entry> entries) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Entry e : entries) {
            digest.update((e.name + ':' + e.crc + ':' + e.size + '\n').getBytes(StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(digest.digest()).substring(0, FINGERPRINT_CHARS);
    }

    // Another client on this machine may be writing, or already using, the same copy.
    private static Path copyFor(ZipFile zip, List<Entry> entries, String fingerprint) throws IOException {
        Path dir = Path.of(System.getProperty("user.home"), ".projectx", "runtime");
        Path copy = dir.resolve("projectx-runtime-" + fingerprint + ".jar");
        if (Files.isRegularFile(copy)) return copy;
        Files.createDirectories(dir);
        Path partial = Files.createTempFile(dir, "projectx-runtime-", ".part");
        try {
            try (OutputStream file = Files.newOutputStream(partial); ZipOutputStream out = new ZipOutputStream(file)) {
                out.setMethod(ZipOutputStream.STORED);
                for (Entry e : entries) {
                    byte[] bytes = e.replacement != null ? e.replacement : read(zip, e.name);
                    ZipEntry stored = new ZipEntry(e.name);
                    stored.setMethod(ZipEntry.STORED);
                    stored.setSize(bytes.length);
                    stored.setCompressedSize(bytes.length);
                    CRC32 crc = new CRC32();
                    crc.update(bytes);
                    stored.setCrc(crc.getValue());
                    out.putNextEntry(stored);
                    out.write(bytes);
                    out.closeEntry();
                }
            }
            Files.move(partial, copy, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            if (!Files.isRegularFile(copy)) throw e;
        } finally {
            Files.deleteIfExists(partial);
        }
        return copy;
    }

    private static byte[] read(ZipFile zip, String name) throws IOException {
        try (InputStream in = zip.getInputStream(zip.getEntry(name)); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            in.transferTo(out);
            return out.toByteArray();
        }
    }
}
