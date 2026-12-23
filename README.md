# Phone Agent for Android

The active Android application source is in **[PhoneAgent/](PhoneAgent/)**.

## Build

Open **Actions → Build Phone Agent** and download the **Phone-Agent-debug-APK** artifact after the run succeeds. The build runs unit tests, Android lint and a debug APK build.

A signed release APK is built only when all release-signing secrets are configured in the repository. Never commit API keys or keystore files.

## Project files

- `PhoneAgent/` — current Android project.
- `PhoneAgnt.zip` — original uploaded archive retained as a backup.
- `make-keystore.sh` — optional local keystore-generation helper.

See [PhoneAgent/README.md](PhoneAgent/README.md) for installation, provider setup, privacy controls and known limitations.
