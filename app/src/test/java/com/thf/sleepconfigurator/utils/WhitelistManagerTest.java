package com.thf.sleepconfigurator.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class WhitelistManagerTest {

    @Before
    public void setUp() {
        WhitelistManager.clearPendingChanges();
        WhitelistManager.setFactoryEditingEnabled(false);
    }

    @After
    public void tearDown() {
        WhitelistManager.clearPendingChanges();
        WhitelistManager.setFactoryEditingEnabled(false);
    }

    @Test
    public void exactFactoryRemovalRemovesOnlyThatLine() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.foo", "com.bar");

        String output = WhitelistManager.buildContent(
                WhitelistType.AUTORUN,
                snapshot,
                Collections.<String, Boolean>emptyMap(),
                set("com.foo"),
                Collections.<String>emptySet(),
                Collections.<String, List<String>>emptyMap());

        assertEquals("com.bar\n", output);
    }

    @Test
    public void exactFactoryEntryNeedsAdvancedMode() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.foo");

        assertFalse(WhitelistManager.setPending(
                WhitelistType.AUTORUN, "com.foo", false, snapshot));

        WhitelistManager.setFactoryEditingEnabled(true);
        assertTrue(WhitelistManager.setPending(
                WhitelistType.AUTORUN, "com.foo", false, snapshot));
        assertFalse(WhitelistManager.isSelected(
                WhitelistType.AUTORUN, "com.foo", snapshot));
    }

    @Test
    public void wildcardExpansionMaterialisesInstalledPackages() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.tencent.*");

        Map<String, List<String>> expansion = new LinkedHashMap<String, List<String>>();
        expansion.put("com.tencent.*", Arrays.asList(
                "com.tencent.wecarmusic", "com.tencent.wecarnews"));

        String output = WhitelistManager.buildContent(
                WhitelistType.AUTORUN,
                snapshot,
                Collections.<String, Boolean>emptyMap(),
                Collections.<String>emptySet(),
                set("com.tencent.*"),
                expansion);

        assertEquals(
                WhitelistManager.START_MARKER + "\n"
                        + "com.tencent.wecarmusic\n"
                        + "com.tencent.wecarnews\n"
                        + WhitelistManager.END_MARKER + "\n",
                output);
    }

    @Test
    public void expandedWildcardCanThenRemoveSinglePackage() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.tencent.*");

        Map<String, Boolean> changes = new LinkedHashMap<String, Boolean>();
        changes.put("com.tencent.wecarmusic", false);
        Map<String, List<String>> expansion = new LinkedHashMap<String, List<String>>();
        expansion.put("com.tencent.*", Arrays.asList(
                "com.tencent.wecarmusic", "com.tencent.wecarnews"));

        String output = WhitelistManager.buildContent(
                WhitelistType.AUTORUN,
                snapshot,
                changes,
                Collections.<String>emptySet(),
                set("com.tencent.*"),
                expansion);

        assertEquals(
                WhitelistManager.START_MARKER + "\n"
                        + "com.tencent.wecarnews\n"
                        + WhitelistManager.END_MARKER + "\n",
                output);
    }

    @Test
    public void wildcardPackageIsLockedUntilRuleIsExpanded() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.tencent.*");

        assertTrue(WhitelistManager.isFactoryPatternCovered(
                WhitelistType.AUTORUN, "com.tencent.wecarmusic", snapshot));
        assertFalse(WhitelistManager.setPending(
                WhitelistType.AUTORUN, "com.tencent.wecarmusic", false, snapshot));
    }

    @Test
    public void existingManagedBlockIsPreservedAndRecreated() {
        List<String> raw = Arrays.asList(
                WhitelistManager.START_MARKER,
                "com.managed",
                WhitelistManager.END_MARKER,
                "com.factory",
                "com.other");
        List<String> factory = Arrays.asList("com.factory", "com.other");
        List<WhitelistManager.FactoryEntry> entries = Arrays.asList(
                new WhitelistManager.FactoryEntry(3, "com.factory", false),
                new WhitelistManager.FactoryEntry(4, "com.other", false));
        Set<String> managed = new LinkedHashSet<String>();
        managed.add("com.managed");
        WhitelistManager.Snapshot snapshot = new WhitelistManager.Snapshot(
                raw, factory, entries, managed, join(raw), 0, 2);

        String output = WhitelistManager.buildContent(
                WhitelistType.AUTORUN,
                snapshot,
                Collections.<String, Boolean>emptyMap(),
                set("com.factory"),
                Collections.<String>emptySet(),
                Collections.<String, List<String>>emptyMap());

        assertEquals(
                "com.other\n"
                        + WhitelistManager.START_MARKER + "\n"
                        + "com.managed\n"
                        + WhitelistManager.END_MARKER + "\n",
                output);
    }

    @Test
    public void pendingPatternExpansionUnlocksAndSelectsCoveredPackages() throws Exception {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.tencent.*");

        Field field = WhitelistManager.class.getDeclaredField("pendingPatternExpansions");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<WhitelistType, Set<String>> expansions =
                (Map<WhitelistType, Set<String>>) field.get(null);
        expansions.get(WhitelistType.AUTORUN).add("com.tencent.*");

        assertFalse(WhitelistManager.isFactoryPatternCovered(
                WhitelistType.AUTORUN, "com.tencent.wecarmusic", snapshot));
        assertFalse(WhitelistManager.isFactoryAllowed(
                WhitelistType.AUTORUN, "com.tencent.wecarmusic", snapshot));
        assertTrue(WhitelistManager.isSelected(
                WhitelistType.AUTORUN, "com.tencent.wecarmusic", snapshot));

        assertTrue(WhitelistManager.setPending(
                WhitelistType.AUTORUN, "com.tencent.wecarmusic", false, snapshot));
        assertFalse(WhitelistManager.isSelected(
                WhitelistType.AUTORUN, "com.tencent.wecarmusic", snapshot));
    }

    @Test
    public void blankLinesAreNotWrittenBack() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.foo", "", "com.bar");

        String output = WhitelistManager.buildContent(
                WhitelistType.AUTORUN,
                snapshot,
                Collections.<String, Boolean>emptyMap(),
                set("com.foo"),
                Collections.<String>emptySet(),
                Collections.<String, List<String>>emptyMap());

        assertEquals("com.bar\n", output);
    }

    @Test
    public void suspendPrefixEntryCoversSubpackagesButIsNotEditablePerApp() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.SUSPEND, "com.foo");

        assertTrue(WhitelistManager.isFactoryAllowed(
                WhitelistType.SUSPEND, "com.foo", snapshot));
        assertTrue(WhitelistManager.isFactoryAllowed(
                WhitelistType.SUSPEND, "com.foo.bar", snapshot));
        assertFalse(WhitelistManager.isFactoryExactEntry(
                WhitelistType.SUSPEND, "com.foo.bar", snapshot));
        assertTrue(WhitelistManager.isFactoryPatternCovered(
                WhitelistType.SUSPEND, "com.foo.bar", snapshot));
    }

    @Test
    public void expandedPatternKeepsOtherFactoryLines() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.tencent.*", "com.other");

        Map<String, List<String>> expansion = new LinkedHashMap<String, List<String>>();
        expansion.put("com.tencent.*", Arrays.asList("com.tencent.wecarmusic"));

        String output = WhitelistManager.buildContent(
                WhitelistType.AUTORUN,
                snapshot,
                Collections.<String, Boolean>emptyMap(),
                Collections.<String>emptySet(),
                set("com.tencent.*"),
                expansion);

        assertEquals(
                "com.other\n"
                        + WhitelistManager.START_MARKER + "\n"
                        + "com.tencent.wecarmusic\n"
                        + WhitelistManager.END_MARKER + "\n",
                output);
    }

    @Test
    public void expandedPackageAlreadyCoveredByExactFactoryLineIsNotDuplicated() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.AUTORUN, "com.tencent.*", "com.tencent.wecarmusic");

        Map<String, List<String>> expansion = new LinkedHashMap<String, List<String>>();
        expansion.put("com.tencent.*", Arrays.asList("com.tencent.wecarmusic"));

        String output = WhitelistManager.buildContent(
                WhitelistType.AUTORUN,
                snapshot,
                Collections.<String, Boolean>emptyMap(),
                Collections.<String>emptySet(),
                set("com.tencent.*"),
                expansion);

        assertEquals("com.tencent.wecarmusic\n", output);
    }

    @Test
    public void suspendStarIsLiteralAndNotAGlob() {
        WhitelistManager.Snapshot snapshot = snapshot(
                WhitelistType.SUSPEND, "com.tencent.*");

        assertFalse(WhitelistManager.isFactoryAllowed(
                WhitelistType.SUSPEND, "com.tencent.wecarmusic", snapshot));
        assertTrue(WhitelistManager.isFactoryAllowed(
                WhitelistType.SUSPEND, "com.tencent.*", snapshot));
    }

    private static WhitelistManager.Snapshot snapshot(
            WhitelistType type, String... lines) {
        List<String> raw = new ArrayList<String>(Arrays.asList(lines));
        List<String> factory = new ArrayList<String>();
        List<WhitelistManager.FactoryEntry> entries =
                new ArrayList<WhitelistManager.FactoryEntry>();
        for (int i = 0; i < raw.size(); i++) {
            String value = raw.get(i).trim();
            if (value.isEmpty() || value.startsWith("#")) {
                continue;
            }
            factory.add(value);
            boolean wildcard = (type == WhitelistType.AUTORUN
                    || type == WhitelistType.BACKGROUND)
                    && value.indexOf('*') >= 0;
            entries.add(new WhitelistManager.FactoryEntry(i, value, wildcard));
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < raw.size(); i++) {
            if (i > 0) {
                text.append('\n');
            }
            text.append(raw.get(i));
        }
        if (raw.size() > 0) {
            text.append('\n');
        }
        return new WhitelistManager.Snapshot(
                raw,
                factory,
                entries,
                new LinkedHashSet<String>(),
                text.toString(),
                -1,
                -1);
    }

    private static Set<String> set(String... values) {
        return new LinkedHashSet<String>(Arrays.asList(values));
    }

    private static String join(List<String> lines) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                builder.append('\n');
            }
            builder.append(lines.get(i));
        }
        return builder.append('\n').toString();
    }
}
