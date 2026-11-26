# JARVIS for Android

Native Android assistant project built with Kotlin and Jetpack Compose.

## Current features

- Dark JARVIS-style Android interface.
- Existing optional cloud voice chat using Groq transcription/chat and ElevenLabs speech output.
- API keys are encrypted locally with Android Keystore AES-GCM.
- Local control centre: app launcher, saved notes/tasks, WorkManager reminders, activity log.
- Optional Android Accessibility navigation bridge (Back/Home/Recents) that only runs after the user enables the service.
- Privacy-minimised notification listener stores package identifiers and event times only.
- **Offline command mode**: local deterministic commands for time, date, battery level, media volume, flashlight (camera permission), app launching, simple local memory, and accessibility Back/Home. No API key or network call is used by this mode.

## Offline command mode

Open JARVIS and tap **OFFLINE JARVIS (NO INTERNET)**. Try:

- `help`
- `time`
- `date`
- `battery`
- `volume up` / `volume down` / `mute`
- `torch on` / `torch off` (requires camera permission)
- `open YouTube` (use the installed app's displayed name)
- `remember I prefer concise answers`
- `recall memory` / `clear memory`
- `home` / `back` (requires enabling Jarvis phone control in Android Accessibility settings)\n- Tap **SPEAK A COMMAND** to dictate a command using the speech-recognition service installed on Android. Whether recognition works without internet depends on that service and its downloaded language packs.\n- Tap **READ RESPONSE ALOUD** to use Android's installed text-to-speech engine.

## Important scope and limitations

The offline command mode is a deterministic local command engine, **not yet a local generative LLM**. The current voice chat remains cloud-dependent and requires API keys and internet. A local generative LLM, a guaranteed offline speech recognizer, and natural-language tool planning are not yet integrated. Android text-to-speech is used for spoken replies, but voice availability and language depend on the device's installed TTS engine. No always-listening microphone is claimed.

Android controls are limited by OS permissions and user consent. The app does not obtain root access, silently grant protected permissions, or bypass Android security. Android 12 restricts starting foreground services from the background, especially for microphone use.

## Build

GitHub Actions builds a debug APK on pushes to `main` or when manually started. Download the artifact named `Jarvis-debug-apk` from the workflow run:

https://github.com/derrickgyamfi146-ui/Jarvis-android/actions

Never commit API keys or share them with anyone.
