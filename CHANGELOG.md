# Changelog

## 1.42.1

- Fixed repeated deletion when a finger slides off Backspace. Holding the key still repeats, and swiping left still selects whole words when enabled.

## 1.42.0

- Made swiping less strict about where your finger starts and lifts. It can miss the first and last letter by about a quarter of a key more.
- Rare abbreviations such as LCR and ADP no longer take the place of ordinary words when you swipe. Common ones like PC and UK still work, and any other works once you have typed it or added it to My words.
- When Yboard has learned 3,000 words in a language, it now first forgets ordinary words you rarely use, because its built-in list still knows them. Your own words, such as names and slang, stay longer.

## 1.41.1

- Removed the settings button next to "Transcribing…". Nothing opens by accident there any more.

## 1.41.0

- Voice typing now finishes in the background. After Stop you can type on, lower the keyboard, leave the app or turn the screen off.
- As long as you stay in the same text box, the text still goes in by itself, where the cursor was. If you left the box, the text waits above the keys the next time the keyboard opens: a tap puts it in, and × throws it away. Spoken corrections work in both cases.
- Typing or closing the keyboard while you speak now counts as Stop, so nothing you said is lost.
- Without internet, a recording is kept, and Yboard writes it down by itself once you are online again.
- The microphone stays free while an earlier recording waits.
- The picture of your voice is now nearly three times as wide. It moves smoothly, and the time you have been speaking shows next to it.
- Fixed swiping left on backspace, which could get stuck when the keyboard closed in the middle of it.

## 1.40.0

- Added a sticker screen with a tab for recently used stickers, the ones you made, WhatsApp's and each pack. A tap sends a sticker, and the screen stays open for the next one. Hold a sticker to see it large, or to delete it.
- Stickers you make are now kept, newest first, and a `.yboard` backup has them too. The ones from the last days are taken over.
- The sticker button now opens this screen at any time, also with nothing in the box. A sticker is made only when you tap New sticker. It shows much larger, every version of it is kept, and you can leave while it is being made.
- Added the stickers people sent you on WhatsApp. Choose WhatsApp's folder once, and they show up in a tab. They stay on your phone.
- Added free sticker packs. The plus opens the catalogue of signalstickers.org with about 6,800 packs, around 50 of them in Hebrew. Look through topics or search. No account is needed.
- Added a search for stickers in English and Hebrew. It finds yours by the text they were made from, and packs by emoji and name.
- Added a key that switches between emoji and stickers.
- Fixed short messages that Android hid when Yboard may not send notifications, for example after tapping ✨ with nothing in the box. They now show inside the keyboard.

## 1.39.0

- Added all the emoji your phone can show: up to 1,900 instead of 650. They are in one long list, with your recent ones on top and a tab for every category.
- Made room for more of them at once: nine in a row, with the search and the tabs in place of the toolbar. The keyboard keeps its height.
- Added skin tones, woman and man. Hold an emoji that has a small mark in its corner, then slide to the one you want, or let go and tap it. Your choice counts for all emoji from then on.
- Added an emoji to the strip for the word you just wrote, like 🍕 for “pizza” or “פיצה”. A tap adds it after the word. To switch this off, open Typing → Emoji suggestions.
- The emoji screen and the search now vibrate and click like the keys, and what you touch lights up.
- The emoji search shows your recent emoji before you type, and “love” and “לב” find ❤️ first.

## 1.38.0

- Updates now download in the background. The download continues when you leave the page or close Yboard, and a notification tells you when the update is ready. Tap it to install. If you stay on the page, the installation opens by itself, as before.
- An update that has arrived waits under About until you install it, also after a restart of the phone and without internet.
- A short loss of connection no longer ends the download of an update. A download that stopped goes on from where it was, and one that began on Wi-Fi doesn't move to mobile data by itself.
- Fixed updates that could not be downloaded over a slow connection, because Yboard gave up after two minutes.
- Added Cancel download.
- The Gemma download now goes on by itself if the phone closes Yboard in the meantime.

## 1.37.2

- Added swipe typing to email boxes, for example to find a contact by name. Words come in small letters there, as in an address. Names you typed in other boxes are recognized too. Nothing is learned from email boxes.
- After a swipe in an email box, the strip shows other words it could be, next to @gmail.com. Tap one to replace the word.
- Improved swiping the first word of a message, in every box. It was misread more often than the words after it.

## 1.37.1

