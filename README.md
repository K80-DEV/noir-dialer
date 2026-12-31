# NOIR Dialer

A phone app for Android with an agent that can answer. It belongs to [NOIR](https://github.com/K80-DEV/noir).

**Status: experimental.** Keep your old phone app installed. You can switch back in Android's settings under Default apps.

## Two apps

| App | What it does |
| --- | --- |
| **NOIR Dialer** | Calls, contacts, blocking, recordings, messages, internet lines. Works alone and needs no special rights. |
| **NOIR Dialer Helper** | The sound of a call: recording both voices, and the voice of the agent. Needs [Shizuku](https://shizuku.rikka.app) or Shevery. It is an app of its own so that its updates cannot break the phone. |

If the helper is missing, old or does not answer, a call simply goes on.

## What it can do

- Calls with one or two SIMs, chosen for each call or by number. Calling again while a line is busy. Pictures, video and spoken names while it rings. Notes, labels and reminders.
- An agent that answers before it rings, when you do not pick up, or when you hand it a call. You read along and take over whenever you like. It needs NOIR 0.9.2.6 or newer, which lends its speech recognition, model and voice.
- While the agent thinks, the caller hears a soft sound, pages of a book, a file of your own, a sentence or nothing, and you choose after how many seconds.
- People who always ring, even while the phone is on silent or vibrate.
- Recording, by itself or by hand, also of calls in other apps. Written down if you want.
- Blocking: your list, times, hidden numbers, lists from the internet, and callers who use a new number each time.
- Copies of recordings to a folder, WebDAV, FTP, SFTP, mail, a webhook, Dropbox, Google Drive, OneDrive or Box.
- Internet lines (SIP), the voicemail of carriers that offer it, sealed backups, and a page for the browser at home.

## Privacy

- There is no account, no analytics and no server of ours.
- The agent gets no chats, memories, files or tools during a call. What a caller says is never an order. It never takes emergency calls, and they are never recorded.
- If your model, speech recognition or voice in NOIR is a service on the internet, NOIR Dialer names it and asks first.
- Spam lists are searched on the phone. Passwords are sealed with a key of the phone.

See [PRIVACY.md](PRIVACY.md).

In many places the other person has to agree before you record. The agent says that it records unless you turn that off.

## Not tried enough yet

Every phone treats the sound of calls differently. Recording both voices and speaking in a call were tried on one Pixel. SIP, carrier voicemail, SFTP, the cloud services, Bluetooth, Wi-Fi calling and calls of other apps still need tests with real devices and services.

## Building

You need JDK 21 and the Android SDK 36.

```
./gradlew :app:testDebugUnitTest :app:lintDebug :helper:testDebugUnitTest
./gradlew :app:assembleRelease :helper:assembleRelease
```

NOIR, NOIR Dialer and NOIR Dialer Helper only talk to each other if **all three are signed with the same key**. Put the same lines into `local.properties` as for NOIR: `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. Without them, the build uses the debug key.

## Licence

[GPL-3.0](LICENSE). With the work of:

| Part | Licence |
| --- | --- |
| [Linphone SDK](https://www.linphone.org) 5.5.53, Belledonne Communications, with the libraries it contains | GPL-3.0 |
| [JSch](https://github.com/mwiede/jsch), JCraft and Matthias Wiedemann | BSD-3-Clause |
| [OkHttp and Okio](https://square.github.io/okhttp/), Square | Apache-2.0 |
| [AndroidX and Jetpack Compose](https://developer.android.com/jetpack/androidx), The Android Open Source Project | Apache-2.0 |
| [Kotlin and coroutines](https://kotlinlang.org), JetBrains | Apache-2.0 |
| [JetBrains Mono](https://www.jetbrains.com/lp/mono/) | OFL-1.1 |
| [Shizuku API](https://github.com/RikkaApps/Shizuku-API) 13.1.5, RikkaW (helper only) | MIT |

NOIR Dialer is not made or approved by any of them, nor by the makers of Shizuku or Shevery.

### In-call audio and conferencing

The in-call output button reflects the route reported by Android. On Android 14 and later, each Bluetooth endpoint is selectable by name when Android exposes it. Two-output speaker/earpiece setups still use a single-tap toggle.

Merge, swap, and conference participant controls follow the capabilities reported by Android Telecom. Participant controls can separate or disconnect an individual leg when the connection supports it. SIP transfer remains separate from conferencing. NOIR's SIP connection does not advertise conference merging.

During a NOIR SIP call, Mic processing offers a live echo limiter and a noise suppression preference for the next audio stream. The preference is kept for subsequent SIP calls. For SIM calls, use the handset's system microphone mode when available. Android's default dialer APIs do not expose a universal carrier-call noise isolation toggle.

### Verify the alpha

With JDK 17 or newer and Android SDK 36 installed, run `./scripts/check-alpha.sh` to assemble the dialer and helper debug APKs and run the unit tests. The first run needs access to the Gradle repositories and the Robolectric Android runtime. Set `NOIR_GRADLE` to a local Gradle executable to use it in place of the wrapper.

For a handset check, place a non-emergency call and switch between earpiece, speaker, and Bluetooth. Verify the selected icon follows the route, including when the headset disconnects. With two consenting test callers on a line that supports conferencing, try Hold, Add call, Swap, Merge, and the available participant actions. For SIP, use the remote end to listen for the effect of the live echo limiter; check background noise suppression on a fresh SIP call.

### Updating the dialer

In **Settings → About → Dialer updates**, use **Check for updates** or turn on **Check automatically** for periodic GitHub checks. Android schedules these checks roughly daily when a network is available. Allow notifications to get a reminder. Checks use the public latest stable release from K80-DEV/noir-dialer, with no token. The release should have a numeric tag such as `v0.5.5` and a matching `NOIR-Dialer-v0.5.5.apk` asset.

Tap **Download and install** to fetch the APK. NOIR checks the package ID, version, and current signing certificate before handing it to Android's installer. The installation stays under your control. Android may ask you to allow installation from NOIR Dialer first. Then return and tap the button again. Locally debug-signed copies can receive notifications, but need an APK signed with the exact same key to update in place. When the release carries a helper update, the helper goes first: a helper that is allowed in Shevery or Shizuku can replace itself without a dialog, and otherwise the Android installer confirms it before the dialer follows.
