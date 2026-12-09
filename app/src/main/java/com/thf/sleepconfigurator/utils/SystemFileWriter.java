package com.thf.sleepconfigurator.utils;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.thf.sleepconfigurator.utils.WhitelistType;

/**
 * Writes the generated whitelist text to /system/etc.
 *
 * <p>All writes happen inside one direct shell script (no su):
 * remount /system read-write, write the existing inodes (cat &gt; file, which
 * preserves the SELinux label), restore ownership/mode, sync, and remount
 * read-only again. A write test is performed before touching any whitelist.</p>
 */
public final class SystemFileWriter {

    private static final String REMOUNT_RO =
            "mount -o ro,remount /system >/dev/null 2>&1"
                    + " || mount -o ro,remount / >/dev/null 2>&1";

    private static final String RO_FUNCTION =
            "ro(){ mount -o ro,remount /system >/dev/null 2>&1"
                    + " || mount -o ro,remount / >/dev/null 2>&1; }\n";

    private SystemFileWriter() {
    }

    public static synchronized List<String> writeFiles(
            Context context, Map<File, String> targets, boolean debug) throws Exception {
        List<String> log = new ArrayList<String>();
        if (targets.isEmpty()) {
            return log;
        }

        for (File target : targets.keySet()) {
            if (!isKnownTarget(target)) {
                throw new IOException("Refusing to write unknown file: "
                        + target.getAbsolutePath());
            }
        }

        if (debug) {
            for (Map.Entry<File, String> entry : targets.entrySet()) {
                WhitelistManager.writeText(entry.getKey(), entry.getValue());
                log.add("DEBUG write: " + entry.getKey().getAbsolutePath());
            }
            return log;
        }

        File workDir = new File(context.getFilesDir(), "work");
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw new IOException("Cannot create work directory " + workDir);
        }

        List<File> tempFiles = new ArrayList<File>();
        List<File> targetFiles = new ArrayList<File>();
        int index = 0;
        for (Map.Entry<File, String> entry : targets.entrySet()) {
            File temp = new File(workDir, "whitelist_" + index + ".tmp");
            WhitelistManager.writeText(temp, entry.getValue());
            tempFiles.add(temp);
            targetFiles.add(entry.getKey());
            index++;
        }

        StringBuilder script = new StringBuilder();
        script.append(RO_FUNCTION);
        script.append("mount -o rw,remount /system >/dev/null 2>&1")
                .append(" || mount -o rw,remount -t ext4 /system >/dev/null 2>&1")
                .append(" || mount -o rw,remount / >/dev/null 2>&1\n");

        script.append("if ! (echo __probe__ > /system/etc/.reglink_write_test) 2>/dev/null; then ")
                .append("echo __ERROR__ cannot_remount_system_rw; ro; exit 1; fi\n");
        script.append("rm -f /system/etc/.reglink_write_test\n");
        script.append("rm -f /system/etc/*.reglinktmp\n");

        // Keep the script well below the ADB OPEN payload limit (4096 bytes).
        script.append("w(){ t=\"$1\"; s=\"$2\"; n=\"$3\"; z=\"$t.reglinktmp\"; ")
                .append("cp -p \"$t\" \"$z\" || { echo __ERROR__ stage_copy_$n; ro; exit 1; }; ")
                .append("c=$(ls -Z \"$t\" 2>/dev/null | cut -d' ' -f1); ")
                .append("if [ -n \"$c\" ]; then chcon \"$c\" \"$z\" >/dev/null 2>&1 || true; fi; ")
                .append("cat \"$s\" > \"$z\" || { rm -f \"$z\"; echo __ERROR__ write_failed_$n; ro; exit 1; }; ")
                .append("chmod 644 \"$z\" >/dev/null 2>&1 || true; ")
                .append("chown 0:0 \"$z\" >/dev/null 2>&1 || true; ")
                .append("restorecon \"$z\" >/dev/null 2>&1 || true; ")
                .append("if [ -n \"$c\" ]; then chcon \"$c\" \"$z\" >/dev/null 2>&1 || true; fi; ")
                .append("mv -f \"$z\" \"$t\" || { rm -f \"$z\"; echo __ERROR__ replace_failed_$n; ro; exit 1; }; }\n");

        for (int i = 0; i < tempFiles.size(); i++) {
            String source = shellQuote(tempFiles.get(i).getAbsolutePath());
            String target = shellQuote(targetFiles.get(i).getAbsolutePath());
            // w <target> <source> <index>; the function stages a sibling inode
            // and renames it over the target, so a power loss before "mv"
            // leaves the original target untouched.
            script.append("w ").append(target).append(" ").append(source)
                    .append(" ").append(i).append("\n");
        }

