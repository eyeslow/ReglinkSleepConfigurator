package com.thf.sleepconfigurator;

import android.content.Context;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.thf.sleepconfigurator.utils.CustomArrayAdapter;
import com.thf.sleepconfigurator.utils.SimpleDialog;
import com.thf.sleepconfigurator.utils.WhitelistManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class RestoreActivity extends AppCompatActivity {

    private Context context;
    private Button btnRestore;
    private ListView listView;
    private CustomArrayAdapter adapter;
    private final List<String> rows = new ArrayList<String>();
    private final List<File> backupSets = new ArrayList<File>();

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setContentView(R.layout.activity_restore);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle("Restore whitelist backup");

        this.context = this;
        this.btnRestore = (Button) findViewById(R.id.btnApply);
        this.listView = (ListView) findViewById(R.id.listview_log);
        this.adapter = new CustomArrayAdapter(context, rows);
        this.listView.setAdapter((ListAdapter) adapter);
        this.listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                adapter.setPosition(position);
            }
        });

        this.btnRestore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int position = adapter.getCurrentPosition();
                if (position < 0 || position >= backupSets.size()) {
                    Toast.makeText(context, "Select a backup first", Toast.LENGTH_SHORT).show();
                    return;
                }
                final File selected = backupSets.get(position);
                new SimpleDialog(
                        RestoreActivity.this,
                        "RESTORE",
                        new SimpleDialog.SimpleDialogCallbacks() {
                            @Override
                            public void onClick(String identifier, boolean confirm, String item) {
                                if (confirm) {
                                    restore(selected);
                                }
                            }
                        },
                        "Restore backup?",
                        "Restore " + selected.getName() + "?\n\n"
                                + "The current files are backed up first, then the selected "
                                + "backup is written back to /system/etc.")
                        .show();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshBackups();
    }

    private void refreshBackups() {
        rows.clear();
        backupSets.clear();
        List<File> sets = WhitelistManager.getBackupSets();
        for (File dir : sets) {
            backupSets.add(dir);
            rows.add(WhitelistManager.describeBackup(dir));
        }
        if (rows.isEmpty()) {
            rows.add("No backup sets found");
        }
        adapter.notifyDataSetChanged();
    }

    private void restore(final File backupDir) {
        btnRestore.setEnabled(false);
        btnRestore.setText("Restoring...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<String> log = WhitelistManager.restoreBackupSet(backupDir);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            btnRestore.setEnabled(true);
                            btnRestore.setText("Restore");
                            refreshBackups();
                            new SimpleDialog(
                                    RestoreActivity.this,
                                    "Restore finished",
                                    join(log) + "\n\nReboot the head unit to apply the restored files.")
                                    .show();
                        }
                    });
                } catch (final Exception ex) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            btnRestore.setEnabled(true);
                            btnRestore.setText("Restore");
                            new SimpleDialog(
                                    RestoreActivity.this,
                                    "Restore failed",
                                    ex.getMessage())
                                    .show();
                        }
                    });
                }
            }
        }).start();
    }

    private static String join(List<String> lines) {
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(line);
        }
        return builder.toString();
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
