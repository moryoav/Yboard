# Stickers

The sticker button beside the microphone opens a screen with tabs: recently used, **Made by me**, **From WhatsApp**, one tab for each pack, and a plus for more packs. A tap sends a sticker and the screen stays open. Holding a sticker shows it large, with a button to delete it, to remove its pack, or to hide it if it is WhatsApp's. The search finds your own stickers by the text they were made from, and stickers of packs by their emoji or the name of the pack. WhatsApp's have no words to find them by.

## Making one

**New sticker** has an image model draw a sticker from the selected text, or from the whole message. With an empty box it asks for a text. Text in password fields is never read. If there are stickers from the same text, they show up first, and only **Another version** orders one more. Nothing is ordered before one of these two buttons is tapped.

A finished sticker is always kept, also when the screen was left in the meantime, because it is paid for. Requests run one after the other and end after three minutes at the latest.

The image model is set under **OpenAI → Sticker images**. The default is GPT Image 2.6 Flare with low planning and medium rendering quality. GPT Image 2.6 models offer low, medium, high or default planning; other image models use their own defaults. A model that can't make the sticker leads to a message, never to a different model. The request holds the text and is billed to the saved OpenAI key. Its tokens are part of **Usage & cost**; unknown prices and missing token counts are marked there.

The picture becomes a transparent 512 × 512 WebP of at most 100 KB on the phone, which is what WhatsApp asks of a sticker.

## Where they are

- Stickers you make: `files/stickers/mine`, each with its text in a file next to it. A `.yboard` backup has them. Restoring one adds what is missing.
- Packs: `files/stickers/packs`, a folder for each. Not in the backup; they can be added again.
- WhatsApp's stay in WhatsApp's folder, which Yboard can read once it was chosen on Android's own screen. A copy is made of the ones you send, because another app's file can't be passed on, and removed when they are no longer among the recent ones.

None of them is in Android's own cloud backup, which has room for 25 MB for each app.

Up to 1.39.0 the stickers you sent were only in the cache, for seven days. The first start of the sticker screen takes them over, without their text.

## Packs

The catalogue is [signalstickers.org](https://signalstickers.org/), where people list packs they made for the messenger Signal. It is loaded when the plus is tapped, at most once a day (about 1.2 MB), and searched on the phone. A Hebrew word is looked up in English too, with the words of the emoji search. Packs for adults are left out, and so are moving ones, because Android can't play their format.

The pictures come from Signal's servers and are encrypted. The key of a pack is in the catalogue: HKDF-SHA256 makes an AES-256-CBC key and an HMAC-SHA256 key from it. A pack is added complete or not at all. Pictures that are too large for WhatsApp are made smaller.

Requests name a pack or a sticker and contain nothing you typed.

## Sending

Yboard hands over the file with Android's rich content API. An app that asks for `image/webp.wasticker`, like WhatsApp, gets that type; others get `image/webp`. The app decides whether it sends the sticker right away or shows it first. In apps that take no pictures from keyboards, a message says so.

## Tests

`StickersTest` covers the storage, the backup, the catalogue, the encryption and the search, `StickerShots` has pictures of every screen. On a dedicated emulator, `KeyboardSmokeInstrumentation` uses the screens with a finger: `-e mode stickers` in airplane mode, `sticker_packs` with the internet, `sticker_whatsapp` with a stand-in for WhatsApp, `sticker_pictures` and `sticker_many`. None of them orders anything from OpenAI.