        script.append("sync || { echo __ERROR__ sync_failed; ro; exit 1; }\n");
        script.append("if mount -o ro,remount /system >/dev/null 2>&1")
                .append(" || mount -o ro,remount / >/dev/null 2>&1; then ")
                .append("echo __RO_OK__; else echo __RO_WARN__; fi\n");
        script.append("echo __OK__\n");

        RootShell.Result result;
        try {
            result = RootShell.runScript(script.toString());
        } catch (Exception ex) {
            remountReadOnlyBestEffort();
            throw ex;
        }
        if (!result.isSuccess() || !result.getOutput().contains("__OK__")) {
            if (!result.getOutput().contains("__ERROR__")) {
                remountReadOnlyBestEffort();
            }
            throw new IOException("Shell write failed via "
                    + result.getTransport() + ":\n" + result.getOutput().trim());
        }

        log.add("Transport: " + result.getTransport());
        for (File target : targetFiles) {
            log.add("Wrote " + target.getAbsolutePath());
        }
        if (result.getOutput().contains("__RO_WARN__")) {
            log.add("WARNING: could not remount /system read-only. Reboot the unit.");
        } else {
            log.add("Remounted /system read-only again.");
        }
        return log;
    }

    /**
     * Safe, explicit diagnostic. It only creates and removes a temporary probe
     * file in /system/etc; no whitelist is touched. If the probe succeeds, the
     * script remounts /system read-only again.
     */
    public static synchronized List<String> testWriteAccess(boolean debug) {
        List<String> log = new ArrayList<String>();
        if (debug) {
            try {
                File probe = new File(WhitelistManager.getDebugDir(), ".reglink_write_test");
                WhitelistManager.writeText(probe, "probe");
                if (!probe.delete()) {
                    log.add("DEBUG write test: probe file could not be deleted");
                } else {
                    log.add("DEBUG write test OK (private debug directory)");
                }
            } catch (Exception ex) {
                log.add("DEBUG write test FAILED: " + ex.getMessage());
            }
            return log;
        }

        StringBuilder script = new StringBuilder();
        script.append(RO_FUNCTION);
        script.append("mount -o rw,remount /system >/dev/null 2>&1")
                .append(" || mount -o rw,remount -t ext4 /system >/dev/null 2>&1")
                .append(" || mount -o rw,remount / >/dev/null 2>&1\n");
        script.append("if ! (echo __probe__ > /system/etc/.reglink_write_test) 2>/dev/null; then ")
                .append("echo __ERROR__ cannot_remount_system_rw; ")
                .append(REMOUNT_RO).append("; exit 1; fi\n");
        script.append("rm -f /system/etc/.reglink_write_test\n");
        script.append("sync || { echo __ERROR__ sync_failed; ro; exit 1; }\n");
        script.append("if mount -o ro,remount /system >/dev/null 2>&1")
                .append(" || mount -o ro,remount / >/dev/null 2>&1; then ")
                .append("echo __RO_OK__; else echo __RO_WARN__; fi\n");
        script.append("echo __WRITE_OK__\n");

        try {
            RootShell.Result result = RootShell.runScript(script.toString());
            log.add("transport: " + result.getTransport());
            log.add("exit code: " + result.getExitCode());
            for (String line : result.getOutput().split("\\n")) {
                if (!line.trim().isEmpty()) {
                    log.add(line);
                }
            }
            if (result.getOutput().contains("__WRITE_OK__")) {
                log.add("WRITE TEST OK: /system is remountable and writable");
            } else {
                log.add("WRITE TEST FAILED: /system could not be written");
            }
            if (result.getOutput().contains("__RO_WARN__")) {
                log.add("WARNING: /system may still be read-write; reboot the unit");
            } else if (result.getOutput().contains("__RO_OK__")) {
                log.add("/system was remounted read-only again");
            }
        } catch (Exception ex) {
            log.add("WRITE TEST ERROR: " + ex.getMessage());
            log.add("Attempting a best-effort read-only remount...");
            remountReadOnlyBestEffort();
            log.add("Read-only remount attempted");
        }
        return log;
    }

    private static void remountReadOnlyBestEffort() {
        try {
            RootShell.runScript(REMOUNT_RO + " || true");
        } catch (Exception ignored) {
            // Nothing more can be done from here; the next reboot restores ro.
        }
    }

    private static boolean isKnownTarget(File target) {
        try {
            File canonical = target.getCanonicalFile();
            for (WhitelistType type : WhitelistType.values()) {
                if (canonical.equals(WhitelistManager.getTargetFile(type).getCanonicalFile())) {
                    return true;
                }
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
