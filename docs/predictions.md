# Local word predictions

Typing and swipe ranking use Gemma 3 270M Base, cut to English and Hebrew. The setup on a
new phone downloads it (123 MB), and **Typing → Gemma** does so at any time.
It runs through the pinned llama.cpp runtime on the device. The download is verified by size
and SHA-256 and stays in private no-backup storage across app updates.

The download continues after you close the app or the screen turns off, and a notification
shows its progress. It also goes on if the phone ends Yboard meanwhile. After a loss of
connection Yboard keeps trying for about a minute. When Wi-Fi drops and only mobile data is
left, it stops until you resume it. The part that has arrived is kept.

Use **Remove** next to the model to free its storage. Download it again from the same
screen to resume contextual predictions and glide typing.

Versions before 1.34 used the full Gemma 3 270M Base (241 MB), and versions before 1.27
also offered Qwen3-0.6B-Base and Qwen3.5-0.8B-Base. A phone with one of these keeps using
it until the cut Gemma is downloaded. The home screen offers the download. Yboard then
switches to the new file and deletes the old one. Versions 1.23 to 1.27 could also add a personal
adapter trained on a home server. Later versions delete the adapter, its sign-in, and
any drafts that were waiting to be sent.

While typing, the built-in English and Hebrew dictionaries can complete a prefix of
3 to 32 characters when the local model has no matching extension. They also
offer spelling corrections for extra, missing, swapped, and mistyped letters in
unfinished words. Both work without a downloaded model. Tap a suggestion to apply it.
Press space to keep the spelling you typed.
Explicit text shortcuts and email helper buttons remain available.
Historical cloud prediction usage remains readable.

## Your own words

With **Learn my words** enabled, Yboard offers words such as names and slang from
their second use, even when the model does not suggest them. It also remembers which
words you usually write after another word, one word back. Completions and next words
are ranked by the model's probability mixed with both habits. One use hardly counts.
After about twenty uses of the previous word, your history weighs as much as the model.
The strip leaves out words that only repeat another one, such as `tomorrow-`, and the
dictionary fills the remaining places from three typed letters.

The same habits help rank swipes, and any word you wrote once can be swiped. The English
dictionary also holds about 1,700 rare abbreviations such as LCR and ADP. To a swipe they look
like ordinary words, so they can be swiped only once you used them or added them to My words.
Explicitly choosing a suggestion counts more than keeping an automatic glide guess. When you
edit a recently learned word in the same field, Yboard takes back that occurrence, including
what it followed, and learns the corrected spelling when you finish the edit.

Yboard also learns how your finger moves. For every letter it keeps the average distance
between the middle of the key and the point your finger reaches in swipes you kept, and
compares new swipes with those points. It stores one average per letter and no paths, and
it keeps separate averages for each language, for one-handed mode and for a wide screen.
Recent swipes count more, so it follows a new grip.

Up to 3,000 words and 4,000 previous words with 32 followers each are kept per language
in private app storage. They are not part of Android's cloud backup. A direct transfer to
a new phone includes them, but not the finger averages, which depend on the phone. A `.yboard`
backup holds both, and brings the finger averages back only on the same phone model.
**Clear learned words** deletes everything, and removing one word also removes it from what
follows other words. Password, email, web address and private-learning fields are never
learned from. Email boxes still use your own words to read swipes, because names are often
among them.

When there is no room for a new word, Yboard forgets the ones you use least. Ordinary words
go first, because the dictionary still knows them, unless you use them often.

## Context and latency

The model receives the whole message before the cursor, plus the unfinished word as a
completion constraint. A brief message cue keeps short fragments in a natural-text context
rather than code completion. In a text of more than 2,000 characters it reads about the
last 1,000 to 2,000, from the start of a sentence. That start stays in place while you type
and moves once for every 1,000 characters, so the model usually reads only the new words.

The model stays resident, reuses sentence token evaluation and computes candidates on
one dedicated worker. It stops following a word as soon as it is less likely than the
last one it would show. New incompatible edits cancel old work and go on from the text
it has already read. Compatible prefix updates can reuse an in-flight result. Model
suggestions match the current prefix and use established spellings where available.
Unrecognized mixed-case suggestions need support from the typed capitalization. Word
scores include a word-boundary probability to distinguish complete words from partial
tokens. Suggestions remain stable while the strip is pressed. Cold model loading is
slower than warm inference.

After a completed word, the model returns up to six word candidates and scores a
comma and a period. The strip fits the strongest suggestions into the available
width at the usual text size. When a mark is likely, it can appear alongside the
words. Tapping it attaches the mark to the preceding word and leaves a space for
continued typing.

An emoji for the last word or two can follow the words, like 🍕 after `pizza`. It comes
from a fixed list of everyday words (`assets/emoji/words.tsv`), not from the model.
While you are typing the word, the emoji takes the place of the third suggestion.

