# Windows Development and On-Device Testing

Build on Windows and verify on a physical Android device with `adb`. Commands are for
PowerShell and run from the repository root. For building on the device itself, see
[termux-development.md](termux-development.md).

## Requirements

- JDK 25 (the JDK bundled with Android Studio also works).
- Android SDK platform 35 and platform tools.
- An Android device with USB or wireless debugging enabled.

Gradle comes with the repository (`.\gradlew.bat`).

## SDK Location

Create the git-ignored `local.properties`:

```properties
sdk.dir=C\:\\Users\\<user>\\AppData\\Local\\Android\\Sdk
```

A new git worktree does not get this file. Either copy it or set the variable for the
current terminal:

```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
```

## Build and Test

Run the full verification, unit and end-to-end suites included, before finishing a change:

```powershell
.\gradlew.bat testDebugAll assembleDebug --no-daemon --warning-mode all --rerun-tasks
```

The APK is written to `app\build\outputs\apk\debug\app-debug.apk`.

## Verify on the Device

Do this after every app feature or fix. A passing build does not show that the screen
looks or behaves correctly. The commands below are the manual steps; the rules for driving
the phone (locked screen, taps, test data) are in `.agents/skills/android-device-testing/SKILL.md`.

Add `adb` to the current terminal:

```powershell
$env:Path += ";$env:LOCALAPPDATA\Android\Sdk\platform-tools"
```

Check that the device is listed as `device`:

```powershell
adb devices
```

Install the APK, keeping the app data:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Open the app:

```powershell
adb shell am start -n com.termux.agent/.presentation.MainActivity
```

Capture the screen:

```powershell
adb shell screencap -p /sdcard/termux-agent-screen.png
```

```powershell
adb pull /sdcard/termux-agent-screen.png $env:TEMP
```

Check the affected screen, with the keyboard open for input changes, and in dark and
light themes for Compose changes. If no device is connected, say so in the report.

## Troubleshooting

- `more than one device/emulator`: an emulator is running too. Pass the phone's serial
  from `adb devices` to every command, as in `adb -s <serial> install -r ...`.

- `unauthorized` in `adb devices`: accept the debugging prompt on the device.
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: the installed APK was signed with another key,
  for example one built in Termux. Uninstalling it first removes the app data, including
  the saved SSH configuration.
