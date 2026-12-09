# Reglink Sleep Configurator

An on-device Android app for editing the three Reglink whitelist files that
control app autostart, background lifetime, and ACC-off suspend behaviour.

It is a rewrite of `JunsunSleepConfigurator` for the Reglink platform. The UI and
file format are different: Reglink uses plain-text package lists, not
`/vendor/etc/qb_list.xml`.

The write flow follows the on-device `mount -o rw,remount /system` /
`mount -o ro,remount /system` procedure from the Reglink auto-start guide:
<https://gist.github.com/andrecuellar/3c39b4f1bdc03a5c4e97336217f13c38>

> [!WARNING]
> This app modifies files in `/system/etc` and therefore needs write/remount
> permission for `/system`. The app tries a direct `sh -c` first and then uses
> the head unit's local ADB daemon on port 5555 (loopback or local IPv4) when the
> app process itself cannot write. It does not invoke `su`. It creates a
> timestamped backup before every write, remounts `/system` read-write only for
> the write, and remounts it read-only afterwards. Use it only on a compatible
> Reglink head unit. A bad whitelist can affect autostart/sleep behaviour; keep a
> backup and know how to restore it.

## Reglink whitelists

The app manages:

| File | Purpose |
|---|---|
| `/system/etc/reglink_autorun_whitelist.txt` | Packages allowed to auto-start / start from persistent or broadcast hosting |
| `/system/etc/reglink_background_app_whitelist.txt` | Packages allowed to stay in the background on Reglink builds that read this file |
| `/system/etc/suspend_kill_whitelist.txt` | Packages that survive the ACC-off suspend kill pass |

Each file is one package name per line. The formats differ in detail:

- `reglink_autorun_whitelist.txt` supports glob-style `*` wildcards such as
  `com.tencent.*`.
- `suspend_kill_whitelist.txt` uses exact or prefix matching; it does **not**
  support `*`.
- Existing lines outside the app's marker block are factory/default entries.
  Exact lines can be edited only when **Advanced: edit exact factory entries**
  is enabled. Wildcard/prefix rules stay locked until they are explicitly
  expanded from **Factory wildcard patterns**.

## Safe write flow

The app follows the on-device procedure documented in the Reglink auto-start
guide:

1. Read the current files.
2. Create a timestamped backup set in the app's external files directory.
3. Generate the new file contents locally.
4. Run **one** privileged shell script that:
   - remounts `/system` read-write;
   - verifies write access with a temporary test file;
   - copies each existing target to a sibling staging file;
   - writes the new content into the staging file;
   - restores owner/mode and SELinux context;
   - atomically renames the staging file over the target (`mv`);
   - runs `sync`;
   - remounts `/system` read-only;
   - prints `__OK__`.
   A power loss before the rename leaves the original target untouched.
5. Read the files back and compare them with the intended content.
6. If verification fails, roll back from the backup.

This is one privileged shell operation. The app does **not** invoke `su`. It
first runs the script with a normal `sh -c` from the app process. If that process
cannot write/remount `/system`, it opens a local ADB shell on port 5555 and runs
the same script there. ADB over Wi-Fi is enabled on these Reglink units at every
boot, usually without an ADB key.

## Managed block

In normal mode, the app only edits the block between:

```text
# >>> ReglinkSleepConfigurator >>>
com.example.app
# <<< ReglinkSleepConfigurator <<<
```

Outside advanced factory edits, everything outside the app block is preserved
(apart from line-ending normalisation and removal of blank lines when the file
is rewritten). Advanced mode may remove selected exact factory lines, and
expanding a wildcard replaces that rule with explicit entries. Blank lines are
deliberately removed: the suspend reader does not skip them, and an empty
whitelist entry would match every package through `startsWith("")`.
Reglink's `suspend_kill_whitelist` reader ignores `#` lines. The autorun reader
does not skip comments, but a `#` line can never match a package name, so the
markers are harmless.

If you previously added lines manually with `echo ... >> file`, the app treats
them as factory entries. An exact line can be removed with advanced mode; a
line covered by a wildcard rule must first have that rule expanded.

## Factory entries and wildcards

The three files contain two kinds of pre-selected entries:

- **Exact factory lines**, e.g. `com.example.systemapp`
- **Wildcard/prefix rules**, e.g. `com.tencent.*`

An exact factory line can be toggled off when advanced mode is enabled. This
physically removes that line when the change is applied. A backup is created
first, and the apply screen warns that factory/default entries are being
modified.

A package covered by a wildcard rule cannot be removed individually while the
wildcard remains, because the firmware would still match it. The **Factory
wildcard patterns** screen handles these rules explicitly:

- It shows each wildcard, the file it belongs to, and the currently installed
  apps it covers.
- **Expand selected** removes the wildcard and writes explicit entries for the
  installed apps it currently covers.
- After expansion, those apps become individually editable in **Select apps**.
- Expanding warns that future apps matching the old wildcard will no longer be
  allowed automatically.
- A pattern with zero installed matches cannot be expanded.
- In `suspend_kill_whitelist.txt`, `*` is not a wildcard (the runtime uses
  exact/prefix matching), so the screen warns instead of expanding it.

## Using the app

1. Open **Select apps**.
2. Each app has three checkboxes:
   - **Auto** — `reglink_autorun_whitelist.txt`
   - **Bg** — `reglink_background_app_whitelist.txt`
   - **Sleep** — `suspend_kill_whitelist.txt`
