package com.thf.sleepconfigurator;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.recyclerview.widget.ItemTouchHelper;

import com.thf.sleepconfigurator.utils.SimpleDialog;
import com.thf.sleepconfigurator.utils.WhitelistManager;
import com.thf.sleepconfigurator.utils.WhitelistType;

import java.io.File;

public class MainActivity extends AppCompatActivity {

    private static Activity activity;
    private static Context context;
    private static PrefFragment settingsFragment;

    public static class PrefFragment extends PreferenceFragmentCompat
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        @Override
        public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String str) {
        }

        @Override
        public void onResume() {
            super.onResume();
            getPreferenceScreen().getSharedPreferences()
                    .registerOnSharedPreferenceChangeListener(this);
            updateSummaries();
        }

        @Override
        public void onPause() {
            super.onPause();
            getPreferenceScreen().getSharedPreferences()
                    .unregisterOnSharedPreferenceChangeListener(this);
        }

        @Override
        public void onCreatePreferences(Bundle bundle, String str) {
            getPreferenceManager().setSharedPreferencesName("USERDATA");
            setPreferencesFromResource(R.xml.preferences, str);
            updateSummaries();
        }

        private void updateSummaries() {
            setWhitelistSummary("statusAutorun", WhitelistType.AUTORUN);
            setWhitelistSummary("statusBackground", WhitelistType.BACKGROUND);
            setWhitelistSummary("statusSuspend", WhitelistType.SUSPEND);

            Preference about = findPreference("prefAbout");
            if (about != null) {
                String version = "?";
                try {
                    PackageInfo info = context.getPackageManager()
                            .getPackageInfo(context.getPackageName(), 0);
                    version = info.versionName;
                } catch (Exception ignored) {
                }
                about.setSummary("version " + version
                        + "\n\nDevice: " + Build.DEVICE
                        + "\nBoard: " + Build.BOARD
                        + "\nAndroid: " + Build.VERSION.RELEASE
                        + "\nShell: direct sh -c, then local ADB :5555 (no su)"
                        + "\nProcess UID: " + android.os.Process.myUid()
                        + "\n\nWhitelist directory: "
                        + (WhitelistManager.isDebug()
                        ? WhitelistManager.getDebugDir().getAbsolutePath()
                        : WhitelistManager.SYSTEM_ETC));
            }

            Preference apply = findPreference("intentApply");
            if (apply != null) {
                apply.setSummary(WhitelistManager.hasPendingChanges()
                        ? "Pending changes are waiting to be written"
                        : "No pending changes");
            }

            Preference patterns = findPreference("intentPatterns");
            if (patterns != null) {
                int count = WhitelistManager.getFactoryPatternCount();
                patterns.setSummary(count + " factory wildcard rule(s). "
                        + "Expand rules such as com.tencent.* here.");
            }

            Preference diagnostics = findPreference("intentDiagnostics");
            if (diagnostics != null) {
                diagnostics.setSummary("Check direct root, local ADB :5555, "
                        + "UID/SELinux/mount and the /system write test.");
            }
        }

        private void setWhitelistSummary(String key, WhitelistType type) {
            Preference pref = findPreference(key);
            if (pref == null) {
                return;
            }
            File file = WhitelistManager.getTargetFile(type);
            if (!file.exists()) {
                pref.setSummary("MISSING: " + file.getAbsolutePath());
                return;
            }
            String state;
            try {
                WhitelistManager.Snapshot snapshot = WhitelistManager.readSnapshot(type);
                state = snapshot.factoryEntries.size() + " factory entries, "
                        + snapshot.managedEntries.size() + " managed entries";
            } catch (Exception ex) {
                state = "unreadable: " + ex.getMessage();
            }
            pref.setSummary(file.getAbsolutePath() + "\n" + state);
        }
    }

    protected boolean shouldAskPermissions() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.M)
    protected void askPermissions() {
        requestPermissions(
                new String[]{
                        "android.permission.WRITE_EXTERNAL_STORAGE",
                        "android.permission.READ_EXTERNAL_STORAGE"
                },
                ItemTouchHelper.Callback.DEFAULT_DRAG_ANIMATION_DURATION);
    }

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        context = getApplicationContext();
        activity = this;
        setContentView(R.layout.activity_main);
        if (shouldAskPermissions()) {
            askPermissions();
        }
        settingsFragment = new PrefFragment();
        getSupportFragmentManager()
                .beginTransaction()
                .replace(R.id.frmSettings, settingsFragment)
                .commit();
        if (SleepConfiguratorApp.DEBUG) {
            new SimpleDialog(
                    activity,
                    "Debug mode",
                    "The app is running in debug mode. It edits private copies in "
                            + WhitelistManager.getDebugDir().getAbsolutePath()
                            + " and will not touch /system/etc.")
                    .show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int i, String[] strArr, int[] iArr) {
        super.onRequestPermissionsResult(i, strArr, iArr);
        if (iArr.length <= 0 || iArr[0] != 0) {
            if (strArr.length > 0
                    && ActivityCompat.shouldShowRequestPermissionRationale(this, strArr[0])) {
                Toast.makeText(context,
                        "Go to Settings and grant storage permission to use backups.",
                        Toast.LENGTH_LONG).show();
                Intent intent = new Intent();
                intent.setAction("android.settings.APPLICATION_DETAILS_SETTINGS");
                intent.addCategory("android.intent.category.DEFAULT");
                intent.setData(Uri.parse("package:" + context.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
                intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
                context.startActivity(intent);
                return;
            }
            Toast.makeText(context, "Permission denied", Toast.LENGTH_SHORT).show();
        }
    }
}
