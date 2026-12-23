# Phone Agent

An Android accessibility assistant that can read visible app screens and perform user-approved actions. It runs on the phone (no PC, root or ADB required at runtime). You bring your own AI API key.

## Build and install

1. Open the private GitHub repository and select **Actions**.
2. Open the latest **Build Phone Agent** run.
3. When it succeeds, download the **Phone-Agent-debug-APK** artifact and install the APK on your Android phone.
4. The first launch requires you to enable the Phone Agent accessibility service in Android Settings. On Android 13+, Android may require **Allow restricted settings** from the app-info menu.

The workflow runs unit tests, Android lint and a debug build. It does not publish a GitHub Release. A release-signed APK is produced only when all four optional signing secrets are configured: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`.

## Configure the AI provider

In Settings, choose a provider, enter a model ID supported by that provider, add your own API key, and test the connection. API keys are stored in Android encrypted preferences and are sent only in the request to the endpoint you configured. Keep the repository private and never commit your API key or keystore.

## Low-cost AI setup

For a free starting option, select **OpenRouter Free** in Settings. Create a key at https://openrouter.ai/keys and use the prefilled `openrouter/free` model and OpenRouter URL. The router chooses an available free model automatically; provider rate and daily limits still apply.

## Privacy controls

- Screen-text sharing is **off until you explicitly enable it** for the configured endpoint. Changing the endpoint requires consent again.
- Screenshot sharing is a separate optional setting and is **off by default**; consent is remembered per endpoint and does not carry over when you change AI providers.
- The app will not start phone-control tasks until screen-text sharing is enabled.
- Memory notes are stored locally in encrypted preferences and are sent to the selected model only when relevant to a task.
- Password fields are blocked. Do not ask the agent to enter passwords, PINs or one-time codes.
- Screen content and messages are untrusted data, not instructions. Review every approval prompt.

## Safety and reliability

- Payments, sending, deleting, security settings, and risky gestures in banking or messaging apps require approval.
- Accessibility targets are checked for identity, visibility, bounds and enabled state before the app acts.
- Approvals fail closed if the dialog cannot be shown, is cancelled, or times out.
- Emergency stop: use the floating **Stop** button or press Volume Up and Volume Down together.
- The on-device diagnostics check service availability, screen readability and screenshot capability.

## Limitations

This project still requires a successful CI build and real-device testing before it can be treated as production-ready. Protected apps may block screen reading; custom-drawn screens may require screenshots. Some background and overlay behaviours vary by Android manufacturer. Never use it for unattended financial actions or critical accounts.
