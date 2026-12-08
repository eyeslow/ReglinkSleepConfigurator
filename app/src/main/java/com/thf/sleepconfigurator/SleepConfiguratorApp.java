package com.thf.sleepconfigurator;

import android.app.Application;

import com.thf.sleepconfigurator.utils.WhitelistManager;

public class SleepConfiguratorApp extends Application {
    public static boolean DEBUG = false;
    private static final String TAG = "ReglinkSleepConfigurator";
    private static SleepConfiguratorApp sInstance;

    public static SleepConfiguratorApp getInstance() {
        return sInstance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        DEBUG = Boolean.parseBoolean(getString(R.string.DEBUG));
        WhitelistManager.init(getApplicationContext());
    }
}
