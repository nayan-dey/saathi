# Plato

A voice assistant for Android that sees the screen and operates the phone for you. No root.
You talk, it taps, swipes, types and opens apps. The model behind it is Google Gemini Live, on your own API key.

The app is called Plato. Its Android package id is still `com.yumelabs.saathi`, the name it started with, so that updates install over the copy already on the phone.

## How it works

| Part | File | What it does |
|---|---|---|
| Eyes and hands | `ControlService.kt` | An accessibility service. Takes a picture of the screen about once a second, reads the screen as text, and performs taps, swipes, typing and system keys. Draws the floating stop button and the strip of live captions over other apps. |
| The session | `SessionService.kt` | A foreground service. Connects to Gemini, streams the microphone and screen pictures up, plays the reply, and runs the actions Gemini asks for. Ends after 10 minutes. |
| The connection | `GeminiLive.kt` | The Gemini Live WebSocket (`BidiGenerateContent`): setup, audio, pictures, tool calls and results. |
| Sound | `AudioIo.kt` | 16 kHz microphone in, 24 kHz speech out, with the phone's echo canceller on. |
| Actions and instructions | `Tools.kt` | The nine actions the model may ask for, and its system prompt, including the safety rules. |
| Settings | `Prefs.kt` | The API key (encrypted with a key in the phone's keystore), the model name, and whether captions show. |
| Screens | `MainActivity.kt`, `HomeScreen.kt`, `SetupScreen.kt`, `Orb.kt`, `Theme.kt` | The home screen (the circle that starts and stops a session, the live conversation, a box for typed requests) and the setup screen. |
| Pictures | `Demo.kt`, `scripts/shots.sh` | A made-up session that the cloud build photographs on an emulator. Put `[shots]` in a commit message to run it. |

The actions are `tap`, `tap_text`, `swipe`, `scroll`, `type_text`, `press_key`, `open_app`, `list_apps` and `read_screen`.

A touch always lands on whatever is drawn on top. When a screen recorder's controls or a pop-up notification sit over the spot Plato wants, it presses the app's own button under them directly instead of touching the screen there. Where the app has no button it can press that way, it waits a few seconds for a pop-up to leave, and otherwise says the spot is blocked.
Each action waits for the screen to stop changing and returns the new screen as text, so the model plans its next step from what is really there.
Positions are 0 to 1000 across the screen, so they do not depend on the phone's resolution.

## Install on a phone

1. Download `plato.apk` from the [preview release](../../releases/tag/preview) and install it.
2. Open Plato and tap **Get a key**, which opens [Google AI Studio's API Keys page](https://aistudio.google.com/api-keys). Copy the key, come back and tap **Paste key**. **Show me where to click** in the app lists the steps. A key is free; people on Jio's 18-month Google AI Pro plan use the same page with the Google account the plan is on. The default model, `gemini-4-live`, works on a free key. If a session will not start, tap **Check key and find models** and pick one from the list.
3. Allow the microphone.
4. Turn on **Plato phone control** in Settings, Accessibility, Installed apps. On Android 13 and later a sideloaded app's switch is greyed out at first: open the app's App info, tap the three dots, choose **Allow restricted settings**, then try again.
5. Tap the circle and say what you want, or type it.

Stop a session with the round button on the right edge of the screen, the notification, or the app.

## Safety and privacy

- During a session, the microphone audio and pictures of the screen go to Google. On a free API key Google may use them to improve its products. Stop the session before opening banking apps, passwords or private chats.
- The model is told to take instructions only from the user, to ask before sending, paying, buying, deleting or installing, and never to type passwords or codes. The app also refuses to type into password fields.
- Screens that block capture (most banking apps) arrive as black pictures.

## Build

Builds run in GitHub Actions only (`.github/workflows/build.yml`). Every push to `main` replaces the APK on the `preview` release. `shots.yml` puts pictures of every screen on the `shots` release. The APK is signed with the throwaway key in `keystore/`, so each build installs over the last one.
