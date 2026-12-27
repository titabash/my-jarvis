<p align="center"><img src="design/icon-preview.png" width="128" alt=""></p>

# MyJARVIS

**A voice agent for XREAL Aura glasses that you name yourself.** Hold the Home button, say what you want, and it reads and
operates the apps floating around you. A small glowing core at the top right shows what it is doing, and folds away when it is done.

[日本語](README.ja.md)

> **Experimental.** Made for and tried on one pair of XREAL Aura glasses (Android XR, Android 14). The app's own texts are in
> Japanese only. There is no ready-made APK: you build it yourself.

## What it does

- **Hands-free start**: once it is your standard assistant, holding the glasses' Home button starts listening. What you say is sent when you stop talking.
- **Operates apps**: opens apps, reads, taps, long-presses, scrolls, types, goes back, resizes or closes panels, sets the volume.
- **Shows its state**: the core moves differently while it listens, sends, thinks, looks and answers. Nothing stays in view while it is idle.
- **Your name for it**: the first start asks what to call the agent.
- **"What is this?"**: can take one picture, only to answer what you just asked. Off until you allow it. *(Not yet confirmed on the real glasses.)*

The thinking is done by [Muse](https://gadgets.muse.ai/), Meta's agent, through your own Muse account.

## What leaves your glasses

While the connection is on, Muse, on Meta's servers, can receive:

- the text on open panels, and pictures of single panels;
- your voice, from the start signal until you stop talking;
- one camera picture for a question that needs it, if you allowed the camera.

The latest panel picture and camera picture stay in your Muse's files until replaced or deleted. This project runs no server
and collects nothing. **Close the apps you do not want Muse to see**, and switch the connection off when you do not need it.

Buttons that look like they send, buy, delete or agree are meant to be pressed only after you say yes. That check is a list of words
plus instructions to the agent. It can miss, so do not rely on it for anything serious.

## What you need

- XREAL Aura glasses with USB debugging on, and a computer with JDK 17 and the Android SDK (platform 36)
- the Muse app on a phone, for pairing
- your own [Muse SDK token](https://gadgets.muse.ai/settings/sdk-tokens)

Read Meta's [SDK token terms](https://gadgets.muse.ai/sdk-terms) first. Among other things they allow personal, non-commercial use
only, and limit how devices that carry a token may be passed on. Never put your token in an issue, a commit or an APK you share.

## Set up

1. Build and install:

   ```bash
   ./gradlew installDebug
   ```

2. Allow it to operate the screen. If the accessibility settings on the glasses do not offer the switch, use USB:

   ```bash
   scripts/enable-control.sh
   ```

3. Open the app. It asks for a name and shows how to make it the standard assistant. This replaces Gemini on the Home button; you can switch back on the same screen.
4. Enter the token under 設定 (Settings) → SDKトークン, or send it over USB without showing it:

   ```bash
   scripts/set-token.sh
   ```

5. Press ペアリング (Pair) there, and add the device in the Muse app on your phone: Settings → Devices.
6. Back on the main screen press 接続する (Connect).

## Known limits

- **A sleeping Muse needs the phone.** Meta's server does not let devices like this wake it yet. The app asks you to open the Muse app when that happens.
- Android does not let apps move panels in the room, so the agent cannot either.
- It cannot operate full 3D scenes, and does not type passwords.
- It is not meant for Google Play, whose [accessibility rules](https://support.google.com/googleplay/android-developer/answer/10964491) do not allow an agent that plans and acts by itself.

## For developers

```bash
./gradlew testDebugUnitTest lintDebug
```

- `MUSE_SDK=<checkout of meta/muse-gadget-sdk> scripts/interop.sh` runs the client against Meta's own protocol code (needs `uv`).
- `scripts/probe.sh` runs single operations over USB.
- `scripts/build-wakeword.sh` builds the optional "Hey Muse" detector, which is not included. Without it the switch is hidden.
- `appName=` and `agentName=` in `local.properties` set your own names for your own build.

## License

[Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for what comes from the Muse Gadget SDK. An independent project, not made,
endorsed or supported by Meta, XREAL, Google, Marvel or Disney; their names belong to them.
