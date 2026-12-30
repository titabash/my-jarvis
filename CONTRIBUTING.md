# Contributing

Thank you for your interest. This is a small personal project, so please open an issue before you start on anything large.

## Reporting a problem

Say which glasses and Android version you use, what you said or did, what you expected and what happened. Logs help:

```bash
adb logcat -d -s AuraPilot AndroidRuntime:E
```

**Read logs and screenshots before you post them.** They can show what was on your screen. Never post your Muse SDK token.
For security problems, see [SECURITY.md](SECURITY.md) instead.

## Changing the code

You need JDK 17 and the Android SDK (platform 36). Before you open a pull request, run:

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug
```

- Add a test for logic that can be tested without the glasses.
- Say in the pull request what you tried on real glasses and what you could not.
- Use the public Android and Android XR APIs. Changes that get around permissions are not accepted.
- Anything that can send, buy, delete or agree to something has to ask the wearer first.
- If you change what the microphone or camera records, or what leaves the glasses, update the consent text in the app and the
  "Privacy and safety" section of the README in the same pull request.
- If you add a library, model or copied file, add its source and license to [NOTICE](NOTICE).

The package is still called `dev.aurapilot`, the project's first name. Changing it would make existing installs start over.

## License

By contributing, you agree that your contribution is licensed under the [Apache License 2.0](LICENSE).

## Translations

Texts for the user are in `app/src/main/res/values/strings.xml` (English) and `values-ja/strings.xml` (Japanese). To add a
language, copy the English file to `values-<language>/strings.xml` and translate it. Set `language` to its language tag, and
`thing_names` to the names of the things the view scan knows, as `english=translation` pairs separated by commas (the
Japanese file has all 80). The tests check that no text is missing and that none is written in the code.

The words that mark a button as having lasting effects are in `Policy.kt`.
