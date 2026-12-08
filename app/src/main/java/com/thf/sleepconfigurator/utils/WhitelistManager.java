package com.thf.sleepconfigurator.utils;

import android.content.Context;

import com.thf.sleepconfigurator.SleepConfiguratorApp;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads and writes the three Reglink whitelist text files.
 *
 * <p>Only the block between {@link #START_MARKER} and {@link #END_MARKER} is
 * owned by this app. Factory lines outside that block are always preserved.
 * This mirrors the safe behaviour of the original configurator, but for the
 * Reglink line-based files instead of Junsun's qb_list.xml.</p>
 */
public final class WhitelistManager {

    public static final String SYSTEM_ETC = "/system/etc";
    public static final String START_MARKER = "# >>> ReglinkSleepConfigurator >>>";
    public static final String END_MARKER = "# <<< ReglinkSleepConfigurator <<<";
    private static final long MAX_FILE_BYTES = 2L * 1024L * 1024L;

    private static final Map<WhitelistType, Map<String, Boolean>> pending =
            new EnumMap<WhitelistType, Map<String, Boolean>>(WhitelistType.class);

    private static Context context;

    static {
        for (WhitelistType type : WhitelistType.values()) {
            pending.put(type, new LinkedHashMap<String, Boolean>());
        }
    }

    private WhitelistManager() {
    }

    public static void init(Context appContext) {
        context = appContext.getApplicationContext();
        if (SleepConfiguratorApp.DEBUG) {
            ensureDebugFiles();
        }
    }

    public static Context getContext() {
        return context;
    }

    public static boolean isDebug() {
        return SleepConfiguratorApp.DEBUG;
    }

    public static File getStorageRoot() {
        File external = context.getExternalFilesDir(null);
        return external != null ? external : context.getFilesDir();
    }

    public static File getDebugDir() {
        return new File(getStorageRoot(), "debug_system_etc");
    }

    public static File getTargetFile(WhitelistType type) {
        if (isDebug()) {
            return new File(getDebugDir(), type.getFileName());
        }
        return new File(SYSTEM_ETC, type.getFileName());
    }

    public static File getSystemFile(WhitelistType type) {
        return new File(SYSTEM_ETC, type.getFileName());
    }

    /**
     * In debug mode the app edits a private copy. Seed it from the real system
     * files once so the UI shows the real lists.
     */
    public static void ensureDebugFiles() {
        File dir = getDebugDir();
        if (!dir.exists() && !dir.mkdirs()) {
            return;
        }
        for (WhitelistType type : WhitelistType.values()) {
            File target = new File(dir, type.getFileName());
            if (target.exists()) {
                continue;
            }
            File source = new File(SYSTEM_ETC, type.getFileName());
            try {
                if (source.exists() && source.canRead()) {
                    copyFile(source, target);
                } else {
                    writeText(target, "");
                }
            } catch (IOException ignored) {
                // Debug mode is best-effort; the UI reports unreadable files.
            }
        }
    }

    public static final class Snapshot {
        public final List<String> rawLines;
        public final List<String> factoryEntries;
        public final Set<String> managedEntries;
        public final String originalText;
        public final int markerStart;
        public final int markerEnd;

        Snapshot(
                List<String> rawLines,
                List<String> factoryEntries,
                Set<String> managedEntries,
                String originalText,
                int markerStart,
                int markerEnd) {
            this.rawLines = rawLines;
            this.factoryEntries = factoryEntries;
            this.managedEntries = managedEntries;
            this.originalText = originalText;
            this.markerStart = markerStart;
            this.markerEnd = markerEnd;
        }

        public boolean hasMarkerBlock() {
            return markerStart >= 0 && markerEnd >= 0;
        }
    }

    public static Snapshot readSnapshot(WhitelistType type) throws IOException {
        File file = getTargetFile(type);
        if (!file.exists()) {
            throw new FileNotFoundException("Missing whitelist: " + file.getAbsolutePath());
        }
        if (file.length() > MAX_FILE_BYTES) {
            throw new IOException("Whitelist is unexpectedly large: " + file.getAbsolutePath());
        }

        String originalText = readText(file);
        List<String> lines = readLines(file);

        int start = -1;
        int end = -1;
        for (int i = 0; i < lines.size(); i++) {
            String value = lines.get(i).trim();
            if (START_MARKER.equals(value)) {
                if (start >= 0) {
                    throw new IOException("Duplicate start marker in " + file.getName());
                }
                start = i;
            } else if (END_MARKER.equals(value)) {
                if (start < 0) {
                    throw new IOException("End marker without start marker in " + file.getName());
                }
                if (end >= 0) {
                    throw new IOException("Duplicate end marker in " + file.getName());
                }
                end = i;
            }
        }

        if (start >= 0 && end < 0) {
            throw new IOException("Missing end marker in " + file.getName());
        }

        List<String> factory = new ArrayList<String>();
        Set<String> managed = new LinkedHashSet<String>();

        for (int i = 0; i < lines.size(); i++) {
            String value = lines.get(i).trim();
            boolean insideBlock = start >= 0 && end >= 0 && i > start && i < end;
            if (insideBlock) {
                if (!value.isEmpty() && !value.startsWith("#") && isValidEntry(value)) {
                    managed.add(value);
                }
            } else if (!value.isEmpty() && !value.startsWith("#")) {
                factory.add(value);
            }
        }

        return new Snapshot(lines, factory, managed, originalText, start, end);
    }

    public static boolean isFactoryAllowed(
            WhitelistType type, String packageName, Snapshot snapshot) {
        for (String entry : snapshot.factoryEntries) {
            if (type == WhitelistType.SUSPEND) {
                // SuspendController uses exact or prefix matching (startsWith).
                if (packageName.equals(entry) || packageName.startsWith(entry)) {
                    return true;
                }
            } else {
                // The autorun framework uses '*' wildcard matching.
                if (globMatch(entry, packageName)) {
                    return true;
                }
            }
        }
        // SuspendController has a hardcoded com.vst exemption.
        return type == WhitelistType.SUSPEND && packageName.startsWith("com.vst");
    }

    public static boolean isSelected(
            WhitelistType type, String packageName, Snapshot snapshot) {
        if (isFactoryAllowed(type, packageName, snapshot)) {
            return true;
        }
        Map<String, Boolean> changes = pending.get(type);
        Boolean changed = changes.get(packageName);
        if (changed != null) {
            return changed;
        }
        return snapshot.managedEntries.contains(packageName);
    }

    /**
     * Records a user toggle. Returns true when the UI should show a changed
     * marker (i.e. the app has a real pending change for this package).
     */
    public static boolean setPending(
            WhitelistType type, String packageName, boolean selected, Snapshot snapshot) {
        if (!isValidEntry(packageName) || isFactoryAllowed(type, packageName, snapshot)) {
            return false;
        }

        boolean current = snapshot.managedEntries.contains(packageName);
        Map<String, Boolean> changes = pending.get(type);

        if (selected == current) {
            changes.remove(packageName);
        } else {
            changes.put(packageName, selected);
        }
        return changes.containsKey(packageName);
    }

    public static boolean hasPendingChanges() {
        for (Map<String, Boolean> changes : pending.values()) {
            if (!changes.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasPendingChange(WhitelistType type, String packageName) {
        return pending.get(type).containsKey(packageName);
    }

    public static void clearPendingChanges() {
        for (Map<String, Boolean> changes : pending.values()) {
            changes.clear();
        }
    }

    public static List<String> getPendingSummary() {
        List<String> result = new ArrayList<String>();
        for (WhitelistType type : WhitelistType.values()) {
            Map<String, Boolean> changes = pending.get(type);
            for (Map.Entry<String, Boolean> entry : changes.entrySet()) {
                result.add(type.getTitle() + ": "
                        + (entry.getValue() ? "+ " : "- ")
                        + entry.getKey());
            }
        }
        return result;
    }

    public static synchronized List<String> applyPendingChanges() throws Exception {
        List<String> log = new ArrayList<String>();
        if (!hasPendingChanges()) {
            log.add("No pending changes.");
            return log;
        }

        Map<File, String> targets = new LinkedHashMap<File, String>();

        for (WhitelistType type : WhitelistType.values()) {
            Map<String, Boolean> changes = pending.get(type);
            if (changes.isEmpty()) {
                continue;
            }

            Snapshot snapshot = readSnapshot(type);
            String newText = buildContent(type, snapshot, changes);
            if (newText.equals(snapshot.originalText)) {
                log.add(type.getTitle() + ": no file change needed");
                continue;
            }

            targets.put(getTargetFile(type), newText);
            log.add(type.getTitle() + ": prepared " + getTargetFile(type).getAbsolutePath());
        }

        if (targets.isEmpty()) {
            clearPendingChanges();
            log.add("Nothing to write.");
            return log;
        }

        File backupDir = createBackupSet(log);
        try {
            log.addAll(SystemFileWriter.writeFiles(context, targets, isDebug()));
            verifyWritten(targets);
            clearPendingChanges();
            log.add("Backup directory: " + backupDir.getAbsolutePath());
            log.add("Changes applied successfully. Reboot the head unit to apply them.");
            return log;
        } catch (Exception ex) {
            log.add("ERROR: " + ex.getMessage());
            log.add("Rolling back to the backup created before this operation...");
            try {
                restoreContentsFromBackup(backupDir, log);
                log.add("Rollback finished.");
            } catch (Exception rollbackError) {
                log.add("ROLLBACK FAILED: " + rollbackError.getMessage());
            }
            throw ex;
        }
    }

    public static synchronized List<String> restoreBackupSet(File backupDir) throws Exception {
        List<String> log = new ArrayList<String>();
        if (backupDir == null || !backupDir.isDirectory()) {
            throw new IOException("Backup directory not found");
        }

        File canonicalBackup = backupDir.getCanonicalFile();
        File canonicalRoot = getBackupRoot().getCanonicalFile();
        if (!canonicalBackup.getPath().startsWith(
                canonicalRoot.getPath() + File.separator)) {
            throw new IOException("Refusing to restore from outside the backup directory");
        }

        Map<File, String> targets = new LinkedHashMap<File, String>();
        for (WhitelistType type : WhitelistType.values()) {
            File backupFile = new File(backupDir, type.getFileName());
            if (!backupFile.exists()) {
                continue;
            }
            File canonicalFile = backupFile.getCanonicalFile();
            if (!canonicalBackup.equals(canonicalFile.getParentFile())) {
                throw new IOException("Refusing to read backup outside its directory: " + backupFile);
            }
            if (backupFile.length() > MAX_FILE_BYTES) {
                throw new IOException("Backup file is unexpectedly large: " + backupFile);
            }
            String backupText = readText(backupFile);
            validateRestoreText(backupText);
            targets.put(getTargetFile(type), backupText);
        }

        if (targets.isEmpty()) {
            throw new IOException("Backup does not contain any whitelist files");
        }

        // Always take a fresh snapshot before overwriting the current files.
        File safetyBackup = createBackupSet(log);

        try {
            log.addAll(SystemFileWriter.writeFiles(context, targets, isDebug()));
            verifyWritten(targets);
            clearPendingChanges();
            log.add("Restored " + targets.size() + " whitelist file(s).");
            log.add("Reboot the head unit to apply them.");
            return log;
        } catch (Exception ex) {
            log.add("ERROR: " + ex.getMessage());
            log.add("Rolling back to the pre-restore backup...");
            try {
                restoreContentsFromBackup(safetyBackup, log);
                log.add("Rollback finished.");
            } catch (Exception rollbackError) {
                log.add("ROLLBACK FAILED: " + rollbackError.getMessage());
            }
            throw ex;
        }
    }

    public static File createBackupSet(List<String> log) throws IOException {
        File root = getBackupRoot();
        if (!root.exists() && !root.mkdirs()) {
            throw new IOException("Cannot create backup directory " + root);
        }

        String name = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        File dir = new File(root, name);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create backup directory " + dir);
        }

        for (WhitelistType type : WhitelistType.values()) {
            File source = getTargetFile(type);
            if (!source.exists()) {
                continue;
            }
            File destination = new File(dir, type.getFileName());
            copyFile(source, destination);
            if (!filesEqual(source, destination)) {
                throw new IOException("Backup verification failed for " + source.getAbsolutePath());
            }
            if (log != null) {
                log.add("Backup: " + destination.getAbsolutePath());
            }
        }
        return dir;
    }

    public static File getBackupRoot() {
        return new File(getStorageRoot(), isDebug() ? "backups_debug" : "backups");
    }

    public static List<File> getBackupSets() {
        File root = getBackupRoot();
        List<File> result = new ArrayList<File>();
        File[] files = root.listFiles();
        if (files == null) {
            return result;
        }
        for (File file : files) {
            if (file.isDirectory() && hasAnyWhitelistFile(file)) {
                result.add(file);
            }
        }
        Collections.sort(result, new Comparator<File>() {
            @Override
            public int compare(File left, File right) {
                return right.getName().compareTo(left.getName());
            }
        });
        return result;
    }

    private static boolean hasAnyWhitelistFile(File dir) {
        for (WhitelistType type : WhitelistType.values()) {
            if (new File(dir, type.getFileName()).isFile()) {
                return true;
            }
        }
        return false;
    }

    public static String describeBackup(File dir) {
        int count = 0;
        long size = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile()) {
                    count++;
                    size += file.length();
                }
            }
        }
        return dir.getName() + "  (" + count + " files, " + size + " bytes)";
    }

    private static void restoreContentsFromBackup(File backupDir, List<String> log)
            throws Exception {
        Map<File, String> targets = new LinkedHashMap<File, String>();
        for (WhitelistType type : WhitelistType.values()) {
            File backupFile = new File(backupDir, type.getFileName());
            if (backupFile.exists()) {
                targets.put(getTargetFile(type), readText(backupFile));
            }
        }
        if (!targets.isEmpty()) {
            log.addAll(SystemFileWriter.writeFiles(context, targets, isDebug()));
            verifyWritten(targets);
        }
    }

    private static void verifyWritten(Map<File, String> expected) throws IOException {
        for (Map.Entry<File, String> entry : expected.entrySet()) {
            String actual = readText(entry.getKey());
            if (!actual.equals(entry.getValue())) {
                throw new IOException("Verification failed for " + entry.getKey().getAbsolutePath());
            }
        }
    }

    private static String buildContent(
            WhitelistType type, Snapshot snapshot, Map<String, Boolean> changes) {
        Set<String> managed = new LinkedHashSet<String>(snapshot.managedEntries);

        for (Map.Entry<String, Boolean> change : changes.entrySet()) {
            String packageName = change.getKey();
            if (change.getValue()) {
                if (!isValidEntry(packageName)) {
                    throw new IllegalArgumentException(
                            "Refusing to add unsafe package entry: " + packageName);
                }
                if (!isFactoryAllowed(type, packageName, snapshot)) {
                    managed.add(packageName);
                }
            } else {
                managed.remove(packageName);
            }
        }

        // Never duplicate an entry that is already covered by the factory block.
        List<String> duplicateFactoryEntries = new ArrayList<String>();
        for (String packageName : managed) {
            if (isFactoryAllowed(type, packageName, snapshot)) {
                duplicateFactoryEntries.add(packageName);
            }
        }
        managed.removeAll(duplicateFactoryEntries);

        if (snapshot.markerStart < 0 && managed.isEmpty()) {
            return snapshot.originalText;
        }

        List<String> output = new ArrayList<String>();
        if (snapshot.hasMarkerBlock()) {
            addNonBlankLines(output, snapshot.rawLines, 0, snapshot.markerStart);
            if (!managed.isEmpty()) {
                output.add(START_MARKER);
                output.addAll(managed);
                output.add(END_MARKER);
            }
            addNonBlankLines(output, snapshot.rawLines,
                    snapshot.markerEnd + 1, snapshot.rawLines.size());
        } else {
            addNonBlankLines(output, snapshot.rawLines, 0, snapshot.rawLines.size());
            if (!managed.isEmpty()) {
                output.add(START_MARKER);
                output.addAll(managed);
                output.add(END_MARKER);
            }
        }

        validateGeneratedContent(output);
        if (output.isEmpty()) {
            return "";
        }
        return joinLines(output) + "\n";
    }

    public static String readText(File file) throws IOException {
        byte[] data = readAll(file);
        return new String(data, StandardCharsets.UTF_8);
    }

    public static void writeText(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create directory " + parent);
        }
        FileOutputStream out = new FileOutputStream(file, false);
        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } finally {
            out.close();
        }
    }

    private static byte[] readAll(File file) throws IOException {
        InputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[8192];
            int length;
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            while ((length = in.read(buffer)) != -1) {
                output.write(buffer, 0, length);
            }
            return output.toByteArray();
        } finally {
            in.close();
        }
    }

    private static List<String> readLines(File file) throws IOException {
        List<String> lines = new ArrayList<String>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        } finally {
            reader.close();
        }
        return lines;
    }

    private static boolean filesEqual(File left, File right) throws IOException {
        if (left.length() != right.length()) {
            return false;
        }
        byte[] leftBytes = readAll(left);
        byte[] rightBytes = readAll(right);
        if (leftBytes.length != rightBytes.length) {
            return false;
        }
        for (int i = 0; i < leftBytes.length; i++) {
            if (leftBytes[i] != rightBytes[i]) {
                return false;
            }
        }
        return true;
    }

    private static void copyFile(File source, File destination) throws IOException {
        File parent = destination.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create directory " + parent);
        }
        InputStream in = new FileInputStream(source);
        OutputStream out = new FileOutputStream(destination, false);
        try {
            byte[] buffer = new byte[8192];
            int length;
            while ((length = in.read(buffer)) != -1) {
                out.write(buffer, 0, length);
            }
            out.flush();
        } finally {
            try {
                in.close();
            } finally {
                out.close();
            }
        }
    }

    private static boolean isValidEntry(String value) {
        // Installed package names and the optional :process suffix. '*' is kept
        // for legacy/factory wildcard entries that may appear in managed blocks.
        return value != null && value.matches("[A-Za-z0-9_.:*]+");
    }

    private static void validateRestoreText(String text) {
        String[] lines = text.split("\n", -1);
        int limit = lines.length;
        if (limit > 0 && lines[limit - 1].isEmpty()) {
            limit--; // a normal trailing newline is fine
        }
        for (int i = 0; i < limit; i++) {
            String line = lines[i];
            if (line.trim().isEmpty()) {
                throw new IllegalArgumentException(
                        "Restore refused: backup contains a blank whitelist line");
            }
            if (line.startsWith("#")) {
                if (line.indexOf('\\') >= 0) {
                    throw new IllegalArgumentException(
                            "Restore refused: backslash in comment line: " + line);
                }
                continue;
            }
            if (!isValidEntry(line)) {
                throw new IllegalArgumentException(
                        "Restore refused: unsafe whitelist entry in backup: " + line);
            }
        }
    }

    private static void validateGeneratedContent(List<String> lines) {
        for (String line : lines) {
            if (line.trim().isEmpty()) {
                throw new IllegalArgumentException("Refusing to write a blank whitelist line");
            }
            if (line.startsWith("#")) {
                if (line.indexOf('\\') >= 0) {
                    throw new IllegalArgumentException(
                            "Refusing to write a comment line containing a backslash: " + line);
                }
                continue;
            }
            if (!isValidEntry(line)) {
                throw new IllegalArgumentException(
                        "Refusing to write an unsafe whitelist entry: " + line);
            }
        }
    }

    private static void addNonBlankLines(
            List<String> output, List<String> source, int from, int to) {
        for (int i = from; i < to; i++) {
            String line = source.get(i);
            if (!line.trim().isEmpty()) {
                output.add(line);
            }
        }
    }

    private static String joinLines(List<String> lines) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                builder.append('\n');
            }
            builder.append(lines.get(i));
        }
        return builder.toString();
    }

    private static boolean globMatch(String pattern, String value) {
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '*') {
                regex.append(".*");
            } else if ("\\.[]{}()+-^$|?".indexOf(c) >= 0) {
                regex.append('\\').append(c);
            } else {
                regex.append(c);
            }
        }
        regex.append('$');
        return value.matches(regex.toString());
    }
}