- Added the language key 🌐 to email boxes, such as To in Gmail. They still open in English, and one tap switches to Hebrew, for example to find a contact by name.
- Removed endings like @gmail.com from the strip while you type Hebrew in an email box.

## 1.37.0

- Removed the Your email field. Google or your password manager already offers your address in email boxes, and Yboard's own never showed next to theirs. The saved address is deleted. The @ and .com keys and endings like @gmail.com stay.
- Renamed the switch Passwords & codes to Form filling, because it also covers names, addresses, phone numbers and cards. The section around it is called Email & forms now.
- Fixed form suggestions that sometimes didn't appear until you tapped another field.
- Fixed long form suggestions running under the symbol at the right end of the strip.
- Fixed form suggestions missing in address boxes with several lines after you had used another field of the form.

## 1.36.1

- Took the clipboard history out of Android's own backup and out of transfers to a new phone, because copied text is often private. Your history on this phone is kept. Android deletes the older backup when it makes the next one.
- Corrected the text under Your email. It said that the address stays on the phone, but Android's own backup includes it with your settings.

## 1.36.0

- Reorganized the settings into four groups on the home screen: Look, Typing, AI and App. Settings search and the links from the keyboard lead to the new places.
- Added an OpenAI page for your key, the models and the costs. The key was under Voice typing before.
- Added a Words page for My words, text shortcuts and learned words.
- Shortened the Typing page. Gemma is there now, the swipe trail has a page of its own, Email & passwords is at the end, and Typing diagnostics is under About.
- Moved the switch for the toolbar to the toolbar page, and your own themes above the ready-made ones.
- Changed Dictation review under Voice typing to open its choice right there.
- Corrected the privacy texts. My words said that they stay on the phone. With an OpenAI key saved, Yboard sends them to OpenAI to find their spelling in the other language, and again with each voice recording. About now also says that voice typing sends the text of the field and that stickers send your message.
- Removed the second Reset button from Customize look, and outdated texts about autocorrect and about predictions sent to OpenAI.

## 1.35.0

- Added a Fast mode checkbox to the model settings of Dictation review, Emoji sprinkle and Name spellings. It appears when the chosen model supports it. OpenAI answers quicker and charges more, for most models twice the price. It is off until you tick it.
- Updated the OpenAI prices behind the cost estimate. It now covers Fast mode, GPT-6.2 Sol, GPT-6.2 Astra and GPT-6.3 Astra, and uses the current price of GPT-5.6 Sol.
- Fixed the Save button of the model settings disappearing behind the keyboard when the text is large.

## 1.34.0

- Changed the local model to a version of Gemma 3 270M cut to English and Hebrew. It takes 123 MB instead of 241 MB and makes suggestions and swipes faster. It is as good as before in Hebrew and slightly weaker with rare English words.
- Added an offer on the home screen for phones with the full Gemma. They keep using it until the new one is downloaded. Yboard then deletes the old file.

## 1.33.1

- Fixed the `.com` key in email boxes. Its text now fits the key, and so do its preview and the choices you get by holding it.

## 1.33.0

- Added Backup & restore to the home screen. It saves your settings, themes, background photos, My words, learned words and OpenAI key in one `.yboard` file, and brings them back on the same phone or a new one.
- Added encryption with a password you choose. Without it, nobody can open the file, so keep it somewhere safe.

## 1.32.0

- Added a guided setup for a new phone. It takes you through turning on Yboard, making it your keyboard and downloading Gemma, then optionally the microphone, notifications and updates. Each step opens the right place in Android and continues as soon as it is done. The last page is there to try typing and swiping.
- Added Setup guide to the home screen, which opens the setup again at any time.
- Changed the Gemma download to continue after you leave the app or the screen turns off, with its progress in a notification. It recovers from a short loss of connection and uses mobile data only when you say so.
- Added a button to Android's settings for when the microphone was refused and Android no longer asks.
- Fixed the button that turns update notifications back on. After you had refused them, it opened a switch without effect.
- Fixed screens that jumped back to the top when you returned to them.

## 1.31.0

- Changed the text the local model reads from the last two sentences to your whole message. In a very long text it reads the last part.
- Reduced the work for each suggestion by a quarter to a third. The suggestions stay the same.
- Fixed the model reading the same text again when you type on before the suggestions arrive.

## 1.30.0

