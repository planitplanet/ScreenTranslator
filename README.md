# Screen Translator (Android)

> Reads the foreign text on your screen and writes the translation on top of it, because switching to a translator app was apparently too much effort for everyone involved.

**What it does:** you stare at something in a language you can't read. This puts the English (or whatever you picked) right over it. No copying, no screenshots, no tab-juggling. It's the same trick Samsung does on photos, except it works on literally anything you're looking at.

**How lazy is it?**
- Runs entirely on your phone. No account, no cloud, no one reading your screen but you and a very focused little model.
- Live mode translates automatically. You do nothing. Frankly, this is the dream.
- Controls are in a notification, so you don't even have to open the app. We respect your commitment to not trying.
- Updates itself. You're not going to check for updates anyway, so it just does it.
- Dark mode, because your retinas have suffered enough.
- You can pick the font, colour, size, bold and italic, in case "readable" wasn't enough of a personality.

**What it won't do:** translate apps that block screenshots (your bank, mostly, and some video apps), and it won't make a bad translation good. It translates what's there. If the original was nonsense, you now have nonsense in English.

**Setup, the short version:** install it, turn on Accessibility, wait for the demo languages (Chinese and Japanese into English) to download. That's it. Everything else is optional, which is how we like it.


Captures your screen and paints translated text over the original text, much like Samsung's
photo translate. Everything runs on-device:

| Step | Tech |
|---|---|
| Screen capture | Accessibility service `takeScreenshot` (no recording prompt) |
| Text recognition | ML Kit OCR: Latin, Chinese, Japanese, Korean, Devanagari (bundled, offline) |
| Source-language detection | ML Kit Language ID (offline) |
| Translation | ML Kit Translate (about 30 MB per language, downloaded once, then offline) |
| Display | Touch-transparent accessibility overlay window drawn over the original text |

## Install

`ScreenTranslator.apk` (about 20 MB, 64-bit ARM phones, Android 11+) is in this folder.
Copy it to your phone and install it (allow "Install unknown apps").

1. Open the app, tap **Open Accessibility settings**, switch **Screen Translator** on.
   On Android 13+, if the switch is greyed out: App info → ⋮ → **Allow restricted settings**, then retry.
2. On first launch the app sets up a demo: Chinese and Japanese text translated into English.
3. Controls live in your notifications: **Translate**, **Live: on/off**, **Clear**.
4. In the app: target language, Live switch, text colour, font (or upload your own .ttf/.otf),
   size, bold, italic, background, and a Light/Dark/System theme.

## Language packs

The app ships without language data. **Manage language packs** downloads:
- **Text scripts** (Latin, Chinese, Japanese, Korean, Devanagari): OCR models, delivered by Google Play services.
- **Translation languages** (about 30 MB each). English is fetched alongside, because most pairs go through it.

After that everything works offline.

## GitHub repo and auto-update

1. Create a **public** GitHub repo (public so the app can read releases without a login) and push this folder to its `main` branch.
2. Repo → Settings → Secrets and variables → Actions → add two secrets:
   - `KEYSTORE_B64`: contents of `release-signing/KEYSTORE_B64.txt`
   - `KEYSTORE_PASSWORD`: contents of `release-signing/PASSWORD.txt`

   This is your signing key. Keep a backup: a different key means installed copies can't update.
3. Every push to `main` builds a signed APK and publishes it as release `v<number>`.
   Install that APK once; from then on the app checks every 12 hours (and from **Check for updates**) and installs newer releases.
   Allow "Install unknown apps" for Screen Translator when asked.

## Build from source

    echo "sdk.dir=/path/to/android-sdk" > local.properties
    ./gradlew assembleRelease
    # signed with your key when KEYSTORE_FILE and KEYSTORE_PASSWORD env vars are set

## How it works

- `TranslatorService` (controls in a notification, not a floating bar) listens for screen-change events, waits for the screen to settle, hides its own
  windows, takes a screenshot, and runs the pipeline. A tiny thumbnail comparison skips unchanged screens.
- `TranslationPipeline` OCRs with whichever script packs are installed, language-IDs each text block, drops text already in
  your language, de-duplicates overlapping readings, and translates.
- `OverlayView` covers each original text box with the translation, sized to fit, using your colour and font.

## Known limitations

- Apps that block screenshots (`FLAG_SECURE`: banking, some video apps) can't be translated.
- Screenshots are rate-limited by Android, so live updates lag by about a second after the screen changes.
- Very short strings (1-2 words) are often too short for language detection and get skipped.
- Needs Google Play services for the text-script packs.
- 64-bit ARM only (arm64-v8a); very old 32-bit phones and x86 emulators aren't supported.
- Only built and installed-checked, not tested on a physical phone: expect rough edges in real-world layouts.