Swipe geometry and the existing lexicon supply up to 24 plausible matches without
frequency scores. The swipe may miss the middle of the first and last key by up to 1.35 key
widths, and up to four words that miss by a little more are added. The model evaluates their
conditional word probabilities against the sentence in a shared-context batch. The final
score is the logarithm of that probability, mixed with your own habits, minus five times the
path distance. Geometry allows one rounded turn and still checks that the path passes the
keys in order. The model resolves linguistic ambiguities. A gesture starts preparing the
context before the finger lifts. Ranking reuses that preparation when the editor target and
model still match.

Tapping inside an earlier word in an editable draft opens replacement suggestions
automatically. The replacements stay available when the caret moves from inside the
word to its end. Yboard can reuse recent glide alternatives from the current editing
session. For other words, it offers nearby spellings from its English or Hebrew
dictionary and uses the local model to order alternatives when available. Accepting a
replacement edits only the target word and preserves surrounding text.

Email and web address boxes show no predictions. There the model only ranks swipes.
In email boxes it also reads a short hint in front of the text, so that a name is judged
as a name and not as the start of a message. What you usually write in messages, or
begin them with, does not count there.
Password, private-learning, number, phone and incompatible editor fields do not feed
prediction inference. Context is cleared when the input session ends. A missing model
or inference error shows a status when the strip has no suggestions. Keyboard text
and predictions are not logged or persisted by the model engine.

## The cut model

Gemma cuts text into 262,144 word pieces for many languages. The table with one row for each
piece makes up three quarters of its weights, and the model goes through all of it for every
suggestion. [`scripts/trim-gemma.py`](../scripts/trim-gemma.py) keeps 93,951 pieces:

- everything the English and Hebrew dictionaries of the app need
- all Hebrew pieces and the 40,000 most common Latin ones
- digits, signs, emoji and other single characters, except those of other scripts
- control pieces and single bytes, which can still spell any text

Nothing is trained, and all weights that stay are the original ones. The engine needs
a third to a half less time for the same request, depending on the processor.

The two were compared on recent public messages of 15 English and 6 Hebrew writers, with
learning off. The next word was among the three suggestions in 41.6% of the English places
(full model: 41.3%) and in 14.4% of the Hebrew ones (14.4%). Hebrew text is as likely to the
cut model as to the full one. English text is slightly less likely, by 2.5% in bits per letter,
mainly because of rare and technical words that it now spells in smaller pieces.

## Model provenance

- Runtime: [llama.cpp](https://github.com/ggml-org/llama.cpp/tree/2d8a32502909ca065c41c4cf5f2fb1c427c047fc), MIT.
- Full model: [ggml-org's pinned Q4_0 GGUF](https://huggingface.co/ggml-org/gemma-3-270m-qat-GGUF/tree/455826a6464d1f352ff560df17f6f9eeec230082) of Gemma 3 270M Base, from [Google's pretrained QAT checkpoint](https://huggingface.co/google/gemma-3-270m-qat-q4_0-unquantized). It is 241,409,024 bytes. SHA-256 `0c4a546e737759fd7c60f4c34704f12cc3273222ba44a5bc3d6ba9d6053a9f9f`.
- Cut model: `gemma-3-270m-qat-Q4_0-en-he.gguf`, made from it by `scripts/trim-gemma.py`. It is 122,794,432 bytes. SHA-256 `335076a0a6e6e590f73f12f1db287078b4fec21fbfcf13dcda96b86cb017f813`.
- Gemma's first download requires agreement to the [Gemma Terms of Use](https://gemma.ai/resources/terms/), which incorporate the [Gemma Prohibited Use Policy](https://gemma.ai/resources/prohibited_use_policy/). The terms and notice ship in `assets/licenses/` alongside the runtime license.

The app downloads the cut model from a [GitHub release of its own](https://github.com/moryoav/Yboard/releases/tag/gemma-3-270m-en-he), which also holds the terms and the notice.

## Validation

`SentenceContextTest` and `LocalPredictionTest` check which part of a text is read, Hebrew/English boundaries,
absolute cursor anchors, frequency-independent geometry and model/shape ranking.
`qwen_core` instrumentation runs actual local English/Hebrew completion, ambiguous
swipe word scoring and cancellation. `qwen_download` checks the public download, pause,
resume and verification, and the switch from a model left by an earlier version.
`prediction_ime` drives the real service in a
separate synthetic editor to check completion, consecutive suggestion acceptance,
literal typing, whole messages, glide ranking, learned words, cancellation and
private/password fields.
`spelling_ime` checks corrections during typing and when revisiting a word in the draft.
`email_language` and `email_swipes` check the language key and swiped names in email boxes.
These fixtures do not establish broad language accuracy. Phone latency must be measured
on the actual device.

`prediction_benchmark` times synthetic English and Hebrew next-word, prefix, and
24-candidate glide ranking workloads after an initial warm-up prediction.
`glide_rank_benchmark` reports repeated warm ranking times and exact score bits
for those 24-candidate batches. `glide_ime_benchmark` replays English and Hebrew
touches with a fixed interval before release and reports time from release to
editor insertion, along with the suggestion strip.
