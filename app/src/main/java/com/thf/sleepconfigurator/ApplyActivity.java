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

import com.thf.sleepconfigurator.utils.CustomArrayAdapter;
import com.thf.sleepconfigurator.utils.SimpleDialog;
import com.thf.sleepconfigurator.utils.WhitelistManager;

import java.util.ArrayList;
import java.util.List;

public class ApplyActivity extends AppCompatActivity implements View.OnClickListener {

    private Context context;
    private Button btnApply;
    private Button btnBack;
    private ListView changeList;
    private ListView logList;
    private CustomArrayAdapter changeAdapter;
    private CustomArrayAdapter logAdapter;
    private final List<String> changes = new ArrayList<String>();
    private final List<String> log = new ArrayList<String>();
    private boolean busy = false;
    private boolean finished = false;

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setContentView(R.layout.activity_apply);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle("Apply Reglink whitelist changes");

        this.context = this;
        this.btnApply = (Button) findViewById(R.id.btnApply);
        this.btnBack = (Button) findViewById(R.id.btnBack);
        this.btnApply.setOnClickListener(this);
        this.btnBack.setOnClickListener(this);

        this.changeList = (ListView) findViewById(R.id.changeList);
        this.logList = (ListView) findViewById(R.id.listview_log);
        this.changeAdapter = new CustomArrayAdapter(context, changes);
        this.logAdapter = new CustomArrayAdapter(context, log);
        this.changeList.setAdapter((ListAdapter) changeAdapter);
        this.logList.setAdapter((ListAdapter) logAdapter);

        changes.addAll(WhitelistManager.getPendingSummary());
        this.changeAdapter.notifyDataSetChanged();

        if (changes.isEmpty()) {
            log.add("No pending changes. Go back and select packages first.");
            this.btnApply.setEnabled(false);
        } else {
            log.add("Click Apply to write the whitelist files. A backup is created first.");
        }
        this.logAdapter.notifyDataSetChanged();
    }

    @Override
    public void onClick(View view) {
        switch (view.getId()) {
            case R.id.btnBack:
                finish();
                return;
            case R.id.btnApply:
                if (this.busy) {
                    return;
                }
                if (this.finished) {
                    finish();
                    return;
                }
                new SimpleDialog(
                        this,
                        "APPLY",
                        new SimpleDialog.SimpleDialogCallbacks() {
                            @Override
                            public void onClick(String identifier, boolean confirm, String item) {
                                if (confirm) {
                                    applyChanges();
                                }
                            }
                        },
                        "Apply changes?",
                        buildConfirmationMessage())
                        .show();
                return;
            default:
                return;
        }
    }

    private String buildConfirmationMessage() {
        String message = "The app will back up the current three whitelist files, "
                + "remount /system read-write, write the new entries, "
                + "and remount /system read-only again.";
        if (WhitelistManager.hasFactoryChanges()) {
            message += "\n\nWARNING: This operation also modifies factory/default "
                    + "whitelist entries or expands wildcard rules. Review the change "
                    + "list above before continuing.";
        }
        return message;
    }

    private void applyChanges() {
        this.busy = true;
        this.btnApply.setEnabled(false);
        this.btnApply.setText("Working...");
        this.log.clear();
        this.log.add("Preparing whitelist update...");
        this.logAdapter.notifyDataSetChanged();

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<String> result = WhitelistManager.applyPendingChanges();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            appendLog(result);
                            busy = false;
                            finished = true;
                            changes.clear();
                            changeAdapter.notifyDataSetChanged();
                            btnApply.setEnabled(true);
                            btnApply.setText("Done");
                            new SimpleDialog(
                                    ApplyActivity.this,
                                    "Done",
                                    "Whitelist files were updated successfully.\n\n"
                                            + "Reboot the head unit to apply the changes.\n\n"
                                            + "A backup was saved to the app's external files folder.")
                                    .show();
                        }
                    });
                } catch (final Exception ex) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            log.add("ERROR: " + ex.getMessage());
                            logAdapter.notifyDataSetChanged();
                            busy = false;
                            btnApply.setEnabled(true);
                            btnApply.setText("Apply changes");
                            new SimpleDialog(
                                    ApplyActivity.this,
                                    "Apply failed",
                                    ex.getMessage())
                                    .show();
                        }
                    });
                }
            }
        }).start();
    }

    private void appendLog(List<String> lines) {
        if (lines != null) {
            log.addAll(lines);
        }
        logAdapter.notifyDataSetChanged();
        if (logList.getCount() > 0) {
            logList.setSelection(logList.getCount() - 1);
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

    @Override
    public void onBackPressed() {
        if (busy) {
            Toast.makeText(this, "Please wait for the write to finish", Toast.LENGTH_SHORT).show();
            return;
        }
        super.onBackPressed();
    }
}
