package com.thf.sleepconfigurator;

import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.thf.sleepconfigurator.utils.ActivityUtil;
import com.thf.sleepconfigurator.utils.AppData;
import com.thf.sleepconfigurator.utils.SimpleDialog;
import com.thf.sleepconfigurator.utils.WhitelistManager;
import com.thf.sleepconfigurator.utils.WhitelistType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

public class ListActivity extends AppCompatActivity implements View.OnClickListener {

    private static MyAdapter adapter;
    private static final int MENU_FACTORY_PATTERNS = 1001;

    private Button btnCancel;
    private Button btnNext;
    private Context context;
    private ProgressBar progressBar;
    private RecyclerView recyclerView;
    private TextView listHint;

    private final EnumMap<WhitelistType, WhitelistManager.Snapshot> snapshots =
            new EnumMap<WhitelistType, WhitelistManager.Snapshot>(WhitelistType.class);
    private List<AppData> appList = new ArrayList<AppData>();

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setContentView(R.layout.activity_list);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle("Reglink app whitelists");

        this.context = getApplicationContext();
        this.progressBar = (ProgressBar) findViewById(R.id.progressBar);
        this.recyclerView = (RecyclerView) findViewById(R.id.listView);
        this.listHint = (TextView) findViewById(R.id.listHint);
        this.btnCancel = (Button) findViewById(R.id.btnCancel);
        this.btnNext = (Button) findViewById(R.id.btnNext);
        this.btnCancel.setOnClickListener(this);
        this.btnNext.setOnClickListener(this);

        applyFactoryEditingSetting();
        updateHint();

        this.recyclerView.setHasFixedSize(true);
        this.recyclerView.setItemAnimator(new DefaultItemAnimator());
        this.recyclerView.setLayoutManager(new LinearLayoutManager(this));
        adapter = new MyAdapter(this.appList);
        this.recyclerView.setAdapter(adapter);

        loadSnapshots(true);

