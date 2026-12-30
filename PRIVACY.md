# Privacy

NOIR Dialer and NOIR Dialer Helper have no account, no analytics and no server of their makers. This page lists what leaves the phone, and when.

| What | Where to | When |
| --- | --- | --- |
| What callers say, and the answers of the agent | The speech recognition, model and voice you chose in NOIR | Only with the agent on. If one of them is on the internet, NOIR Dialer names it and asks first. |
| Recordings to be written down | The speech recognition you chose in NOIR | When you ask for it, or for every recording if you turn that on |
| Calls, messages and transcripts you ask about in NOIR | The model you use in NOIR | Only after you allow it |
| Copies of recordings with number, name, time, note and words | The places you add | By hand, or for every recording if you turn that on |
| Requests for spam lists | The address of the list, or the FTC | Once a day on Wi-Fi, if you add one. Your callers are not part of it. |
| Internet calls | Your SIP service | Only with a line you add |
| Requests for your voicemail | Your carrier | Only if you turn it on |
| The page at home | Browsers in your own network or VPN that know the code | Only while it is on |

Everything else stays on the phone: call log, notes, labels, block lists, messages and recordings. Android's own backup is off. A backup you save is encrypted with your password. Passwords and sign-ins are sealed with a key of the phone and are not part of backups.

Access to notifications is optional. NOIR Dialer uses it to notice calls of apps that do not report them, and keeps nothing else from it.

Emergency calls are never recorded, never blocked and never given to the agent.

Questions: Kat@K80.DEV

## Release updates

A manual update check, or an enabled automatic check, requests public release metadata from GitHub. It sends no GitHub token, contacts, voicemail, or call history. Downloading an update contacts GitHub and its release asset service only when you ask to install. The dialer stores the downloaded file in its private cache and hands a read grant to the Android installer after validation.
