<div align="center">

<img src="assets/icon.png" width="96" alt="" />

# TinyDictate

**Type with your voice in any Android app. Private, offline, 75 languages.**

<p>
  <a href="https://play.google.com/store/apps/details?id=com.tinydictate.app">
    <img src="docs/google-play-badge.svg" height="54" alt="Get it on Google Play" />
  </a>
</p>

[Download APK](https://github.com/deepakness/TinyDictate/releases/latest/download/TinyDictate.apk) · [All releases](https://github.com/deepakness/TinyDictate/releases) · [Report a bug](https://github.com/deepakness/TinyDictate/issues/new/choose)

<br />

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/keyboard-dark.png" />
  <img src="docs/screenshots/keyboard-light.png" width="24%" alt="The one-row TinyDictate voice keyboard while dictating" />
</picture>
<img src="docs/screenshots/dictate.png" width="24%" alt="A dictated note that goes from English to Hindi and back" />
<img src="docs/screenshots/transcript.png" width="24%" alt="The transcript of a recording, with timestamps" />
<img src="docs/screenshots/languages.png" width="24%" alt="Adding languages" />

</div>

TinyDictate is a voice keyboard. Keep Gboard, Samsung Keyboard or whatever you use now, switch to
TinyDictate with the globe key when you want to talk, and switch back when you're done. Speech is
recognized on your phone by [TinyASR](https://github.com/dkaraush/tinyasr), Telegram's small speech
recognition engine.

- **Private.** Audio is never uploaded or saved. No account, ads or analytics. See the
  [privacy policy](PRIVACY.md).
- **Offline.** The internet is only used to download languages, about 35 MB each, and any extra speech
  models you choose.
- **Works in every app.** Text appears as you speak, with punctuation. The keyboard is one row tall, so
  you still see the app.
- **Floating button.** Keep your own keyboard: a small button appears when you select a text field. Tap
  it and speak. In the GitHub version, on Android 13 and newer.
- **Knows which language you're speaking.** Pick the ones you use and it follows you from one to
  another while you talk.
- **Writes Hinglish.** Hindi can be written in English letters: “kal ki meeting ka link bhej do”.
- **Transcribes audio files.** Share a voice note or pick a recording, and get text or subtitles. It
  keeps going when you leave the app, and transcripts stay on your phone until you delete them.
- **Fast or more accurate.** Every language comes with a small, fast model. Larger ones, such as Whisper,
  Parakeet and Moonshine, are optional. Find them in **Settings → Speech models**.
- **Works with other keyboards.** HeliBoard, FlorisBoard and other keyboards that support Android's
  speech service can use TinyDictate behind their own mic button.

## Install

You need Android 7.0 or later on a 64-bit ARM phone, which is nearly every phone from the last
several years.

1. Install from [**Google Play**](https://play.google.com/store/apps/details?id=com.tinydictate.app),
   or [download `TinyDictate.apk`](https://github.com/deepakness/TinyDictate/releases/latest/download/TinyDictate.apk)
   directly from GitHub Releases (both are signed with the same key, so updates work seamlessly).
2. Open TinyDictate and follow the setup. It downloads your languages, asks for the microphone, and
   turns on the keyboard.

## Use it

1. Tap a text field in any app.
2. Tap the globe or keyboard key at the bottom of the screen and pick **TinyDictate Voice**. In
   Gboard you can also hold the space bar.
3. Speak. It stops by itself after about 10 seconds of silence, or when you tap the button.

When you are done, the key at the bottom left takes you back to your usual keyboard. To return
automatically after each dictation, turn on **Switch back when done** in Settings.

### With the floating button

Open Settings → **Floating button** and follow the steps. From then on, a small button appears when you
select a text field. Tap it to start and tap again to stop. Drag it to move it. Hold it to cancel while
it listens, or to hide it until you select a text field again.

<details>
<summary><b>The switch for the floating button is greyed out</b></summary>
<br />

Android blocks accessibility services of apps that were not installed from a store. Try the switch
once, then open the phone's settings → Apps → **TinyDictate**, tap the three dots at the top and choose
**Allow restricted settings**. If Android's Advanced Protection is on, newer versions of Android do not
allow the button at all. Use the voice keyboard instead.

</details>

<details>
<summary><b>What can the floating button see?</b></summary>
<br />

It uses Android's accessibility service, because that is the only way to write into another app without
being the keyboard. The service asks for as little as possible: it cannot read your screen and receives
no events. It is told when a text field is selected, reads the text just before the cursor while you
dictate, and writes your words. It stays away from password fields. See
[`FloatingButtonService.kt`](modules/tinyasr-native/android/src/main/java/expo/modules/tinyasr/bubble/FloatingButtonService.kt)
and its
[configuration](modules/tinyasr-native/android/src/main/res/xml/td_floating_button_service.xml).

</details>

<details>
<summary><b>Why can't I use the mic button in Gboard or Samsung Keyboard?</b></summary>
<br />

Their mic buttons only work with Google's and Samsung's own speech recognition, and there is no
setting to change that. Use the globe key instead. For keyboards that do allow it, open Settings →
**Advanced** → **Use in other keyboards** and choose TinyDictate.

</details>

<details>
<summary><b>Android warns that this keyboard can collect everything I type. Does it?</b></summary>
<br />

No. Android shows that message for every keyboard you add. TinyDictate reads the text just before the
cursor to get spaces and undo right, and to recognize names and the language you are writing in. That
text never leaves your phone. The only network requests are model downloads from GitHub, Hugging Face
and jsDelivr, and the update check when you tap it. See
[`DictationEditor.kt`](modules/tinyasr-native/android/src/main/java/expo/modules/tinyasr/ime/DictationEditor.kt)
and
[`ModelManager.kt`](modules/tinyasr-native/android/src/main/java/expo/modules/tinyasr/engine/ModelManager.kt).

</details>

<details>
<summary><b>It picks the wrong language</b></summary>
<br />

Remove languages you don't speak, so there are fewer to confuse. You can also tap the language name on
the keyboard and choose one directly.

</details>

## Build it yourself

You need Node.js 22, JDK 21, Rust, and the Android SDK with NDK `27.1.12297006` and CMake `3.22.1`.

```bash
git clone https://github.com/deepakness/TinyDictate.git
cd TinyDictate
npm install
npm run build:native   # compiles the speech engine
npm run build:apk      # creates dist/TinyDictate-v<version>.apk
```

[CONTRIBUTING.md](CONTRIBUTING.md) explains the code, the tests and how releases are made.

## License

[MIT](LICENSE). TinyASR and its models are Apache 2.0; see
[third-party notices](THIRD_PARTY_NOTICES.md). TinyDictate is not affiliated with Telegram.
