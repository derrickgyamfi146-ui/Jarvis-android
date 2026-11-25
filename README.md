# Jarvis for Android

Phase 1 native Android app using Kotlin and Jetpack Compose.

- Push-to-talk voice input with Groq Whisper transcription.
- Groq chat responses and ElevenLabs spoken output.
- API keys are entered in the app and encrypted locally with Android Keystore AES-GCM.
- Dark cyan interface, settings, clear-keys action, and optional status notification.

## Build
The GitHub Actions workflow builds a debug APK on pushes to main or when manually started. Download the artifact named Jarvis-debug-apk from the workflow run.

## Important
This is deliberately push-to-talk, not an always-listening wake-word app. Android limits background microphone access. The status service does not record audio. The microphone starts only after the user taps the voice button.

Never commit API keys or share them with anyone.
