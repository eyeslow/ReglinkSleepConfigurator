# JunsunSleepConfigurator

JunsunSleepConfigurator is an Android application for configuring app behavior used by the Junsun Android head unit sleep/quick-boot system.

The app reads the system quick-boot configuration at `/vendor/etc/qb_list.xml`, lists installed apps, and lets the user add apps to the white or yellow list. It can also set the Android `WAKE_LOCK` AppOps state for selected apps. Changes are made with a root shell, and the app creates backups before modifying the system configuration.

> [!WARNING]
> This application modifies system files and AppOps settings using root privileges. Use it only on a compatible Junsun head unit or another device with an equivalent `/vendor/etc/qb_list.xml` setup. Incorrect changes may affect system startup or sleep behavior.

## Features

- Select installed apps for quick-boot configuration
- Choose whether an app is:
  - White-listed
  - Yellow-listed
  - Removed from the configurable list
- Create a timestamped backup of `qb_list.xml`
- Restore a previous backup
- Set `WAKE_LOCK` AppOps to `allow` or `ignore` for selected apps
- Display which apps are already present in the system configuration

## Requirements

- Android 5.0 (API 21) or newer
- A compatible Junsun device or system configuration
- Root access, with a working `su` implementation
- Read/write access to external storage
- `/vendor/etc/qb_list.xml` for production use

The repository is configured for a debug build that writes `qb_list.xml` to the app's external files directory instead of `/vendor/etc`. Debug mode is currently enabled in `app/src/main/res/values/strings.xml`.

## How It Works

1. Open **Select apps** from the main preferences screen.
2. Review the installed apps and mark them as white, yellow, or removed.
3. Continue to the apply screen to review the changes.
4. Confirm the operation. The app creates a backup, modifies a temporary configuration file, and copies it to `/vendor/etc/qb_list.xml`.
5. Reboot the device to apply the system configuration.

JunsunSleepConfigurator writes entries between markers in `qb_list.xml`:

```xml
<!--added by JunsunSleepConfigurator - START-->
<app_whitelist name="com.example.app" />
<app_yellowlist name="com.example.app" />
<!--added by JunsunSleepConfigurator - END-->
```

Entries outside these markers are treated as factory/default entries and are not modified.

## Debug Mode

Debug mode is controlled by:

```xml
<string name="DEBUG">true</string>
```

In debug mode:

- The app does not overwrite `/vendor/etc/qb_list.xml`
- Shell commands are executed directly instead of through `su`
- The working file is placed in the app's external files directory
- The app may display an **App in debug mode** warning

Set `DEBUG` to `false` only after reviewing the device-specific paths and root commands.

## Build

### Prerequisites

- Android Studio or the Android SDK
- JDK 11
- Gradle 7.4.2 wrapper
- Android compile SDK 32
- Android build tools 33.0.0

### Build from the command line

```bash
git clone https://github.com/TorstenH82/JunsunSleepConfigurator.git
cd JunsunSleepConfigurator
./gradlew assembleDebug
```

On Windows:

```powershell
gradlew.bat assembleDebug
```

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Permissions

The app declares or requests:

- Storage read/write access
- Superuser access
- System alert window access
- Query all packages
- Get tasks

These permissions are used to discover apps, modify system configuration, and manage root-shell operations.

## Project Structure

```text
app/src/main/
├── AndroidManifest.xml
├── java/com/thf/sleepconfigurator/
│   ├── MainActivity.java
│   ├── ListActivity.java
│   ├── ApplyActivity.java
│   ├── RestoreActivity.java
│   └── utils/
└── res/
    ├── layout/
    ├── values/
    └── xml/preferences.xml
```

## Technical Details

- Language: Java
- UI: AndroidX AppCompat and Preferences
- Minimum SDK: 21
- Target SDK: 30
- Compile SDK: 32
- Version: 1.4.5 alpha
- Root/file operations: `su` process and shell commands
- JSON support: Gson

## Disclaimer

This project is experimental and is intended for compatible rooted Android head units. Back up the original `/vendor/etc/qb_list.xml` before use. The author is not responsible for damage, boot problems, or loss of functionality caused by modifying system files or AppOps settings.
