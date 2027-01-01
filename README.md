# ForgeAI for Android

Forge is an Android voice and chat assistant with optional phone, Termux, SSH, and Ubuntu desktop controls. The app uses Google's Gemini API for conversation and reasoning; the wake phrase recognizer runs on the device.

> **Project status:** early public-development release. Review the permissions and command-control behavior before enabling integrations. The app can send audio, camera frames, screen content, and selected tool results to Gemini when those features are in use.

## Features

- Live voice chat, typed chat, image attachments, and live camera sharing.
- Configurable wake phrase with an offline Vosk recognizer. The bundled model is US English; voice conversations can use the configured languages and voice presets.
- Conversation sessions, saved memory, and editable `SOUL.md` / workspace context.
- Optional Android screen interaction through Android's Accessibility service. The user enables this in Android Settings.
- Optional Termux commands through Termux's `RUN_COMMAND` permission. Forge displays the command and asks before execution.
- Optional SSH command-line access to a computer.
- Optional Ubuntu GNOME Wayland desktop control through the companion in [`linux-desktop-agent`](linux-desktop-agent/README.md).
- Local clock, date, and greeting behavior.

Android app ID is currently `com.androidjarvis.assistant`. It is kept stable so future signed releases can update installations with the same signing key.

## Download and install

Download the APK attached to the latest GitHub Release. On Android, allow installation from the browser or file manager you used, then open the APK and install it. Forge requires Android 8.0 or newer.

The app needs a Gemini API key that you provide in **Settings → API key**. The source tree does not contain a shared key. Create and manage your own key with Google AI Studio. Do not paste it into source files, issues, screenshots, or pull requests.

The debug APK is large because it includes the offline wake-word model. Release APKs will also include that model.

## Build from source

### Requirements

- Android Studio with Android SDK Platform 35 and Build Tools installed.
- JDK 17.
- Internet access the first time Gradle resolves dependencies.

From the repository root:

```sh
./gradlew :app:assembleDebug
```

On Windows, run `gradlew.bat :app:assembleDebug`. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

To build an installable, signed release APK, configure the signing variables described in [`RELEASING.md`](RELEASING.md), then run:

```sh
./gradlew :app:assembleRelease
```

Without a signing key, Gradle can produce an unsigned release APK that Android cannot install as a normal app. Never commit a keystore or its passwords.

### Android build in Termux

The checked-in Gradle configuration is portable and does not refer to a developer's SDK path. If this Termux environment needs its packaged `aapt2`, pass the local override only for that build:

```sh
./gradlew -Pandroid.aapt2FromMavenOverride="$PREFIX/bin/aapt2" :app:assembleDebug
```

Do not add this device-specific path to `gradle.properties`.

## Optional integrations

### Termux

Install Termux and its add-ons from the same source, enable `allow-external-apps=true`, then grant Forge **Run commands in Termux environment** in Android app permissions. See [`termux-integration/README.md`](termux-integration/README.md). Termux runs with its normal app permissions; it does not provide root access.

### Ubuntu desktop

The desktop companion is for a logged-in Ubuntu GNOME Wayland session. It uses Ubuntu's RemoteDesktop and ScreenCast portals, and requires an explicit Ubuntu approval. Read [`linux-desktop-agent/README.md`](linux-desktop-agent/README.md) for setup and LAN/Tailscale pairing. Do not expose its port through a router.

### SSH

The remote computer must run an SSH server reachable from the phone. Configure the host and credentials in Forge's SSH settings. Keep SSH credentials private and use an account with only the permissions needed for your work.

## Permissions and data

Forge asks Android for permissions when related features are used. Depending on enabled features, these include microphone, camera, notifications/foreground microphone service, contacts, and phone calls. Accessibility access is separately enabled by the user in Android Settings. Termux and desktop integrations have their own setup and consent steps.

Voice audio, typed prompts, attached images, live camera frames, and information returned by tools may be sent to Google's Gemini service so it can answer or complete a request. Local chat and memory data are stored on the phone. SSH and Ubuntu connections send the requested commands or control actions to the configured computer. Review the app's permissions and Google's service terms before use; this is not an offline-only assistant.

Commands that change data or system state should be reviewed in the app's confirmation prompt. Stop a running command from Forge's Stop control when needed. Never give the app or its remote computer account privileges you do not intend it to use.

## Project map

| Path | Purpose |
| --- | --- |
| `app/src/main/java/.../live` | Gemini Live/chat clients, prompts, and session lifecycle |
| `app/src/main/java/.../wake` | On-device wake phrase recognition |
| `app/src/main/java/.../tools` | Android, Termux, SSH, and desktop tool dispatch |
| `app/src/main/java/.../data` | Preferences, chat sessions, memory, and workspace files |
| `app/src/main/java/.../ui` | Compose screens and visual components |
| `app/src/main/assets/model-en-us` | Bundled Vosk wake-word model |
| `termux-integration` | Termux setup notes |
| `linux-desktop-agent` | Ubuntu desktop companion |

## Contributing

Read [`CONTRIBUTING.md`](CONTRIBUTING.md) before opening a pull request. Please include the Android version, app version, steps to reproduce, and redacted logs for bug reports. Never include API keys, SSH credentials, pairing tokens, private keys, or personal screenshots.

## Public repository setup

Suggested GitHub description: **An Android voice and chat assistant with optional Termux, SSH, and Ubuntu Wayland controls.** Suggested topics: `android`, `kotlin`, `jetpack-compose`, `gemini-api`, `voice-assistant`, `termux`, `ssh`, `wayland`, `accessibility`. GitHub and search engines decide when a new public repository is indexed; metadata helps people find it but cannot guarantee ranking. Release and signing steps are in [`RELEASING.md`](RELEASING.md).

## License and third-party material

ForgeAI source code is available under the [MIT License](LICENSE). Bundled models and dependencies retain their own license terms; see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) before redistributing a build.
