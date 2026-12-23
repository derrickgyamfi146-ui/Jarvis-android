#!/data/data/com.termux/files/usr/bin/bash
# Run once in the free Termux app (from F-Droid) to create your private release key.
set -e
pkg install -y openjdk-17
keytool -genkeypair -v -keystore phoneagent-release.jks -alias phoneagent \
  -keyalg RSA -keysize 4096 -validity 10000
echo
echo "Back up phoneagent-release.jks somewhere safe. Losing it means future updates need an uninstall."
echo "Add these four GitHub repo secrets (Settings > Secrets and variables > Actions):"
echo "  KEYSTORE_PASSWORD, KEY_PASSWORD (what you typed), KEY_ALIAS = phoneagent"
echo "  KEYSTORE_BASE64 = the text printed below"
echo
base64 -w0 phoneagent-release.jks
echo
