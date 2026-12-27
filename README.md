# Yboard

A clean, customizable Android keyboard for English and Hebrew, styled after Gboard.

**Install:** [download the Yboard APK](https://yboard.yoavmor.com/Yboard.apk), open it, allow installation when Android asks, then open Yboard and follow the setup steps. To send the same link to someone, open Yboard → About → Share Yboard.

**Updates:** open Yboard → About → Check for updates. When a newer release is available, tap Download and install. You can close Yboard meanwhile: the download continues, and a notification tells you when the update is ready. Android asks you to allow updates from Yboard the first time, unless you did so during setup, and to confirm each installation. Settings, learned words and the saved OpenAI key are retained. Wireless debugging is not needed.

## What's in it
- Guided setup on a new phone: turn on Yboard, make it your keyboard and download Gemma, then optionally allow the microphone, notifications and updates. **Setup guide** on the home screen opens it again.
- **Backup & restore** saves your settings, themes, background photos, My words, learned words, OpenAI key and the stickers you made in one `.yboard` file, encrypted with a password you choose. Restore it on the same phone or a new one. Without the password nobody can open the file. Clipboard history, sticker packs, AI usage and the Gemma download are not part of it. Android's own backup leaves out the OpenAI key, the clipboard history, learned words and stickers.
- English (QWERTY) and Hebrew layouts, symbols, number pad; 🌐 switches language
- Looks like Gboard: the default dark theme uses Gboard's measured colors (#1E1E1E / #393939 / #444444),
  key sizes, letter size and icon sizes; Hebrew uses Gboard's layout (' - ק ר א ט ו ן ם פ, backspace
  at the end of the third row).
- 15 themes + your own saved themes
- Customize: background/key transparency, color / gradient / photo background (dim + blur), key style (filled/outline/flat), roundness, gaps, borders, shadows, all colors, font, letter size
- Reset (top right of Customize): back to the default look, optionally size & layout too;
  saved themes, languages, typing and sound settings are kept (`YboardSettings.withDefaultLook`)
- Layout: height, lift, number row, number hints, toolbar, one-handed mode
- Toolbar (Gboard order): app menu, undo, quick themes + transparency sliders, clipboard history,
  text editing (arrows, select, copy/paste, undo); one-handed mode is in the app under Layout & size
- Long-press: accents (é ñ…), numbers, punctuation; comma → emoji
- Space-bar slide moves the cursor, vibration & sound with strength/volume
- Quiet hours: under Sound & vibration, set a daily start and end time and pause key sounds, vibration, or both. Overnight schedules are supported; matching times mean all day. Usual settings resume afterward.
- Typing predictions and swipe ranking use Gemma 3 270M on the phone, cut to English and Hebrew (123 MB). The setup downloads it, or **Typing → Gemma** at any time. Voice typing, name spellings and emoji sprinkle use your OpenAI key.
- Font: Google Sans (what Gboard uses), bundled under the SIL Open Font License, trimmed to
  Latin + Hebrew (`res/font/`, license in `assets/licenses/`)
- Registers as ONE keyboard (no Android subtypes); 🌐 only flips English/Hebrew and never
  leaves Yboard. Android's own switch-keyboard button under the keys only disappears when
  other keyboards (e.g. Gboard) are turned off — the app's home screen links there.
- Bottom bar: the keyboard window reaches the screen bottom; `KeyboardRootView` pads the keys
  by the bar height (caption-bar inset on gesture nav, nav-bar inset on 3-button nav).

## Typing smarts
- Spelling corrections use the built-in dictionaries as you type, even without a downloaded
  model. Tap a correction to apply it.
- **Words** keeps My words, text shortcuts and learned words in one place.
- **Learn my words** offers your own words from their second use and the words you usually write next. It also lets you swipe any word you typed once and learns where your finger usually stops short of a key. What it learns stays on the phone and out of Android's cloud backup, unless you save a `.yboard` file.
- Dictionaries: Google's open-source Android keyboard (AOSP LatinIME) word lists, English +
  Hebrew, 60k words each, Apache-2.0 (`assets/dict/`, notices in `assets/licenses/`).