        this.progressBar.setVisibility(View.VISIBLE);
        ActivityUtil activityUtil = new ActivityUtil(getApplicationContext(), "app");
        activityUtil.register(new ActivityUtil.ActivityUtilCallbacks() {
            @Override
            public void onDataLoaded(List<AppData> list) {
                ListActivity.this.appList = list;
                adapter.setItems(list);
                ListActivity.this.progressBar.setVisibility(View.GONE);
                ListActivity.this.btnNext.setVisibility(View.VISIBLE);
                ListActivity.this.btnCancel.setVisibility(View.VISIBLE);
            }
        });
        activityUtil.startProgress();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyFactoryEditingSetting();
        updateHint();
        // The user may return here after applying a change. Reload the files so
        // the checkboxes reflect what is actually on disk.
        if (adapter != null && !appList.isEmpty()) {
            loadSnapshots(false);
            adapter.notifyDataSetChanged();
        }
    }

    private void applyFactoryEditingSetting() {
        boolean enabled = getSharedPreferences("USERDATA", 0)
                .getBoolean("advanced_factory_editing", false);
        WhitelistManager.setFactoryEditingEnabled(enabled);
    }

    private void updateHint() {
        String hint = "Auto = autostart, Bg = background, Sleep = survive suspend. "
                + "Factory rules stay locked until expanded in Factory patterns.";
        if (WhitelistManager.isFactoryEditingEnabled()) {
            hint += " Advanced mode: exact factory lines can be removed.";
        }
        listHint.setText(hint);
    }

    private void loadSnapshots(boolean showDialog) {
        snapshots.clear();
        List<String> missing = new ArrayList<String>();
        for (WhitelistType type : WhitelistType.values()) {
            try {
                snapshots.put(type, WhitelistManager.readSnapshot(type));
            } catch (IOException ex) {
                missing.add(type.getFileName() + ": " + ex.getMessage());
            }
        }
        if (showDialog && !missing.isEmpty()) {
            new SimpleDialog(this, "Some whitelist files are unavailable",
                    join(missing)).show();
        }
    }

    @Override
    public void onClick(View view) {
        switch (view.getId()) {
            case R.id.btnCancel:
                WhitelistManager.clearPendingChanges();
                finish();
                return;
            case R.id.btnNext:
                if (!WhitelistManager.hasPendingChanges()) {
                    Toast.makeText(this, "No changes selected", Toast.LENGTH_SHORT).show();
                    return;
                }
                startActivity(new Intent(this, ApplyActivity.class));
                return;
            default:
                return;
        }
    }

    @Override
    public void onBackPressed() {
        WhitelistManager.clearPendingChanges();
        super.onBackPressed();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, MENU_FACTORY_PATTERNS, 0, "Factory patterns");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            WhitelistManager.clearPendingChanges();
            finish();
            return true;
        }
        if (item.getItemId() == MENU_FACTORY_PATTERNS) {
            startActivity(new Intent(this, FactoryPatternActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private class MyViewHolder extends RecyclerView.ViewHolder {
        CheckBox cbAuto;
        CheckBox cbBackground;
        CheckBox cbSleep;
        ImageView itemChanged;
        ImageView logo;
        TextView name;
        TextView packageName;

        MyViewHolder(View view) {
            super(view);
            this.cbAuto = (CheckBox) view.findViewById(R.id.cbAuto);
            this.cbBackground = (CheckBox) view.findViewById(R.id.cbBackground);
            this.cbSleep = (CheckBox) view.findViewById(R.id.cbSleep);
            this.name = (TextView) view.findViewById(R.id.itemName);
            this.packageName = (TextView) view.findViewById(R.id.itemPackageName);
            this.logo = (ImageView) view.findViewById(R.id.itemLogo);
            this.itemChanged = (ImageView) view.findViewById(R.id.itemChanged);
        }
    }

    public class MyAdapter extends RecyclerView.Adapter<MyViewHolder> {
        private List<AppData> items;

        MyAdapter(List<AppData> list) {
            this.items = list;
        }

        @Override
        public MyViewHolder onCreateViewHolder(ViewGroup viewGroup, int i) {
            return new MyViewHolder(LayoutInflater.from(viewGroup.getContext())
                    .inflate(R.layout.item_view, viewGroup, false));
        }

        @Override
        public void onBindViewHolder(final MyViewHolder holder, int position) {
            final AppData app = this.items.get(position);
            final String packageName = app.getPackageName();

            holder.name.setText(app.getName());
            Drawable icon = app.getIcon(context);
            if (icon != null) {
                holder.logo.setImageDrawable(icon);
            }

            bindToggle(holder, holder.cbAuto, WhitelistType.AUTORUN, packageName);
            bindToggle(holder, holder.cbBackground, WhitelistType.BACKGROUND, packageName);
            bindToggle(holder, holder.cbSleep, WhitelistType.SUSPEND, packageName);

            String label = packageName;
            for (WhitelistType type : WhitelistType.values()) {
                WhitelistManager.Snapshot snapshot = snapshots.get(type);
                if (snapshot == null) {
                    continue;
                }
                if (WhitelistManager.isFactoryPatternCovered(type, packageName, snapshot)) {
                    label = packageName + "   [factory rule]";
                    break;
                }
                if (WhitelistManager.isFactoryExactEntry(type, packageName, snapshot)) {
                    label = packageName + (WhitelistManager.isFactoryEditingEnabled()
                            ? "   [factory - editable]" : "   [factory]");
                }
            }
            holder.packageName.setText(label);

            boolean changed = false;
            for (WhitelistType type : WhitelistType.values()) {
                if (WhitelistManager.hasPendingChange(type, packageName)) {
                    changed = true;
                    break;
                }
            }
            holder.itemChanged.setVisibility(changed ? View.VISIBLE : View.GONE);
        }

        private void bindToggle(
                final MyViewHolder holder,
                final CheckBox checkBox,
                final WhitelistType type,
                final String packageName) {
            final WhitelistManager.Snapshot snapshot = snapshots.get(type);
            checkBox.setOnCheckedChangeListener(null);

            if (snapshot == null) {
                checkBox.setChecked(false);
                checkBox.setEnabled(false);
                return;
            }

            final boolean factoryPattern = WhitelistManager.isFactoryPatternCovered(
                    type, packageName, snapshot);
            final boolean factoryExact = WhitelistManager.isFactoryExactEntry(
                    type, packageName, snapshot);
            final boolean editable = !factoryPattern
                    && (!factoryExact || WhitelistManager.isFactoryEditingEnabled());

            checkBox.setChecked(WhitelistManager.isSelected(type, packageName, snapshot));
            checkBox.setEnabled(editable);

            checkBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    boolean changed = WhitelistManager.setPending(
                            type, packageName, isChecked, snapshot);
                    if (factoryExact && changed) {
                        Toast.makeText(context,
                                "Factory entry removal pending; review it in Apply",
                                Toast.LENGTH_LONG).show();
                    }
                    int positionNow = holder.getAdapterPosition();
                    if (positionNow != RecyclerView.NO_POSITION) {
                        notifyItemChanged(positionNow);
                    }
                }
            });
        }

        @Override
        public int getItemCount() {
            return this.items.size();
        }

        public void setItems(List<AppData> list) {
            this.items = list;
            notifyDataSetChanged();
        }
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
}
