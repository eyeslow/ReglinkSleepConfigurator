package com.thf.sleepconfigurator;

import android.content.Context;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.thf.sleepconfigurator.utils.AdbShellClient;
import com.thf.sleepconfigurator.utils.CustomArrayAdapter;
import com.thf.sleepconfigurator.utils.RootShell;
import com.thf.sleepconfigurator.utils.SimpleDialog;
import com.thf.sleepconfigurator.utils.SystemFileWriter;
import com.thf.sleepconfigurator.utils.WhitelistManager;
import com.thf.sleepconfigurator.utils.WhitelistType;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class DiagnosticsActivity extends AppCompatActivity implements View.OnClickListener {

    private Context context;
    private Button btnRefresh;
    private Button btnTest;
    private ListView diagList;
    private CustomArrayAdapter adapter;
    private final List<String> lines = new ArrayList<String>();
    private boolean busy = false;

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setContentView(R.layout.activity_diagnostics);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle("Root / system diagnostics");

        this.context = this;
        this.btnRefresh = (Button) findViewById(R.id.btnRefresh);
        this.btnTest = (Button) findViewById(R.id.btnTest);
        this.diagList = (ListView) findViewById(R.id.diagList);
        this.adapter = new CustomArrayAdapter(context, lines);
        this.diagList.setAdapter((ListAdapter) adapter);
        this.btnRefresh.setOnClickListener(this);
        this.btnTest.setOnClickListener(this);

        refresh();
    }

    @Override
    public void onClick(View view) {
        if (view.getId() == R.id.btnRefresh) {
            refresh();
            return;
        }
        if (view.getId() == R.id.btnTest) {
            new SimpleDialog(
                    this,
                    "TEST",
                    new SimpleDialog.SimpleDialogCallbacks() {
                        @Override
                        public void onClick(String identifier, boolean confirm, String item) {
                            if (confirm) {
                                runWriteTest();
                            }
                        }
                    },
                    "Test /system write access?",
                    "This will remount /system read-write, create and remove a small "
                            + "temporary probe file in /system/etc, then remount /system "
                            + "read-only. It will not modify any whitelist.")
                    .show();
        }
    }

    private void refresh() {
        if (busy) {
            return;
        }
        busy = true;
        btnRefresh.setEnabled(false);
        btnTest.setEnabled(false);
        lines.clear();
        lines.add("Collecting diagnostics...");
        adapter.notifyDataSetChanged();

        new Thread(new Runnable() {
            @Override
            public void run() {
                List<String> collected;
                try {
                    collected = collect();
                } catch (Throwable ex) {
                    collected = new ArrayList<String>();
                    collected.add("DIAGNOSTIC ERROR: " + ex.getMessage());
                }
                final List<String> result = collected;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        lines.clear();
                        lines.addAll(result);
                        adapter.notifyDataSetChanged();
                        busy = false;
                        btnRefresh.setEnabled(true);
                        btnTest.setEnabled(true);
                    }
                });
            }
        }).start();
    }

    private void runWriteTest() {
        if (busy) {
            return;
        }
        busy = true;
        btnRefresh.setEnabled(false);
        btnTest.setEnabled(false);
        lines.add("");
        lines.add("Running /system write test...");
        adapter.notifyDataSetChanged();

        new Thread(new Runnable() {
            @Override
            public void run() {
                List<String> testResult;
                try {
                    testResult = SystemFileWriter.testWriteAccess(WhitelistManager.isDebug());
                } catch (Throwable ex) {
                    testResult = new ArrayList<String>();
                    testResult.add("WRITE TEST ERROR: " + ex.getMessage());
                }
                final List<String> result = testResult;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        lines.addAll(result);
                        adapter.notifyDataSetChanged();
                        if (diagList.getCount() > 0) {
                            diagList.setSelection(diagList.getCount() - 1);
                        }
                        busy = false;
                        btnRefresh.setEnabled(true);
                        btnTest.setEnabled(true);
                        Toast.makeText(context, "Write test finished", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private List<String> collect() {
        List<String> out = new ArrayList<String>();

        out.add("App UID: " + android.os.Process.myUid()
                + " (direct root: " + RootShell.isDirectRoot() + ")");
        out.add("Shell transport: direct sh -c, then local ADB :5555 (no su)");
        out.add("Build: " + android.os.Build.DISPLAY);
        out.add("Device: " + android.os.Build.DEVICE
                + " / " + android.os.Build.BOARD
                + " / " + android.os.Build.HARDWARE);
        out.add("Android: " + android.os.Build.VERSION.RELEASE
                + " (SDK " + android.os.Build.VERSION.SDK_INT + ")");
        out.add("");

        out.add("id: " + exec("id"));
        out.add("SELinux: " + exec("getenforce"));

        try {
            RootShell.Result adb = AdbShellClient.probe();
            out.add("ADB: " + adb.getTransport());
            for (String line : adb.getOutput().split("\\n")) {
                if (!line.trim().isEmpty() && !"__OK__".equals(line.trim())) {
                    out.add("  ADB: " + line.trim());
                }
            }
        } catch (Exception ex) {
            out.add("ADB: " + ex.getMessage());
        }

        String mount = exec("mount");
        boolean foundSystem = false;
        for (String line : mount.split("\\n")) {
            if (line.contains(" on /system ") || line.contains(" /system ")) {
                out.add("system mount: " + line.trim());
                foundSystem = true;
            }
        }
        if (!foundSystem) {
            String procMounts = readFile("/proc/mounts");
            for (String line : procMounts.split("\\n")) {
                if (line.contains(" /system ")) {
                    out.add("system mount (/proc/mounts): " + line.trim());
                    foundSystem = true;
                }
            }
        }
        if (!foundSystem) {
            out.add("system mount: (not found)");
        }

        out.add("");

        addProperty(out, "ro.build.display.id");
        addProperty(out, "ro.board.platform");
        addProperty(out, "ro.hardware");
        addProperty(out, "ro.product.device");
        addProperty(out, "ro.suspend_enable");
        addProperty(out, "sys.autorun.limit");
        addProperty(out, "persist.sys.block_auto_start");
        addProperty(out, "persist.suspend.clean_tasks");
        addProperty(out, "persist.duraspeed.support");
        addProperty(out, "persist.duraspeed.enabled");
        out.add("");

        for (WhitelistType type : WhitelistType.values()) {
            File file = WhitelistManager.getTargetFile(type);
            out.add(type.getTitle() + ": " + file.getAbsolutePath());
            if (!file.exists()) {
                out.add("  MISSING");
                continue;
            }
            out.add("  size=" + file.length() + " bytes, readable=" + file.canRead());
            try {
                WhitelistManager.Snapshot snapshot = WhitelistManager.readSnapshot(type);
                int blanks = 0;
                for (String line : snapshot.rawLines) {
                    if (line.trim().isEmpty()) {
                        blanks++;
                    }
                }
                int exactFactory = 0;
                int wildcardFactory = 0;
                for (WhitelistManager.FactoryEntry entry : snapshot.factoryLines) {
                    if (entry.wildcard) {
                        wildcardFactory++;
                    } else {
                        exactFactory++;
                    }
                }
                out.add("  factory entries=" + snapshot.factoryEntries.size()
                        + " (exact=" + exactFactory + ", wildcard=" + wildcardFactory + ")"
                        + ", managed entries=" + snapshot.managedEntries.size()
                        + ", marker block=" + snapshot.hasMarkerBlock()
                        + ", blank lines=" + blanks);
                if (blanks > 0) {
                    out.add("  WARNING: blank lines present; "
                            + (type == WhitelistType.SUSPEND
                            ? "they can disable the suspend kill pass. "
                            : "")
                            + "Applying a change to this file removes them.");
                }
            } catch (Exception ex) {
                out.add("  READ ERROR: " + ex.getMessage());
            }
        }

        out.add("");
        out.add("Debug mode: " + WhitelistManager.isDebug());
        out.add("Target root: " + WhitelistManager.getStorageRoot().getAbsolutePath());
        return out;
    }

    private void addProperty(List<String> out, String key) {
        out.add("prop " + key + " = " + exec("getprop", key));
    }

    private static String readFile(String path) {
        try {
            return WhitelistManager.readText(new File(path));
        } catch (Exception ex) {
            return "ERROR: " + ex.getMessage();
        }
    }

    private static String exec(String... command) {
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            java.lang.Process process = builder.start();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder output = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (output.length() > 0) {
                    output.append('\n');
                }
                output.append(line);
            }
            reader.close();
            int exit = process.waitFor();
            String value = output.toString().trim();
            if (value.isEmpty()) {
                return "(no output, exit " + exit + ")";
            }
            return value;
        } catch (Exception ex) {
            return "ERROR: " + ex.getMessage();
        }
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
