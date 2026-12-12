# Yboard trainer

The trainer runs on Unraid. Import a Yboard typing diagnostics export, review
the draft count, and choose **Train and publish** when ready. Further imports
add drafts to the local corpus. Overlapping exports update matching editor
snapshots and identical drafts count once. A successful repeat with the same
corpus reuses the published result.

The dashboard accepts typing logs up to 64 MiB. Yboard rotates its log in two
32 MiB segments. Import exports periodically if you want to keep drafts from
older segments in the training corpus.

Yboard diagnostics can record several copies of a draft as you edit it. The
importer takes complete text at the end of an editor session or before the
app clears the composer. This identifies likely finished drafts. Sent status
depends on the messaging app. Private, password, URL, and email fields are
excluded. The local database keeps the derived drafts, source apps, and
import history. Cloudflare receives only the GGUF adapter.

## Unraid setup

Build with `docker compose build` from this directory. Set `TUNER_BIND` to the
LAN address where the dashboard should listen. Leave it on loopback for an
SSH-forwarded setup. Configure `TUNER_DATA` as a private persistent directory.
The container runs as UID and GID 10001. Give that user access to the directory
and keep its contents private. Use the LAN dashboard over a trusted local
network.

Under `TUNER_DATA/secrets`, provide three 43-character URL-safe random keys
(each can be generated with Python's `secrets.token_urlsafe(32)`).

| File | Purpose |
|---|---|
| `dashboard-key` | Dashboard password for the user `owner` |
| `download-key` | Android download key and Worker secret `PERSONAL_DOWNLOAD_KEY` |
| `publish-key` | Trainer upload key and Worker secret `PERSONAL_PUBLISH_KEY` |

Bind the private Workers KV namespace as `PERSONAL_MODELS` in the Yboard
download Worker. Set both Worker secrets and deploy from `cloudflare/`.
The Worker stores the latest verified adapter and its metadata together.
Cloudflare edge caches can take up to a minute to show a recent publication.

For email sign-in, protect `yboard-model.yoavmor.com` with a self-hosted
Cloudflare Access application. Allow the owner's email through the One-time PIN
provider, enable Managed OAuth, and allow the exact redirect URI
`https://yboard.yoavmor.com/personal-gemma/authorized` for public clients. Set
`PERSONAL_ACCESS_AUDIENCE` in `wrangler.toml` to the application's audience tag
and the Worker secret `PERSONAL_ACCESS_EMAIL` to the address in the policy.

Prepare the immutable Gemma base and model configuration with
`docker compose run --rm --no-deps trainer python /app/gemma_assets.py /data/assets`.
The trainer dequantizes the pinned base weights for training. It tokenizes
text directly from the GGUF vocabulary and verifies each resulting adapter
with the same llama.cpp revision used by Yboard.

Start the dashboard with `docker compose up -d`. Training starts from the
dashboard after import. A restarted or interrupted job can be started again.
If delivery fails after the adapter is verified, choosing **Train and publish**
again with the same drafts retries the upload.
The default CPU limit is four cores with 8 GiB of memory. Set `TUNER_CPUSET`
to keep training off reserved cores. The default training budget is 80 steps
or 600 seconds, followed by evaluation, conversion, verification and upload.
The manual workflow runs when you select **Train and publish**.

After publication, open **AI models → Personal Gemma → Sign in with email** in
Yboard. Enter the PIN Cloudflare emails you. The app downloads the model on
return. Enable **Use Personal Gemma** with the Gemma base installed. The
dashboard also provides a download key for versions that use one.

## Automatic draft sync

In **AI models → Personal Gemma**, sign in with email and turn on **Sync training drafts**.
Yboard queues drafts composed with the keyboard in WhatsApp and the ChatGPT Android app,
including Codex. The daily job sends encrypted drafts over any internet connection. Tap
**Sync drafts now** to start a sync from Personal Gemma settings. Both actions use the private
`TRAINING_INBOX` Workers KV namespace. The phone keeps its queue until Unraid confirms import.
Yboard retries pending receipts between daily uploads and can send the next batch as soon as the
previous one is confirmed.
The server deletes the encrypted batch after import. Unprocessed batches expire after seven days
and receipts expire after 30 days.

The trainer automatically imports batches when `training-private.pem` and `training-import-key`
are present under `TUNER_DATA/secrets`. The private key must be the RSA-3072 key paired with
the public key in the Android build. The import credential must match the Worker secret
`TRAINING_IMPORT_KEY`. The private key stays on Unraid.

Automatic training checks for 50 new distinct training drafts and six reserved drafts per app.
It trains a fresh adapter from the accumulated corpus and samples older and newer drafts when
the pool exceeds the step budget. The exported adapter must improve held-out next-word scores
for at least one app and match or improve the other before it can replace the current model.
Enable **Automatic model updates** in Yboard to fetch newly published adapters daily on Wi-Fi,
including when the device is running on battery.