- Added your own words and habits to swipe recognition. A word you typed once can be swiped.
- Added a finger map. Yboard learns where your finger usually stops for each letter from swipes you keep, and compares new swipes with that.
- Changed the balance between path and sentence, so a word that fits the sentence wins more often over one that fits the path slightly better.

## 1.29.0

- Added your own words to the suggestions while typing. Names and slang appear from their second use, even without a downloaded model.
- Added next-word suggestions from what you usually write after a word. A corrected word is taken back.
- Removed suggestions that only repeat another one, such as “tomorrow-”. The dictionary fills the free places.
- Excluded learned words from Android's cloud backup. A direct transfer to a new phone still includes them.
- Fixed learning of a typed word that is followed directly by a swipe.

## 1.28.0

- Removed Personal Gemma, including email sign-in, training draft sync, and automatic model updates. Predictions and swipe typing continue on the device with Gemma 3 270M.
- Updating deletes the personal model, the saved sign-in, and any drafts still waiting to be sent.

## 1.27.0

- Removed the Qwen3 and Qwen3.5 local models. Gemma 3 270M is now the only on-device model for predictions and swipe typing.
- Phones with Gemma downloaded switch to it and free the storage used by Qwen. Phones with only a Qwen model keep using it until Gemma is downloaded under AI models → Local predictions.

## 1.26.6

- Saved completed dictation recordings on the device before upload. Tap Retry in the microphone slot after a connection failure, processing error, or keyboard close.

## 1.26.5

- Fixed top-row long presses to select the digit by default when the number row is off.

## 1.26.4

- Allowed daily Personal Gemma draft sync over any internet connection, including mobile data on battery power.
- Added a Sync drafts now button and upload status in Personal Gemma settings.

## 1.26.3

- Fixed Personal Gemma draft sync so pending receipts retry between daily uploads and queued batches can sync in the same session.

## 1.26.2

- Fixed dictation review turning spoken requests into drafted replies.

## 1.26.1

- Enabled automatic Personal Gemma updates over Wi-Fi while the phone is running on battery.

## 1.26.0

- Added tappable comma and period suggestions when the on-device model predicts them after a word.
- Fitted next-word suggestions to the available space so short words can leave room for an extra suggestion.

## 1.25.0

- Added opt-in encrypted draft sync for WhatsApp and ChatGPT/Codex on Android.
- Added automatic Unraid training with held-out next-word checks and automatic Personal Gemma model updates.

## 1.24.0

- Added Cloudflare email sign-in for Personal Gemma downloads and updates.

## 1.23.1

- Increased typing diagnostics retention from 8 MiB to 64 MiB and streamed exports to keep memory use low.
- Increased the Unraid trainer’s log upload limit to 64 MiB and streamed log processing.

## 1.23.0

- Added Personal Gemma under AI models. Download a private adapter trained on Unraid and use it for offline predictions and swipe typing.
- Added a Docker training service that recovers drafts from typing diagnostics and publishes verified adapters to Cloudflare.

## 1.22.0

- Added a one-tap switch between suggestions and shortcuts while typing. Tap the four-square icon to show shortcuts and the chevron to return to suggestions.
- Moved Settings to a gear in the shortcuts row. Shortcuts stay visible until you switch back or leave the text field.

## 1.21.3

- Fixed missing word completions like `animatio` → `animation` by offering matches from the built-in dictionary when the prediction model has no completion.

## 1.21.2

- Replaced the Settings shortcut during voice recording with an X that discards the audio without sending it for transcription.

## 1.21.1

- Added a link to the Yboard GitHub repository under About.

## 1.21.0

- Added Share Yboard under About. The shared link always points to the latest stable Android APK.

## 1.20.0

- Transcribed the complete audio after tapping Stop and reviewed the draft with GPT-6 Luna High. Spoken edits, including replacements and punctuation changes, are applied in one update.
- Added model and reasoning settings for dictation review.
- Added a live recording waveform and an animated progress indicator for transcription and review.

## 1.19.4

- Applied complete spoken draft edits, including word replacements, while the microphone stays on.
- Prevented late transcription results from applying the same live edit twice.

## 1.19.3

- Fixed spoken word replacements getting stuck in the toolbar while waiting for the last word of the command.
- Added a recording retry when live transcription finishes a replacement command without both words.

## 1.19.2

- Restored the keyboard shortcuts, including the microphone, when opening an empty message composer.
- Fixed spoken word replacements and sentence deletions, including repeated edits transcribed without punctuation between them.
- Converted spoken quantities such as “five thousand” to digits during live and recorded dictation.

