package com.thf.sleepconfigurator.utils;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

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
    private static final Map<WhitelistType, Set<String>> pendingFactoryRemovals =
            new EnumMap<WhitelistType, Set<String>>(WhitelistType.class);
    private static final Map<WhitelistType, Set<String>> pendingPatternExpansions =
            new EnumMap<WhitelistType, Set<String>>(WhitelistType.class);
    private static boolean factoryEditingEnabled = false;

    private static Context context;

    static {
        for (WhitelistType type : WhitelistType.values()) {
            pending.put(type, new LinkedHashMap<String, Boolean>());
            pendingFactoryRemovals.put(type, new LinkedHashSet<String>());
            pendingPatternExpansions.put(type, new LinkedHashSet<String>());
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

    /** One factory/default line outside the app-managed marker block. */
    public static final class FactoryEntry {
        public final int lineIndex;
        public final String value;
        public final boolean wildcard;

        FactoryEntry(int lineIndex, String value, boolean wildcard) {
            this.lineIndex = lineIndex;
            this.value = value;
            this.wildcard = wildcard;
        }
    }

    /** A factory wildcard rule such as {@code com.tencent.*}. */
    public static final class FactoryPattern {
        public final WhitelistType type;
        public final String pattern;
        public final List<String> coveredPackages;
        public final boolean pendingExpansion;
        public final boolean suspendLiteralStar;

        FactoryPattern(
                WhitelistType type,
                String pattern,
                List<String> coveredPackages,
                boolean pendingExpansion,
                boolean suspendLiteralStar) {
            this.type = type;
            this.pattern = pattern;
            this.coveredPackages = coveredPackages;
            this.pendingExpansion = pendingExpansion;
            this.suspendLiteralStar = suspendLiteralStar;
        }
    }

    public static final class Snapshot {
        public final List<String> rawLines;
        public final List<String> factoryEntries;
        public final List<FactoryEntry> factoryLines;
        public final Set<String> managedEntries;
        public final String originalText;
        public final int markerStart;
        public final int markerEnd;

        Snapshot(
                List<String> rawLines,
                List<String> factoryEntries,
                List<FactoryEntry> factoryLines,
                Set<String> managedEntries,
                String originalText,
                int markerStart,
                int markerEnd) {
            this.rawLines = rawLines;
            this.factoryEntries = factoryEntries;
            this.factoryLines = factoryLines;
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
        List<FactoryEntry> factoryLines = new ArrayList<FactoryEntry>();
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
                factoryLines.add(new FactoryEntry(i, value, isWildcardEntry(type, value)));
            }
        }

        return new Snapshot(lines, factory, factoryLines, managed, originalText, start, end);
    }

    public static void setFactoryEditingEnabled(boolean enabled) {
        factoryEditingEnabled = enabled;
    }

    public static boolean isFactoryEditingEnabled() {
        return factoryEditingEnabled;
    }

    private static boolean isWildcardEntry(WhitelistType type, String value) {
        return (type == WhitelistType.AUTORUN || type == WhitelistType.BACKGROUND)
                && value.indexOf('*') >= 0;
    }

    private static boolean matchesFactoryEntry(
            WhitelistType type, String entry, String packageName) {
        if (isWildcardEntry(type, entry)) {
            return globMatch(entry, packageName);
        }
        if (type == WhitelistType.SUSPEND) {
            // SuspendController uses exact or prefix matching (startsWith).
            return packageName.equals(entry) || packageName.startsWith(entry);
        }
        return packageName.equals(entry);
    }

    /**
     * True when the package exactly matches a factory line (not a wildcard
     * rule). These are the entries that advanced mode can edit directly.
     */
    public static boolean isFactoryExactEntry(
            WhitelistType type, String packageName, Snapshot snapshot) {
        for (FactoryEntry entry : snapshot.factoryLines) {
            if (!entry.wildcard && entry.value.equals(packageName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the package is covered by a factory wildcard/prefix rule that
     * has not been expanded. Such packages stay locked until the rule itself is
     * expanded or removed.
     */
    public static boolean isFactoryPatternCovered(
            WhitelistType type, String packageName, Snapshot snapshot) {
        Set<String> expansions = pendingPatternExpansions.get(type);
        Set<String> removals = pendingFactoryRemovals.get(type);
        for (FactoryEntry entry : snapshot.factoryLines) {
            if (entry.wildcard) {
                if (!expansions.contains(entry.value)
                        && globMatch(entry.value, packageName)) {
                    return true;
                }
            } else if (type == WhitelistType.SUSPEND
                    && !entry.value.equals(packageName)
                    && !removals.contains(entry.value)
                    && packageName.startsWith(entry.value)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isFactoryAllowed(
            WhitelistType type, String packageName, Snapshot snapshot) {
        Set<String> expansions = pendingPatternExpansions.get(type);
        Set<String> removals = pendingFactoryRemovals.get(type);
        for (FactoryEntry entry : snapshot.factoryLines) {
            if (entry.wildcard) {
                if (!expansions.contains(entry.value)
                        && globMatch(entry.value, packageName)) {
                    return true;
                }
            } else if (!removals.contains(entry.value)
                    && matchesFactoryEntry(type, entry.value, packageName)) {
                return true;
            }
        }
        // SuspendController has a hardcoded com.vst exemption.
        return type == WhitelistType.SUSPEND && packageName.startsWith("com.vst");
    }

    private static boolean isCoveredByPendingExpansion(
            WhitelistType type, String packageName) {
        for (String pattern : pendingPatternExpansions.get(type)) {
            if (globMatch(pattern, packageName)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isSelected(
            WhitelistType type, String packageName, Snapshot snapshot) {
        Map<String, Boolean> changes = pending.get(type);
        Boolean changed = changes.get(packageName);
        if (changed != null) {
            return changed;
        }
        if (pendingFactoryRemovals.get(type).contains(packageName)
                && isFactoryExactEntry(type, packageName, snapshot)) {
            return false;
        }
        if (isFactoryAllowed(type, packageName, snapshot)) {
            return true;
        }
        if (isCoveredByPendingExpansion(type, packageName)) {
            return true;
        }
        return snapshot.managedEntries.contains(packageName);
    }

    /**
     * Records a user toggle. Returns true when the UI should show a changed
     * marker (i.e. the app has a real pending change for this package).
     *
     * <p>Factory wildcard rules are never toggled per package here; they must
     * be expanded explicitly through the factory-pattern screen. Exact factory
     * lines are editable only when advanced factory editing is enabled.</p>
     */
    public static boolean setPending(
            WhitelistType type, String packageName, boolean selected, Snapshot snapshot) {
        if (!isValidEntry(packageName) || isFactoryPatternCovered(type, packageName, snapshot)) {
            return false;
        }

        if (isFactoryExactEntry(type, packageName, snapshot)) {
            if (!factoryEditingEnabled) {
                return false;
            }
            Set<String> removals = pendingFactoryRemovals.get(type);
            if (selected) {
                removals.remove(packageName);
            } else {
                removals.add(packageName);
            }
            return removals.contains(packageName);
        }

        boolean current = snapshot.managedEntries.contains(packageName)
                || isCoveredByPendingExpansion(type, packageName);
        Map<String, Boolean> changes = pending.get(type);

        if (selected == current) {
            changes.remove(packageName);
        } else {
            changes.put(packageName, selected);
        }
        return changes.containsKey(packageName);
    }

    public static boolean hasPendingChanges() {
        for (WhitelistType type : WhitelistType.values()) {
            if (!pending.get(type).isEmpty()
                    || !pendingFactoryRemovals.get(type).isEmpty()
                    || !pendingPatternExpansions.get(type).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasFactoryChanges() {
        for (WhitelistType type : WhitelistType.values()) {
            if (!pendingFactoryRemovals.get(type).isEmpty()
                    || !pendingPatternExpansions.get(type).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasPendingChange(WhitelistType type, String packageName) {
        return pending.get(type).containsKey(packageName)
                || pendingFactoryRemovals.get(type).contains(packageName);
    }

    public static boolean isPatternExpanded(WhitelistType type, String pattern) {
        return pendingPatternExpansions.get(type).contains(pattern);
    }

    public static boolean setPatternExpanded(
            WhitelistType type, String pattern, boolean expanded) {
        if (type == WhitelistType.SUSPEND || pattern == null
                || pattern.indexOf('*') < 0 || !isValidEntry(pattern)) {
            return false;
        }
        List<String> covered = getInstalledPackagesMatching(type, pattern);
        if (expanded && covered.isEmpty()) {
            return false;
        }
        Set<String> expansions = pendingPatternExpansions.get(type);
        if (expanded) {
            expansions.add(pattern);
        } else {
            expansions.remove(pattern);
        }
        // A package inside an expanded pattern is now an explicit selection;
        // drop stale per-package overrides when the pattern is toggled.
        for (String packageName : covered) {
            pending.get(type).remove(packageName);
        }
        return true;
    }

    public static int getFactoryPatternCount() {
        int count = 0;
        for (WhitelistType type : WhitelistType.values()) {
            Snapshot snapshot;
            try {
                snapshot = readSnapshot(type);
            } catch (IOException ex) {
                continue;
            }
            for (FactoryEntry entry : snapshot.factoryLines) {
                if (entry.wildcard
                        || (type == WhitelistType.SUSPEND
                        && entry.value.indexOf('*') >= 0)) {
                    count++;
                }
            }
        }
        return count;
    }

    public static List<FactoryPattern> getFactoryPatterns() {
        List<FactoryPattern> result = new ArrayList<FactoryPattern>();
        for (WhitelistType type : WhitelistType.values()) {
            Snapshot snapshot;
            try {
                snapshot = readSnapshot(type);
            } catch (IOException ex) {
                continue;
            }
            for (FactoryEntry entry : snapshot.factoryLines) {
                if (entry.wildcard) {
                    List<String> covered = getInstalledPackagesMatching(type, entry.value);
                    result.add(new FactoryPattern(type, entry.value, covered,
                            isPatternExpanded(type, entry.value), false));
                } else if (type == WhitelistType.SUSPEND
                        && entry.value.indexOf('*') >= 0) {
                    result.add(new FactoryPattern(type, entry.value,
                            Collections.<String>emptyList(), false, true));
                }
            }
        }
        return result;
    }

    public static List<String> getInstalledPackagesMatching(
            WhitelistType type, String pattern) {
        List<String> result = new ArrayList<String>();
        if (type == WhitelistType.SUSPEND || context == null) {
            return result;
        }
        try {
            PackageManager packageManager = context.getPackageManager();
            List<ApplicationInfo> installed =
                    packageManager.getInstalledApplications(0);
            if (installed != null) {
                for (ApplicationInfo info : installed) {
                    if (info != null && info.packageName != null
                            && globMatch(pattern, info.packageName)) {
                        result.add(info.packageName);
                    }
                }
            }
        } catch (Exception ignored) {
            // The UI reports zero coverage if package enumeration fails.
        }
        Collections.sort(result);
        return result;
    }

    public static void clearPendingChanges() {
        for (WhitelistType type : WhitelistType.values()) {
            pending.get(type).clear();
            pendingFactoryRemovals.get(type).clear();
            pendingPatternExpansions.get(type).clear();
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
            for (String removal : pendingFactoryRemovals.get(type)) {
                result.add(type.getTitle() + ": remove factory " + removal
                        + (type == WhitelistType.SUSPEND
                        ? " (prefix match may affect subpackages)" : ""));
            }
            for (String pattern : pendingPatternExpansions.get(type)) {
                int count = getInstalledPackagesMatching(type, pattern).size();
                result.add(type.getTitle() + ": expand " + pattern
                        + " (" + count + " installed apps)");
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
            Set<String> removals = pendingFactoryRemovals.get(type);
            Set<String> expansions = pendingPatternExpansions.get(type);
            if (changes.isEmpty() && removals.isEmpty() && expansions.isEmpty()) {
                continue;
            }

            Snapshot snapshot = readSnapshot(type);
            for (String removal : removals) {
                if (!isFactoryExactEntry(type, removal, snapshot)) {
                    throw new IOException("Factory entry no longer exists: " + removal
                            + ". Refresh the list and try again.");
                }
            }
            Map<String, List<String>> expansionPackages =
                    new LinkedHashMap<String, List<String>>();
            for (String pattern : expansions) {
                if (!hasFactoryPattern(snapshot, pattern)) {
                    throw new IOException("Factory pattern no longer exists: " + pattern
                            + ". Refresh the pattern list and try again.");
                }
                List<String> matching = getInstalledPackagesMatching(type, pattern);
                if (matching.isEmpty()) {
                    throw new IOException("Factory pattern " + pattern
                            + " no longer matches an installed app. Refresh and try again.");
                }
                expansionPackages.put(pattern, matching);
            }
            String newText = buildContent(
                    type, snapshot, changes, removals, expansions, expansionPackages);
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

    // Package-private so the pure content-building logic can be unit tested.
    static String buildContent(
            WhitelistType type,
            Snapshot snapshot,
            Map<String, Boolean> changes,
            Set<String> factoryRemovals,
            Set<String> expandedPatterns,
            Map<String, List<String>> expansionPackages) {
        Set<String> managed = new LinkedHashSet<String>(snapshot.managedEntries);

        // Materialise expanded wildcard rules into explicit package entries.
        for (String pattern : expandedPatterns) {
            List<String> packages = expansionPackages.get(pattern);
            if (packages == null) {
                continue;
            }
            for (String packageName : packages) {
                if (isValidEntry(packageName)) {
                    managed.add(packageName);
                }
            }
        }

        for (Map.Entry<String, Boolean> change : changes.entrySet()) {
            String packageName = change.getKey();
            if (change.getValue()) {
                if (!isValidEntry(packageName)) {
                    throw new IllegalArgumentException(
                            "Refusing to add unsafe package entry: " + packageName);
                }
                if (!isCoveredByRemainingFactory(
                        type, packageName, snapshot, factoryRemovals, expandedPatterns)) {
                    managed.add(packageName);
                }
            } else {
                managed.remove(packageName);
            }
        }

        // Removing an exact factory line must also remove any duplicate managed
        // entry for the same package.
        for (String removal : factoryRemovals) {
            managed.remove(removal);
        }

        // Never duplicate an entry that is still covered by a factory line.
        Set<String> duplicateFactoryEntries = new LinkedHashSet<String>();
        for (String packageName : managed) {
            if (isCoveredByRemainingFactory(
                    type, packageName, snapshot, factoryRemovals, expandedPatterns)) {
                duplicateFactoryEntries.add(packageName);
            }
        }
        managed.removeAll(duplicateFactoryEntries);

        Map<Integer, FactoryEntry> factoryByLine = new LinkedHashMap<Integer, FactoryEntry>();
        for (FactoryEntry entry : snapshot.factoryLines) {
            factoryByLine.put(entry.lineIndex, entry);
        }

        List<String> output = new ArrayList<String>();
        for (int i = 0; i < snapshot.rawLines.size(); i++) {
            if (snapshot.hasMarkerBlock()
                    && i >= snapshot.markerStart && i <= snapshot.markerEnd) {
                continue;
            }
            String line = snapshot.rawLines.get(i);
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("#")) {
                output.add(line);
                continue;
            }
            FactoryEntry entry = factoryByLine.get(i);
            if (entry != null) {
                if (entry.wildcard && expandedPatterns.contains(entry.value)) {
                    continue;
                }
                if (!entry.wildcard && factoryRemovals.contains(entry.value)) {
                    continue;
                }
            }
            output.add(line);
        }

        if (!managed.isEmpty()) {
            output.add(START_MARKER);
            output.addAll(managed);
            output.add(END_MARKER);
        }

        validateGeneratedContent(output);
        if (output.isEmpty()) {
            return "";
        }
        return joinLines(output) + "\n";
    }

    private static boolean hasFactoryPattern(Snapshot snapshot, String pattern) {
        for (FactoryEntry entry : snapshot.factoryLines) {
            if (entry.wildcard && entry.value.equals(pattern)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCoveredByRemainingFactory(
            WhitelistType type,
            String packageName,
            Snapshot snapshot,
            Set<String> factoryRemovals,
            Set<String> expandedPatterns) {
        for (FactoryEntry entry : snapshot.factoryLines) {
            if (entry.wildcard) {
                if (!expandedPatterns.contains(entry.value)
                        && globMatch(entry.value, packageName)) {
                    return true;
                }
            } else if (!factoryRemovals.contains(entry.value)
                    && matchesFactoryEntry(type, entry.value, packageName)) {
                return true;
            }
        }
        return type == WhitelistType.SUSPEND && packageName.startsWith("com.vst");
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
