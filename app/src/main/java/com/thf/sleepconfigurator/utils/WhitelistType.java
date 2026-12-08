package com.thf.sleepconfigurator.utils;

/**
 * The three plain-text whitelist files used by Reglink head units.
 *
 * <p>All three files live in {@code /system/etc} and contain one package name per
 * line. The app only edits the block it owns; everything outside the block is
 * treated as a factory entry and is never changed.</p>
 */
public enum WhitelistType {
    AUTORUN("reglink_autorun_whitelist.txt", "Autostart"),
    BACKGROUND("reglink_background_app_whitelist.txt", "Background"),
    SUSPEND("suspend_kill_whitelist.txt", "Suspend / sleep");

    private final String fileName;
    private final String title;

    WhitelistType(String fileName, String title) {
        this.fileName = fileName;
        this.title = title;
    }

    public String getFileName() {
        return fileName;
    }

    public String getTitle() {
        return title;
    }

    public static WhitelistType fromExtra(String value) {
        if (value != null) {
            for (WhitelistType type : values()) {
                if (type.name().equals(value)) {
                    return type;
                }
            }
        }
        return AUTORUN;
    }
}