- Swipe typing works in ordinary text editors even when an app requests no suggestions, and in email and web address boxes. Password and numeric fields retain their specialized behavior.
- Swipe geometry supplies plausible words, then the local model ranks them using the whole message. Your own words and habits count too, general word frequencies do not. A rejected swipe guess is not learned as an accepted word.
- Tap a suggestion while typing to accept it and insert a space. The local model supplies next-word predictions and prefix completions using the whole message.
- Tap inside an earlier word in an editable draft to see replacements. Yboard replaces just that word when you pick a suggestion.
- A resident model and reusable sentence context reduce repeated work while typing. See [prediction behavior, model provenance and validation](docs/predictions.md).
- Choose a model and reasoning level for each cloud text feature under **OpenAI**. Load available model IDs from your OpenAI account. Models with OpenAI's Fast mode also show a checkbox for it: quicker answers at a higher price.
- AI usage and cost: **OpenAI → Usage & cost** shows input, output and cached token totals with USD cost estimates for today, the last 7 days and the last 30 days. A model breakdown is available. Cache-write charges and duration-billed speech are included separately.
- Stickers: the ones you made, the ones people sent you on WhatsApp, and free packs from [signalstickers.org](https://signalstickers.org/), each with a tab of its own. **New sticker** has an OpenAI image model draw one from your message, and every version is kept. Search works in English + Hebrew. See [stickers](docs/stickers.md).
- Slide-left-on-backspace deletes whole words.
- Emoji: every one the phone can draw, in one long list with your recent ones on top and kaomoji at the end
  (`assets/emoji/kaomoji.txt`). Hold an emoji for its skin tones, woman and man; your choice counts for all of
  them. Search in English + Hebrew uses Unicode CLDR keywords (`assets/emoji/keywords.tsv`).
- An emoji for the word you just wrote shows in the strip, like 🍕 for “pizza” or “פיצה”. It comes from a list of
  about 2,000 everyday words (`assets/emoji/words.tsv`) and can be switched off under **Typing**.
- Look: wallpaper colors (Material You, Android 12+), key press effects (pop/glow/ripple),
  RGB lights, 6 synthesized click sounds (`res/raw/key_*.wav`).

## AI voice typing (OpenAI, your own key)
- Add your OpenAI API key under **OpenAI**. Allow the microphone and choose the languages you speak under **Voice typing**. The key is encrypted with Android Keystore and excluded from Android's own backups and clipboard history. A `.yboard` backup includes it, encrypted with your password.
- Tap the keyboard microphone to record. The bars follow your voice, next to the time you have been speaking. Stop sends the recording to `gpt-transcribe`; typing and closing the keyboard count as Stop too. × throws the recording away.
- The review model receives the full transcript and active draft. It applies spoken edits and inserts dictation at the cursor or selection. For example, “It costs five thousand dollars. Change dollars to euros.” becomes “It costs 5000 euros.”
- Change the review model, reasoning and Fast mode in **Voice typing → Dictation review**. The default is `gpt-6-luna` with High reasoning, without Fast mode.
- My words go to OpenAI with each recording, so that names come out right. With a key saved, Yboard also sends them to find their spelling in the other language. Learned words are never sent.
- The rest happens in the background. While you stay in the same text box, the text goes in where the cursor was, also when you type on or lower the keyboard. If you left the box, the text waits above the keys: a tap puts it in, and × throws it away.
- A recording stays on the phone until its text is ready. Without a connection, Yboard sends it again once there is one.

## Code map
- `ime/YboardIME.kt` — the keyboard service (typing, shift, enter, panels)
- `keyboard/` — key layouts, drawing (`KeyboardView`), toolbar, panels, theme rendering
- `settings/` — settings model, theme presets, storage
- `backup/` — the encrypted `.yboard` file, saving and restoring
- `stickers/` — making, keeping, finding and sending stickers, the catalogue of packs
- `ui/` — the Yboard app screens (Jetpack Compose)

## Build
```
.\gradlew.bat :app:assembleRelease  # APK -> app/build/outputs/apk/release/
gradle :app:recordPaparazziDebug     # screenshots -> app/src/test/snapshots/images/
```

For updates on the owner's phone, set `yboard.signingStore` in the ignored `local.properties` to the original computer's debug keystore. Both build types use it. Keep the keystore outside the project and preserve a backup; a different key cannot update the installed app while retaining its data.

## Publish a release

1. Synchronize `main` with `origin/main` before starting work. Commit and push completed changes.
2. Set the release name and a larger Android version code in `version.properties`. Version codes are fixed per release and must always increase.
3. Keep the original signing key outside the checkout, configure it locally, and set `JAVA_HOME` (JDK 17) and `ANDROID_HOME`.
4. Write release notes to a file, then run PowerShell 7:

```powershell
./scripts/Publish-Release.ps1 -NotesFile /path/to/release-notes.md
```

The script runs the logic tests, builds the release APK, checks the original signing certificate, confirms local and remote source agree, and publishes a tag, APK and `update.json` to GitHub Releases. Names containing a suffix such as `-rc.1` become prereleases and are not offered by the app. `-SkipBuild` can publish an already tested APK after verifying its version and signature.

Every distributed APK belongs in a GitHub Release. APKs, local agent instructions, local settings, credentials and signing files are excluded from source history. The GitHub test workflow runs without signing keys or API keys. Publishing from another trusted machine requires the original signing key; the repository does not store or transfer it.

The model file has a release of its own, `gemma-3-270m-en-he`, which must not be marked as the latest one. Keep it: every new phone downloads Gemma from there. `scripts/trim-gemma.py` makes the file. A changed file needs a new release, because the app checks size and SHA-256.

The public download link uses the Cloudflare Worker in `cloudflare/` to redirect to the APK named in the latest stable release's `update.json`. Releases update the link automatically. Deploy Worker changes with `npx wrangler deploy --config cloudflare/wrangler.toml` from the repository root.

The app checks stable public releases without GitHub credentials, compares Android version codes, verifies the APK checksum, package, version and signing certificate, and hands installation to Android. Update checks send no keyboard text, typing history or OpenAI key.

## AI usage estimates

Tracking starts when the version with usage accounting first runs on a device. Earlier token usage cannot be recovered from Yboard. Only timestamps, feature/model names, token counts, speech duration and calculated charges are stored. The usage database stays in Android's private no-backup directory and survives app updates; it contains no prompts, replies, recordings or API keys. Records are retained for 90 days.

Costs use the [OpenAI API price card](https://developers.openai.com/api/docs/pricing), checked on December 25, 2026, and are stored at request time. Fast mode has its own prices. Cached input is already part of total input, and reasoning is already part of output. Ordinary input, cached reads and both cache-write lifetimes are priced once each. Current transcription models use their published per-minute rates; when the API omits duration, sent audio duration is marked as estimated.

These figures cover this Yboard installation, not the whole OpenAI account or its bill. Missing usage, unsupported rates and interrupted requests are identified instead of being presented as fully priced. Prices can change, and the UI shows the date of the bundled price card.
