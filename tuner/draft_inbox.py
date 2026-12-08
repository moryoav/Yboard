"""Import encrypted batches from Cloudflare and acknowledge durable writes."""

from hashlib import sha256
import json
import logging
import re
import time
import urllib.error
import urllib.parse
import urllib.request

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from storage import database
from training_quality import APP_NAMES, MIN_HOLDOUT, WORD


INBOX_URL = "https://yboard.yoavmor.com/draft-sync/v1/"
BATCH_ID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
MAX_BYTES = 128 * 1024
MAX_ITEMS = 100
WRAPPED_KEY_BYTES = 384
HEADER = b"YBT1"


def unpack(private_key, batch_id, envelope):
    key_end = len(HEADER) + WRAPPED_KEY_BYTES
    nonce_end = key_end + 12
    if not envelope.startswith(HEADER) or not nonce_end + 16 < len(envelope) <= MAX_BYTES:
        raise ValueError("Invalid encrypted batch")
    key = private_key.decrypt(envelope[len(HEADER):key_end], padding.OAEP(
        mgf=padding.MGF1(algorithm=hashes.SHA256()), algorithm=hashes.SHA256(), label=None,
    ))
    if len(key) != 32:
        raise ValueError("Invalid batch key")
    clear = AESGCM(key).decrypt(envelope[key_end:nonce_end], envelope[nonce_end:],
                                f"YboardDraftBatch1:{batch_id}".encode("ascii"))
    payload = json.loads(clear)
    if not isinstance(payload, dict) or payload.get("schemaVersion") != 1:
        raise ValueError("Invalid draft batch format")
    drafts = payload.get("drafts")
    if not isinstance(drafts, list) or not 1 <= len(drafts) <= MAX_ITEMS:
        raise ValueError("Invalid draft count")
    result = []
    for draft in drafts:
        if not isinstance(draft, dict):
            raise ValueError("Invalid draft record")
        app, text = draft.get("app"), draft.get("text")
        if not isinstance(app, str) or app not in APP_NAMES or not isinstance(text, str) or not 1 <= len(text) <= 4096:
            raise ValueError("Draft was outside the capture scope")
        text = text.strip()
        if len(WORD.findall(text)) >= 2 and "\x00" not in text:
            result.append((app, text))
    return result


def import_batch(db_path, batch_id, digest, envelope, private_key):
    if not BATCH_ID.fullmatch(batch_id) or sha256(envelope).hexdigest() != digest:
        raise ValueError("Batch checksum validation failed")
    with database(db_path) as db:
        db.execute("BEGIN IMMEDIATE")
        stored = db.execute("SELECT digest FROM synced_batches WHERE id = ?", (batch_id,)).fetchone()
        if stored:
            if stored["digest"] != digest:
                raise ValueError("Batch ID was reused with different bytes")
            return 0

        drafts = unpack(private_key, batch_id, envelope)
        now, added = time.time(), 0
        for app, text in drafts:
            if db.execute("SELECT 1 FROM drafts WHERE text = ? UNION SELECT 1 FROM training_holdout WHERE text = ?",
                          (text, text)).fetchone():
                continue
            heldout = db.execute("SELECT COUNT(*) FROM training_holdout WHERE app = ?", (app,)).fetchone()[0]
            if heldout < MIN_HOLDOUT and len(WORD.findall(text)) >= 5:
                db.execute("INSERT INTO training_holdout VALUES (?, ?)", (text, app))
            else:
                key = sha256(("autodraft\0" + text).encode()).hexdigest()
                db.execute("INSERT INTO drafts VALUES (?, ?, ?, ?)", (key, app, text, now))
            added += 1
        db.execute("INSERT INTO synced_batches VALUES (?, ?)", (batch_id, digest))
        db.execute("INSERT INTO imports VALUES (?, ?, ?, ?)", (batch_id, "Automatic draft sync", added, now))
        return added


class DraftInbox:
    def __init__(self, db_path, key_file, import_key, client):
        self.db_path = db_path
        self.private_key = serialization.load_pem_private_key(key_file.read_bytes(), password=None)
        if not isinstance(self.private_key, rsa.RSAPrivateKey) or self.private_key.key_size != 3072:
            raise ValueError("Use the Unraid RSA-3072 inbox key")
        if not re.fullmatch(r"[A-Za-z0-9_-]{43}", import_key):
            raise ValueError("The inbox import credential is invalid")
        self.client = client
        self.headers = {"Authorization": f"Bearer {import_key}", "User-Agent": "Yboard-Trainer/1.0"}

    def request(self, suffix, method="GET", extra=None):
        return self.client.open(urllib.request.Request(INBOX_URL + suffix, method=method,
                                headers={**self.headers, **(extra or {})}), timeout=20)

    def fetch(self, batch_id):
        if not isinstance(batch_id, str) or not BATCH_ID.fullmatch(batch_id):
            raise ValueError("Invalid batch ID in inbox")
        try:
            with self.request(batch_id) as response:
                body = response.read(MAX_BYTES + 1)
                digest = response.headers.get("X-Yboard-Batch-SHA256")
        except urllib.error.HTTPError as error:
            if error.code == 404:
                return
            raise
        if len(body) > MAX_BYTES:
            raise ValueError("Encrypted batch is too large")
        import_batch(self.db_path, batch_id, digest, body, self.private_key)
        with self.request(batch_id, "DELETE", {"X-Yboard-Batch-SHA256": digest}) as response:
            if response.status != 204:
                raise ValueError("Cloudflare did not acknowledge the import")

    def sync(self):
        cursor = None
        for _ in range(8):
            suffix = "?" + urllib.parse.urlencode({"cursor": cursor}) if cursor else ""
            with self.request(suffix) as response:
                page = json.loads(response.read(8192))
            for batch_id in page["batches"]:
                try:
                    self.fetch(batch_id)
                except (ValueError, InvalidTag):
                    logging.warning("One queued Yboard batch could not be verified")
            cursor = page.get("cursor")
            if not cursor:
                break


def sync_forever(inbox, after_import):
    while True:
        try:
            inbox.sync()
            after_import()
        except (OSError, ValueError, KeyError, TypeError):
            logging.warning("Automatic Yboard sync will retry")
        time.sleep(300)
