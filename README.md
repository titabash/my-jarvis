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
> Android 14). The app's interface is in Japanese only, and there is no prebuilt APK: you build it yourself.

## Features

| | |
|---|---|
| **Talk from any app** | Once it is your default assistant, hold the Home button to start. Your request is sent when you stop talking, and you can follow up for 20 seconds after an answer without holding the button again. |
| **App control** | Open, close and resize apps; read, tap, long-press, scroll and type; go back or home; change the volume. |
| **Status at a glance** | The core moves differently while it listens, sends, thinks, looks and speaks. Nothing is shown while it is idle. |
| **A name you choose** | It answers to **JARVIS** out of the box. Pick another name the first time you open the app, or change it later. |
| **"What is this?"** | Takes one photo when your question needs it. Off until you allow it. *Not yet verified on real glasses.* |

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
- **Voice**: what you say after the start sound, and in the 20 seconds after an answer while the core shows that it is listening.
- **Camera**: one photo per request at most, only if you turned the camera on.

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
- The agent can't move panels around the room, because Android doesn't allow apps to do that.
- It can't operate immersive 3D apps, and it doesn't enter passwords.
- It can't be published on Google Play, whose
  [accessibility policy](https://support.google.com/googleplay/android-developer/answer/10964491) prohibits apps that plan and
  carry out actions on their own.

## Development

```bash
./gradlew testDebugUnitTest lintDebug
```

| Script or setting | Purpose |
|---|---|
| `scripts/interop.sh` | Tests the client against Meta's own protocol code. Needs `uv`, and `MUSE_SDK` set to a checkout of the SDK. |
| `scripts/probe.sh` | Runs a single operation on the glasses over USB. |
| `scripts/build-wakeword.sh` | Builds the optional "Hey Muse" detector, which is not included. Without it, the option is hidden. |
| `appName`, `agentName` in `local.properties` | Change the app's name and the agent's default name in your own build. |

## License

Licensed under the [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for the parts based on the Muse Gadget SDK.

This is an independent project. It is not made, endorsed or supported by Meta, XREAL, Google, Marvel or Disney. All trademarks
belong to their respective owners.
