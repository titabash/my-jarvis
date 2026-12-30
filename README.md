<p align="center"><img src="design/icon-preview.png" width="128" alt="MyJARVIS icon"></p>

<h1 align="center">MyJARVIS</h1>

<p align="center">
  A voice agent for <b>XREAL Aura</b> glasses that operates your apps for you.<br>
  <a href="README.ja.md">日本語</a>
</p>

Hold the Home button on your glasses and say what you want. MyJARVIS reads the apps floating around you, taps, scrolls and
types on your behalf, and answers out loud. A small glowing core at the top right of your view shows what it is doing, then
disappears.

> [!WARNING]
> **This is an experimental personal project.** It has been tried on a single pair of XREAL Aura glasses (Android XR,
> Android 14). The app is in English and Japanese, following the language of the glasses, and there is no prebuilt APK: you build it yourself.

## Features

| | |
|---|---|
| **Talk from any app** | Once it is your default assistant, hold the Home button to start. Your request is sent when you stop talking, and you can follow up for 20 seconds after an answer without holding the button again. |
| **Speak while it works** | Call it by name while it operates your apps or answers: "JARVIS, stop" halts it at once, and "JARVIS, open YouTube instead" gives it new work. If it misses your voice, say the name three times in Settings to teach it. Holding the Home button stops it too.\* |
| **App control** | Open, close and resize apps; read, tap, long-press, scroll and type; go back or home; change the volume; line up all panels in front of you. A panel that is out of your view is brought in front of you before it is operated. Scroll in any direction, to the end or until a text appears; drag and zoom inside an app. Set sliders, edit text and control playback.\* |
| **Status at a glance** | The core moves differently while it listens, sends, thinks, looks and speaks. Nothing is shown while it is idle. |
| **A name you choose** | It answers to **JARVIS** out of the box. Pick another name the first time you open the app, or change it later. |
| **"What is this?"** | Takes one photo, draws a glowing outline around the thing in front of you, and puts the answer in a bubble that stays beside it in the room. Off until you allow the camera. |
| **View scan** | Say "scan": for about 20 seconds, frames and names appear on the things around you. It knows about 80 everyday kinds of things.\* |
| **Pictures in front of you** | Ask for a picture and the agent can show one from its files, fixed in the room.\* |

\* *Built and covered by automated tests, but not yet fully verified on real glasses.*

"What is this?", the scan and pictures use the whole space around you, so your other apps are hidden while they are shown.

## How it works

```mermaid
flowchart LR
    You -- voice --> App[MyJARVIS<br>on the glasses]
    App -- "voice, panel text, images" --> Muse[Your Muse<br>on Meta's servers]
    Muse -- "commands, spoken answer" --> App
    App -- accessibility service --> Apps[Apps on the glasses]
```

MyJARVIS is the ears, eyes and hands. The thinking is done by [Muse](https://gadgets.muse.ai/), Meta's AI agent, using your
own account. The app connects to it with a Kotlin implementation of the
[Muse Gadget SDK](https://github.com/meta/muse-gadget-sdk) protocol.

## Privacy and safety

While connected, the following can be sent to your Muse on Meta's servers:

- **Screen**: text on any open app panel, and images of individual panels.
- **Voice**: what you say after the start sound, and in the 20 seconds after an answer while the core shows that it is
  listening. The microphone also stays on while the agent works and answers, waiting for its
  name. Google's speech recognition, already on the Aura and running offline, checks for the name on the glasses; what is said without it is dropped, not sent.
- **Camera**: one photo per request at most, only if you turned the camera on.

The scan works differently: the camera runs for its whole 20 seconds, but the video is processed on the glasses. Neither the
video nor the names it finds are stored or sent. Outlines are also worked out on the glasses, and your head position is used
only to keep things in place.

The latest panel image and the latest photo stay in your Muse's files until they are replaced or deleted. This project has no
server of its own and collects no data.

> [!IMPORTANT]
> - **Close any app you don't want Muse to see**, and disconnect when you are not using it.
> - The agent is meant to ask before pressing buttons that send, buy, delete or agree to something. This relies on a word
>   list and on instructions to the agent, so **it can miss some**. Don't leave it alone with anything important.

## Requirements

- XREAL Aura glasses with USB debugging enabled
- A computer with JDK 17 and the Android SDK (platform 36). The helper scripts need Bash.
- A phone with the Muse app, for pairing
- Your own [Muse SDK token](https://gadgets.muse.ai/settings/sdk-tokens)

Please read Meta's [SDK token terms](https://gadgets.muse.ai/sdk-terms) before you start. They allow personal, non-commercial
use only and restrict sharing devices that contain a token. **Never put your token in an issue, a commit or an APK you share.**

## Getting started

The scripts look for `adb` in the default macOS location. Elsewhere, put `ADB=/path/to/adb` in front of them.

1. **Build and install.** Connect the glasses over USB, then run:

   ```bash
   ./gradlew installDebug
   ```

2. **Allow screen control.** If you can't turn the service on in the glasses' accessibility settings, do it over USB:

   ```bash
   scripts/enable-control.sh
   ```

3. **Open the app** and follow the introduction to name your agent and make MyJARVIS the default assistant. It takes the place
   of Gemini on the Home button; you can switch back on the same settings screen.

4. **Add your SDK token** in the app under 設定 (Settings) → SDKトークン (SDK token). To avoid typing it on the glasses, send it
   over USB. The input is hidden, and the app encrypts the token on the glasses:

   ```bash
   scripts/set-token.sh
   ```

5. **Pair.** On the same screen press ペアリング (Pair). Then, in the Muse app on your phone, go to Settings → Devices and add
   the glasses.

6. **Connect.** Go back to the main screen and press 接続する (Connect). Hold the Home button and start talking.

## Known limitations

- **If your Muse is asleep, you need your phone to wake it.** Meta's server does not yet accept wake requests from gadgets
  like this one. When that happens, the app asks you to open the Muse app.
- The agent can't put a single app panel at a chosen place or switch on follow mode: we found no way for an app to do that. It can
  line all panels up in front of you, and you can still move them by hand.
- It can't operate immersive 3D apps, and it doesn't enter passwords.
- It can't be published on Google Play, whose
  [accessibility policy](https://support.google.com/googleplay/android-developer/answer/10964491) prohibits apps that plan and
  carry out actions on their own.
- **Buttons with lasting effects are recognised by their words in English and Japanese.** On a panel in any other language, the agent
  has to ask before it presses any button with a name, so using such apps takes more confirmations.
- **Interrupting by name needs on-device speech recognition** for the glasses' language. Without it, hold the Home button to stop.
  Anyone near you can call the name, and what it has already done is not undone when you stop it.

## Development

```bash
./gradlew testDebugUnitTest lintDebug
```

| Script or setting | Purpose |
|---|---|
| `scripts/interop.sh` | Tests the client against Meta's own protocol code. Needs `uv`, and `MUSE_SDK` set to a checkout of the SDK. |
| `scripts/probe.sh` | Runs a single operation on the glasses over USB. |
| `appName`, `agentName` in `local.properties` | Change the app's name and the agent's default name in your own build. |

See [CONTRIBUTING.md](CONTRIBUTING.md) before you open a pull request, and [SECURITY.md](SECURITY.md) to report a security problem
privately.

## License

Licensed under the [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for the parts based on the
Muse Gadget SDK and for the bundled MediaPipe models.

This is an independent project. It is not made, endorsed or supported by Meta, XREAL, Google, Marvel or Disney. All trademarks
belong to their respective owners.