## 1.19.1

- Fixed corrections and alternate suggestions sometimes leaving the tapped word unchanged.

## 1.19.0

- Added spelling corrections to the suggestion strip while typing, including for unfinished words in English and Hebrew.
- Improved spelling suggestions when revisiting a word and kept corrections available without a downloaded model.

## 1.18.1

- Improved glide recognition for swipes that start or end near the intended key, and gave sentence context more weight when the first choice fits poorly.
- Reduced local model work by filtering glide candidates before scoring and checking only the tokens that can end a word.
- Added timing breakdowns for glide ranking to the typing diagnostics log.

## 1.18.0

- Added opt-in typing diagnostics with an exportable log of glide paths and candidates, suggestions, and before-and-after text edits.

## 1.17.10

- Kept the screen awake from the start of voice typing until transcription finishes or the keyboard closes, then restored normal screen timeout behavior.

## 1.17.9

- Fixed Smart commands for removing a named word, removing the last few words, and clearing text after the last period.
- Recognized those deletions after correction phrases and when several arrive in one transcript.

## 1.17.8

- Formatted explicit dictated clock times locally, so “ten p.m.” becomes “22:00” in the preview and final text.

## 1.17.7

- Added voice typing examples for numeric quantities and 24-hour times, such as “3 tickets” and “22:00”.

## 1.17.6

- Fixed voice typing leaving close misspellings of saved My words entries in the same alphabet.
- Enforced the selected voice typing languages in live previews and final text, with a retry when another language is detected.

## 1.17.5

- Fixed learned words keeping credit for a typo after you edit it or choose a correction.

## 1.17.4

- Showed the clipboard paste preview when text is copied while the keyboard is open.
- Shortened the voice typing status to “Listening…”.

## 1.17.3

- Centered the clipboard paste preview above the keyboard.

## 1.17.2

- Fixed inline autofill chips appearing as a blank row above the keyboard.
- Kept the toolbar shortcuts visible when autofill provides only empty chips.

## 1.17.1

- Centered the Connecting and Listening messages in the voice typing toolbar.

## 1.17.0

- Added a paste suggestion when the keyboard opens within two minutes of copying text. Tap the preview to paste the full text.

## 1.16.5

- Added Fastest and Most accurate options for live transcription under Voice typing → Listening preferences.

## 1.16.4

- Removed the chat and keyboard previews from the main settings screen.
- Kept the “Tap here to try Yboard” field visible above the keyboard when it opens.

## 1.16.3

- Spaced all keyboard toolbar shortcuts evenly, including the microphone.

## 1.16.2

- Removed the duplicate Local predictions controls from Typing. Manage local models in AI models.
- Opened AI models from the keyboard when a local model needs to be downloaded or fixed.

## 1.16.1

- Removed the duplicate Emoji sprinkle toggle from Typing. Find the control under Layout & size → Toolbar shortcuts.

## 1.16.0

- Added a list of learned English and Hebrew words under Typing, with an option to remove individual words.

## 1.15.1

- Removed cached update APKs for the installed version and older versions when opening Yboard.

## 1.15.0

- Added a setting to hide the sticker button while word suggestions are showing and keep it on the shortcut bar.

## 1.14.1

- Fixed the key press effect getting stuck after opening the emoji picker and returning to the letter keys.

## 1.14.0

- Added toolbar shortcut visibility and ordering in Layout & size, with a live preview and a reset button.
- Added an optional emoji picker shortcut above the keys.

## 1.13.0

- Added a small on-device boost for words you use often when ranking close glide matches and typed-word completions.

## 1.12.6

- Enabled glide typing in browser address bars and other URL fields. Word suggestions, autocorrect, and learning stay off in these fields.

## 1.12.5

- Reduced duplicate work when scoring glide candidates and reused sentence preparation from the current gesture.

## 1.12.4

- Kept plausible glide words in contention when a turn clips one key, so sentence context can help pick the word.
- Fixed mixed-case model suggestions and kept glide alternatives available when the caret returns to the end of a word.

## 1.12.3

- Recognized spoken periods between sentences during continuous dictation and preserved common literal uses such as “trial period”.
- Improved spoken punctuation in English and Hebrew, including commas, colons, question marks, exclamation marks, and ellipses.

## 1.12.2

- Added automatic spacing when typing letters after a glided word. Punctuation stays attached to the preceding word.
- Capitalized the standalone English pronoun “I” at word boundaries.

