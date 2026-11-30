package com.termai.app;

import android.content.Context;
import android.system.Os;
import android.util.Log;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Extracts the embedded Termux-compatible bootstrap (shipped in the APK as
 * lib/arm64-v8a/libtermux-bootstrap.so) into the app prefix
 * /data/data/com.termai/files/usr on first launch.
 *
 * Freshly written for Agent App; the extraction contract (zip entries are
 * prefix-relative paths, symlinks are recorded in SYMLINKS.txt as
 * "target←./path" lines, unix modes come from the zip entries) is the stock
 * Termux bootstrap format.
 */
public final class BootstrapInstaller {

    private static final String TAG = "BootstrapInstaller";
    private static final String MARKER_FILE = ".bootstrap-installed";
    private static final String MARKER_CONTENT = "bootstrap-2025.03.28-r1+apt-android-7 (com.termai)";

    private BootstrapInstaller() {
    }

    public static String prefixPath(Context context) {
        return new File(context.getFilesDir(), "usr").getAbsolutePath();
    }

    public static String homePath(Context context) {
        return new File(context.getFilesDir(), "home").getAbsolutePath();
    }

    public static final class Result {
        public final boolean success;
        public final String message;
        public final int symlinkFailures;

        Result(boolean success, String message, int symlinkFailures) {
            this.success = success;
            this.message = message;
            this.symlinkFailures = symlinkFailures;
        }
    }

    public static boolean isInstalled(Context context) {
        File prefix = new File(prefixPath(context));
        return new File(prefix, MARKER_FILE).isFile() && new File(prefix, "bin/bash").isFile();
    }

    /** Blocking; call from a background thread. */
    public static Result ensureInstalled(Context context) {
        if (isInstalled(context)) {
            return new Result(true, "already installed", 0);
        }

        File filesDir = context.getFilesDir();
        File prefix = new File(filesDir, "usr");
        File home = new File(filesDir, "home");

        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        File bootstrapZip = new File(nativeLibDir, "libtermux-bootstrap.so");
        if (!bootstrapZip.isFile()) {
            return new Result(false, "bootstrap archive not found at " + bootstrapZip, 0);
        }

        try {
            // Wipe any partial extraction from a previous failed attempt.
            deleteRecursively(prefix);
            if (!prefix.mkdirs()) {
                return new Result(false, "could not create prefix dir", 0);
            }
            if (!home.exists() && !home.mkdirs()) {
                return new Result(false, "could not create home dir", 0);
            }

            List<String[]> symlinks = new ArrayList<>();
            extractZip(bootstrapZip, prefix, symlinks);
            int symlinkFailures = createSymlinks(prefix, symlinks);

            File tmpDir = new File(prefix, "tmp");
            if (!tmpDir.exists() && !tmpDir.mkdirs()) {
                Log.w(TAG, "could not create tmp dir");
            }

            writeMarker(prefix);
            Log.i(TAG, "bootstrap installed, symlink failures: " + symlinkFailures);
            return new Result(true, "installed", symlinkFailures);
        } catch (Exception e) {
            Log.e(TAG, "bootstrap extraction failed", e);
            return new Result(false, "extraction failed: " + e.getMessage(), 0);
        }
    }

    private static void extractZip(File zipPath, File destDir, List<String[]> symlinksOut) throws IOException {
        try (ZipFile zip = new ZipFile(zipPath)) {
            Enumeration<ZipArchiveEntry> entries = zip.getEntries();
            byte[] buffer = new byte[8192];
            while (entries.hasMoreElements()) {
                ZipArchiveEntry entry = entries.nextElement();
                String name = entry.getName();

                if ("SYMLINKS.txt".equals(name)) {
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            line = line.trim();
                            if (line.isEmpty()) continue;
                            String[] parts = line.split("←", 2);
                            if (parts.length == 2) {
                                symlinksOut.add(parts);
                            }
                        }
                    }
                    continue;
                }

                File out = new File(destDir, name);
                if (entry.isDirectory()) {
                    if (!out.exists() && !out.mkdirs()) {
                        Log.w(TAG, "could not mkdir " + out);
                    }
                    applyMode(out, entry);
                    continue;
                }

                File parent = out.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw new IOException("could not create dir " + parent);
                }
                try (InputStream in = zip.getInputStream(entry);
                     FileOutputStream fos = new FileOutputStream(out)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        fos.write(buffer, 0, read);
                    }
                }
                applyMode(out, entry);
            }
        }
    }

    private static void applyMode(File file, ZipArchiveEntry entry) {
        int mode = entry.getUnixMode();
        try {
            if (mode > 0) {
                Os.chmod(file.getAbsolutePath(), mode & 0x1FFF);
            } else if (file.isFile()) {
                // Fallback when the entry carries no unix mode: keep data files
                // non-executable, executables live under bin/ and libexec/.
                String path = file.getAbsolutePath();
                Os.chmod(path, (path.contains("/bin/") || path.contains("/libexec/")) ? 0755 : 0644);
            }
        } catch (Exception e) {
            Log.w(TAG, "chmod failed for " + file + ": " + e.getMessage());
        }
    }

    private static int createSymlinks(File prefix, List<String[]> symlinks) {
        int failures = 0;
        for (String[] parts : symlinks) {
            String target = parts[0];
            String linkPath = parts[1];
            if (linkPath.startsWith("./")) {
                linkPath = linkPath.substring(2);
            }
            File link = new File(prefix, linkPath);
            File parent = link.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            try {
                if (link.exists() || isSymlink(link)) {
                    link.delete();
                }
                Os.symlink(target, link.getAbsolutePath());
            } catch (Exception e) {
                failures++;
                Log.w(TAG, "symlink failed " + link + " -> " + target + ": " + e.getMessage());
            }
        }
        return failures;
    }

    private static boolean isSymlink(File file) {
        try {
            return Os.readlink(file.getAbsolutePath()) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static void writeMarker(File prefix) throws IOException {
        File marker = new File(prefix, MARKER_FILE);
        try (FileOutputStream fos = new FileOutputStream(marker)) {
            fos.write(MARKER_CONTENT.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        // Do not follow symlinks into their targets.
        if (!isSymlink(file) && file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        file.delete();
    }
}
