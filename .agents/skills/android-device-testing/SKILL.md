---
name: android-device-testing
description: Use when checking a change on a physical phone from Windows with adb. Build, install, drive the UI and avoid disturbing the person using the device.
---

# On-device testing from Windows

`AGENTS.md` wins on any conflict. In Termux follow `docs/termux-development.md` instead: there the APK is copied to Downloads and there is no `adb`.

## Build and install

In Git Bash:

```bash
export ANDROID_HOME="$LOCALAPPDATA/Android/Sdk"
export JAVA_HOME="C:/Program Files/Android/Android Studio/jbr"
export MSYS_NO_PATHCONV=1
ADB="$ANDROID_HOME/platform-tools/adb.exe"
./gradlew assembleDebug --no-daemon
"$ADB" devices
"$ADB" install -r app/build/outputs/apk/debug/app-debug.apk
"$ADB" shell am start -n com.termux.agent/.presentation.MainActivity
```

`MSYS_NO_PATHCONV=1` stops Git Bash from rewriting device paths such as `/sdcard`.

If no device is listed, say so; a green build is not a device check.

If an emulator is running too, `adb` fails with `more than one device/emulator`: pass the
phone's serial to every command (`"$ADB" -s <serial> ...`).

## The phone belongs to someone

- Check the focused window before every batch of taps, and stop if it is not this app:
  `"$ADB" shell dumpsys window | grep mCurrentFocus`
- If the screen is locked, ask for it to be unlocked. Never type a PIN.
- Do not change system settings, and read only this app's notifications.
- Installing replaces the build on the phone, including uncommitted work from
  another worktree. Check `git worktree list` for it first and say what the new
  APK leaves out.
- Say which test conversations or files were left on the device.

## Drive the UI

- Find controls instead of guessing coordinates:
  `"$ADB" shell uiautomator dump /sdcard/ui.xml`, then read `text`, `content-desc` and `bounds`. Delete the file afterwards.
- Capture the screen and look at it:
  `"$ADB" exec-out screencap -p > screen.png`
- A tap during an animation or rotation can be lost: confirm its effect before the next step.
- `input text` takes `%s` for spaces and the device shell expands `$`, so keep test prompts plain.
- Agents can take more than 15 seconds to start the first time.

## Report

State what was seen on the device and what was only covered by automated tests.