## 1.12.1

- Added a Remove action for downloaded local models. Removing the active model switches to another installed model when one is available.

## 1.12.0

- Added Gemma 3 270M Base as a 241 MB downloadable model for local word suggestions and swipe typing.

## 1.11.0

- Reopened replacement suggestions when you tap inside an earlier word in editable text. Picking a replacement keeps the surrounding spaces and punctuation.
- Restored recent glide alternatives when available and offered local spelling alternatives for other words.

## 1.10.0

- Added Qwen3.5-0.8B-Base as an optional on-device model for word suggestions and swipe typing.
- Added a selector to switch between downloaded models in Typing or AI models.

## 1.9.5

- Kept dictation together across pauses so automatic punctuation can use the words on both sides of a hesitation.
- Kept pauses for recognized voice commands and the optional microphone timeout.

## 1.9.4

- Kept short hesitations in the same voice transcription segment when a sentence appears unfinished.
- Fixed extra capitalization in dictated text and kept capitalization after spoken sentence punctuation.

## 1.9.3

- Added optional update notifications under About. Yboard checks for new releases in the background roughly every three days and shows one alert per version.
- Opened the in-app updater when an update notification is tapped.

## 1.9.2

- Fixed commas and periods after tapping a suggestion for a typed or swiped word. Punctuation now replaces the space added by autocomplete.
- Improved automatic punctuation in English and Hebrew voice typing for both live and recorded transcription.

## 1.9.1

- Queued consecutive glides so you can swipe the next word immediately. Recognized words appear in the order you swiped them.

## 1.7.4

- Added daily quiet hours under Sound & vibration, with start and end times and separate sound and vibration controls.
- Added overnight schedules and automatic return to the usual feedback settings when quiet hours ends.
- Applied quiet hours to key sounds, touch vibration and sound previews without changing the usual preferences.

## 1.7.3

- Disabled Android's system spell checker while Yboard is active to prevent incorrect spelling underlines on Hebrew text in apps such as WhatsApp.
- Kept Yboard's own word suggestions and corrections available.

## 1.7.2

- Fixed language switching to immediately show the new language's letters from either symbols page, including in the settings preview.

## 1.7.1

- Matched the sticker toolbar button to the emoji button with a centered icon, no text label and no permanent circle.

## 1.7.0

- Replaced the bundled test button with AI sticker creation from typed or selected text.
- Added an in-keyboard preview with Recreate, Send and Back controls, without changing the typed draft.
- Added image-model selection and supported planning levels under AI models, plus image API usage and cost accounting.
- Added transparent 512 × 512 WebP preparation, private cache sharing and cancellation when leaving an editor.

## 1.6.1

- Fixed WhatsApp sticker insertion by using its advertised image/webp.wasticker content type.
- Added regression coverage for WhatsApp's actual advertised formats and sticker-type preference.

## 1.6.0

- Added a bundled transparent WebP sticker and a Test button beside the keyboard microphone.
- Added direct image handoff with temporary read permission and clear feedback for unsupported or rejecting apps.
- Kept the test button available while suggestions are showing and added an accessibility action.

## 1.5.0

- Preserved unfinished dictation across slow responses and live connection failures, with ordered recorded-phrase recovery.
- Added session readiness checks, bounded transcription requests, and visible recovery messages.
- Prevented late callbacks from editing text or starting work after dictation ends.
- Stopped dictation safely when the cursor moves, and made Smart commands off type commands literally.
- Added Faster, Balanced and More accurate transcription modes, adjustable phrase pauses, and silence timeout choices including Never.

## 1.4.0

- Added daily, weekly and monthly AI usage and USD cost estimates to AI models.
- Added input, output, cached-read and cache-write accounting with model breakdowns.
- Added duration-based speech cost tracking and persistent private usage storage.
- Marked incomplete usage and missing prices explicitly, and preserved historical estimates at the rates used when recorded.

## 1.3.0

- Added update checking under About using public GitHub Releases.
- Added APK download, checksum and signing-certificate validation, and Android's installation prompt.
- Added fixed release version codes and a release-publishing script that checks source synchronization and signing.
- Excluded local agent instructions, keys, credentials, generated files and APKs from Git history.

## 1.2

- Improved glide typing across text editors and word-frequency ranking.
- Added personal word learning and immediate next-word suggestions.
- Added per-feature AI model and reasoning settings.