3. Check the lists the app should be allowed in.
   - Exact factory entries are locked unless **Advanced: edit exact factory
     entries** is enabled.
   - Wildcard-covered apps stay locked until their rule is expanded from
     **Factory wildcard patterns**.
   - Changes are pending until you press **Next**.
4. Press **Next**, review the pending changes, and press **Apply changes**.
5. Reboot the head unit.

The **Review / apply pending changes** entry lets you return to a pending change
set. **Restore from backup** lists previous backup sets and restores all files
from one set. **Factory wildcard patterns** is also available from the action
bar inside **Select apps**.

## Diagnostics

**Root / system diagnostics** shows:

- app UID and whether the app process is direct root;
- local ADB connectivity on port 5555 and the `id` / `getenforce` output from
  the ADB shell;
- `id`, `getenforce`, and the current `/system` mount flags;
- build/device properties, including `sys.autorun.limit`,
  `persist.sys.block_auto_start`, `persist.suspend.clean_tasks`, and DuraSpeed
  properties;
- the three whitelist files, their size/readability, exact/wildcard/managed
  entry counts, blank-line warnings, and marker-block state.

**Test /system write** is an explicit, separate action. It remounts `/system`
read-write, creates and removes only `/system/etc/.reglink_write_test`, then
remounts `/system` read-only. It does not touch any whitelist.

## Safety notes

The app is deliberately conservative:

- It only writes the three known whitelist paths, checked by canonical path.
- Editing exact factory lines requires explicit advanced mode and a warning on
  the apply screen.
- Wildcard rules are never silently removed or narrowed. Expansion is an
  explicit, confirmed action and only materialises currently installed apps.
- It refuses unknown or malformed package entries.
- It refuses blank lines, because an empty `suspend_kill_whitelist` entry would
  match every package through `startsWith("")`.
- It backs up and byte-verifies all existing whitelist files before writing.
- It validates the generated content before remounting anything.
- It writes to a sibling staging file, copies the target's SELinux context, and
  atomically renames it over the target.
- It verifies the files after writing and rolls back from the byte-verified
  backup on failure.
- It remounts `/system` read-only on success and on script error paths, with a
  best-effort read-only remount if the privileged process is interrupted.
- It only uses local ADB (`127.0.0.1` and local interface addresses) on port
  5555, never a remote host.
- It refuses ADB servers that require authentication; no ADB key is generated or
  injected.
- It never deletes APKs, never modifies other system files, and never runs
  `reboot` or destructive commands.

A whitelist mistake cannot brick the unit: at worst an app does not autostart or
does not survive suspend. The normal fix is to restore a backup or delete the
managed marker block. Still, keep a backup and do not modify `/system/etc`
manually without one.

## Debug mode

`app/src/main/res/values/strings.xml` contains:

```xml
<string name="DEBUG">false</string>
```

Set it to `true` to test without touching `/system/etc`. In debug mode the app
copies the real whitelist files into its external files directory and edits
those copies only:

```text
/sdcard/Android/data/com.thf.sleepconfigurator/files/debug_system_etc/
```

The app shows a debug-mode warning at startup.

## Requirements

- Android 5.0 (API 21) or newer.
- A Reglink head unit with `/system/etc/reglink_autorun_whitelist.txt`,
  `/system/etc/reglink_background_app_whitelist.txt`, and
  `/system/etc/suspend_kill_whitelist.txt`.
- Write/remount permission for `/system` through either direct app privileges or
  the local ADB daemon on port 5555; no `su` is invoked by the app.
- Storage read/write access for backup sets.

The ADB path requires an **unprotected** local ADB daemon. If adbd sends an AUTH
token, the app refuses the connection with a clear message; it does not implement
RSA authentication or try to bypass it. An unauthenticated ADB port is also a
security risk for the whole network; this app connects only to loopback and the
device's own local IPv4 addresses.

If neither transport can remount or write `/system`, the write test reports the
exact failure.

Depending on the firmware version, the framework autostart gate may also require
`sys.autorun.limit=1` before `reglink_autorun_whitelist.txt` is enforced. This
app only edits the whitelist files; it does not change system properties.

## Build

The repository uses Gradle 7.4.2 and Android Gradle Plugin 7.2.1. Build with
JDK 17:

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew testDebugUnitTest assembleDebug
```

The unit tests cover exact factory removal, wildcard expansion, blank-line
protection, suspend prefix behavior, and preservation of an existing managed
block. The APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

The project uses `compileSdk 32` and `buildToolsVersion "33.0.0"`, matching the
original AndroidIDE setup. Adjust those values to the SDK/build-tools installed
on your machine if needed.

## Project structure

```text
app/src/main/
├── AndroidManifest.xml
├── java/com/thf/sleepconfigurator/
│   ├── MainActivity.java
│   ├── ListActivity.java
│   ├── ApplyActivity.java
│   ├── RestoreActivity.java
│   ├── DiagnosticsActivity.java
│   ├── FactoryPatternActivity.java
│   ├── SleepConfiguratorApp.java
│   └── utils/
│       ├── WhitelistType.java
│       ├── WhitelistManager.java
│       ├── SystemFileWriter.java
│       ├── RootShell.java
│       ├── AdbShellClient.java
│       ├── ActivityUtil.java
│       ├── AppData.java
│       ├── CustomArrayAdapter.java
│       └── SimpleDialog.java
└── res/
    ├── layout/
    ├── values/
    └── xml/preferences.xml
```

## Disclaimer

This project is experimental. Back up the original files before using it. The
author is not responsible for damage, boot problems, or loss of functionality
caused by modifying system files.
