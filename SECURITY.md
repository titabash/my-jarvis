# Security

MyJARVIS can read and operate other apps through Android's accessibility service, and it holds a Muse SDK token on the glasses.
Please treat problems in these areas as security problems.

## Reporting

Report them privately with GitHub's
[Report a vulnerability](https://github.com/titabash/my-jarvis/security/advisories/new) form, not in a public issue. Leave out
real tokens and personal data. This is a personal project, so there is no guaranteed response time.

Only the latest version on the `main` branch is maintained.

## Known risks

- **Text on the screen can try to instruct the agent.** It is told to treat such text as content, but that cannot be guaranteed.
- **The check before buttons that send, buy, delete or agree is a word list** plus instructions to the agent. It can miss some.
- **Whoever can use USB debugging on your glasses can operate the app.** Turn debugging off when you don't need it.
- **Never share an APK, a backup or a log that contains your token.** If one gets out, remove the token on the
  [page where you created it](https://gadgets.muse.ai/settings/sdk-tokens).
