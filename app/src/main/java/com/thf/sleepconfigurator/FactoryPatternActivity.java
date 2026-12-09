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

import java.util.ArrayList;
import java.util.List;

public class FactoryPatternActivity extends AppCompatActivity implements View.OnClickListener {

    private Context context;
    private ListView patternList;
    private CustomArrayAdapter adapter;
    private Button btnExpand;
    private Button btnCancelExpansion;
    private final List<String> rows = new ArrayList<String>();
    private final List<WhitelistManager.FactoryPattern> patterns =
            new ArrayList<WhitelistManager.FactoryPattern>();
    private boolean busy = false;

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setContentView(R.layout.activity_patterns);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle("Factory wildcard patterns");

        this.context = this;
        this.patternList = (ListView) findViewById(R.id.patternList);
        this.btnExpand = (Button) findViewById(R.id.btnExpand);
        this.btnCancelExpansion = (Button) findViewById(R.id.btnCancelExpansion);
        this.adapter = new CustomArrayAdapter(context, rows);
        this.patternList.setAdapter((ListAdapter) adapter);
        this.btnExpand.setOnClickListener(this);
        this.btnCancelExpansion.setOnClickListener(this);
        this.patternList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                adapter.setPosition(position);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadPatterns();
    }

    private void loadPatterns() {
        if (busy) {
            return;
        }
        busy = true;
        setButtonsEnabled(false);
        rows.clear();
        rows.add("Loading factory patterns...");
        adapter.notifyDataSetChanged();

        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<WhitelistManager.FactoryPattern> loaded =
                        WhitelistManager.getFactoryPatterns();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        patterns.clear();
                        patterns.addAll(loaded);
                        renderRows();
                        busy = false;
                        setButtonsEnabled(true);
                    }
                });
            }
        }).start();
    }

    private void renderRows() {
        rows.clear();
        if (patterns.isEmpty()) {
            rows.add("No factory wildcard patterns found.");
        } else {
            for (WhitelistManager.FactoryPattern pattern : patterns) {
                rows.add(describe(pattern));
            }
        }
        adapter.notifyDataSetChanged();
    }

    private String describe(WhitelistManager.FactoryPattern pattern) {
        if (pattern.suspendLiteralStar) {
            return "[" + pattern.type.getTitle() + "] " + pattern.pattern
                    + " — '*' is not a wildcard in this file; no expansion available";
        }
        String value = "[" + pattern.type.getTitle() + "] " + pattern.pattern
                + " — " + pattern.coveredPackages.size() + " installed app(s)";
        if (pattern.pendingExpansion) {
            value += "  [PENDING EXPANSION]";
        }
        if (pattern.coveredPackages.isEmpty()) {
            value += "  [cannot expand]";
        }
        return value;
    }

    private WhitelistManager.FactoryPattern selectedPattern() {
        int position = adapter.getCurrentPosition();
        if (position < 0 || position >= patterns.size()) {
            return null;
        }
        return patterns.get(position);
    }

    @Override
    public void onClick(View view) {
        WhitelistManager.FactoryPattern pattern = selectedPattern();
        if (pattern == null) {
            Toast.makeText(this, "Select a pattern first", Toast.LENGTH_SHORT).show();
            return;
        }

        if (view.getId() == R.id.btnExpand) {
            expand(pattern);
        } else if (view.getId() == R.id.btnCancelExpansion) {
            cancelExpansion(pattern);
        }
    }

    private void expand(final WhitelistManager.FactoryPattern pattern) {
        if (pattern.suspendLiteralStar) {
            Toast.makeText(this,
                    "'*' is not a wildcard in suspend_kill_whitelist.txt",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (pattern.pendingExpansion) {
            Toast.makeText(this, "This pattern is already pending expansion",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (pattern.coveredPackages.isEmpty()) {
            Toast.makeText(this, "No installed apps match this pattern",
                    Toast.LENGTH_LONG).show();
            return;
        }

        String details = "Pattern: " + pattern.pattern + "\n"
                + "File: " + pattern.type.getFileName() + "\n"
                + "Covered installed apps: " + pattern.coveredPackages.size() + "\n\n"
                + preview(pattern.coveredPackages) + "\n\n"
                + "Expanding will REMOVE the wildcard line and write explicit entries "
                + "for these installed apps. New apps that would have matched the old "
                + "wildcard will not be allowed automatically.\n\n"
                + "A backup is created before writing.";

        new SimpleDialog(
                this,
                "EXPAND",
                new SimpleDialog.SimpleDialogCallbacks() {
                    @Override
                    public void onClick(String identifier, boolean confirm, String item) {
                        if (!confirm) {
                            return;
                        }
                        if (!WhitelistManager.setPatternExpanded(
                                pattern.type, pattern.pattern, true)) {
                            Toast.makeText(context,
                                    "Pattern could not be expanded",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        Toast.makeText(context,
                                "Expansion pending. Go back to Select apps to uncheck "
                                        + "individual apps, then apply.",
                                Toast.LENGTH_LONG).show();
                        loadPatterns();
                    }
                },
                "Expand " + pattern.pattern + "?",
                details)
                .show();
    }

    private void cancelExpansion(final WhitelistManager.FactoryPattern pattern) {
        if (!pattern.pendingExpansion) {
            Toast.makeText(this, "This pattern is not pending expansion",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        new SimpleDialog(
                this,
                "CANCEL",
                new SimpleDialog.SimpleDialogCallbacks() {
                    @Override
                    public void onClick(String identifier, boolean confirm, String item) {
                        if (!confirm) {
                            return;
                        }
                        WhitelistManager.setPatternExpanded(
                                pattern.type, pattern.pattern, false);
                        Toast.makeText(context, "Expansion cancelled", Toast.LENGTH_SHORT).show();
                        loadPatterns();
                    }
                },
                "Cancel expansion?",
                "The wildcard will stay in place and the pending per-app changes for "
                        + "packages covered by " + pattern.pattern + " will be discarded.")
                .show();
    }

    private void setButtonsEnabled(boolean enabled) {
        btnExpand.setEnabled(enabled);
        btnCancelExpansion.setEnabled(enabled);
    }

    private static String preview(List<String> packages) {
        int limit = Math.min(packages.size(), 40);
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < limit; i++) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(packages.get(i));
        }
        if (packages.size() > limit) {
            builder.append('\n').append("... and ")
                    .append(packages.size() - limit).append(" more");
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
