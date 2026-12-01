<div align="center">

<img src="images/logo.svg" width="128" height="128" alt="BiBi IME Bridge">

# BiBi IME Bridge

**Standalone LSPosed / LSPatch bridge module for BiBi Keyboard**

Lets the floating ball preview and insert recognition text through the current third-party keyboard, and optionally adds hold-to-record or long-press IME switching at the bottom of a compatible IME.

[简体中文](README.md) | English

</div>

> **Advanced feature**: The module runs inside selected third-party keyboard processes and requires LSPosed or LSPatch. Limit its scope to keyboards that use the bridge.

## ✨ What it provides

| Capability | Description |
| ---------- | ----------- |
| Floating-ball text insertion | The current third-party IME commits final recognition text directly |
| Streaming preview | Displays partial results as composing text when supported and cleans them up on finish/cancel |
| Keyboard visibility | Reports IME panel visibility without relying only on Accessibility detection |
| In-IME recording | By default, hold the bottom touch area to record. Audio frames go to the local BiBi Keyboard companion while recording. Release to stop. |
| Long-press IME switch | Optionally use that same touch area to switch to another enabled input method instead of recording |

The module does **not** run ASR or AI post-processing. Recording orchestration, provider selection, backup engines, history, and final processing remain owned by BiBi Keyboard.

## 📋 Requirements

- Android 8.0 (API 26) or later
- The local BiBi Keyboard companion (`com.brycewg.asrkb`)
- A working ASR provider configured in BiBi Keyboard
- One of these environments:
  - a rooted device with LSPosed installed and enabled
  - a device where you can patch the target keyboard APK with LSPatch
- A target keyboard based on the standard Android `InputMethodService`; heavily customized or integrity-protected IMEs may be incompatible

The “target IME” is the third-party keyboard you normally use and want BiBi Keyboard to insert text through. Select that keyboard in the LSPosed scope—**not** BiBi Keyboard itself.

## 📦 Download & install

Build this copy with `sh gradlew :app:assembleRelease`. Sign the APK in `app/build/outputs/apk/release/` with your local key for installation.

### Install with LSPosed

1. Install this module APK
2. Open LSPosed Manager and enable **BiBi IME Bridge**
3. Open its scope and select **only** the third-party keyboard(s) you want to bridge
4. Do not add the BiBi Keyboard companion to the scope
5. Force-stop and reopen the target keyboard; reboot the device if it still does not activate
6. Switch to the target keyboard, then refresh bridge status in BiBi Keyboard

Do not select the Android system framework or unrelated apps. A wider scope does not add functionality.

### Install with LSPatch

1. In LSPatch, select the third-party keyboard APK you want to bridge
2. Patch it with this module as an embedded module
3. Install the patched keyboard and select it as the current IME
4. When the keyboard is updated, patch the new APK again

> LSPatch changes the APK signature. LSPosed modules may cause system instability. Back up the keyboard’s configuration first and make sure you have a rescue method.

## 🚀 Enable it in BiBi Keyboard

1. Open `Settings → UI & Interaction → Floating Settings`
2. Enable “IME bridge text insertion”. To record from the keyboard, open the bridge module settings, show the bottom touch area, and select a recording gesture
3. Focus a normal text field and keep the target keyboard open
4. Tap “IME bridge status” to refresh detection
5. Confirm that it shows the correct target keyboard and an active input connection

Floating-ball results now prefer insertion through the target IME.

The bridge blocks fields the app marks as text, web, or numeric passwords. A numeric field or verification-code field gets this protection only when the app marks it as a password.

## 🔒 Permissions and privacy

- Keyboard visibility and voice sessions are shared only with the local companion `com.brycewg.asrkb`.
- During a voice preview, the keyboard checks nearby text locally to prevent overwriting unrelated input when focus or the cursor moves.
- When you start in-IME recording, microphone audio goes to the companion app. Its selected recognition provider determines whether that audio leaves the device.
- Other local apps can query the module’s read-only settings provider for touch area and gesture settings, including the configured keyboard-switch target.

## 🛠 Development notes

This repository is an independent Gradle project and git repo. It is not included by the main BiBi Keyboard `settings.gradle.kts`. The main app remains independent from Xposed APIs; this module only runs inside a hooked third-party input method.

- Package: `com.brycewg.asrkb.imebridge`
- Min SDK: Android 8.0 (API 26)
