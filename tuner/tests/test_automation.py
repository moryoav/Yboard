import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from uuid import uuid4

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from draft_inbox import import_batch
from storage import AUTOMATION_SCHEMA, database, training_rows
from training_quality import APP_NAMES, beats_current
from web import SCHEMA, reserve_automatic, run_job


def seal(private_key, batch_id, drafts):
    key = AESGCM.generate_key(bit_length=256)
    wrapped = private_key.public_key().encrypt(key, padding.OAEP(
        mgf=padding.MGF1(algorithm=hashes.SHA256()), algorithm=hashes.SHA256(), label=None,
    ))
    nonce = bytes(range(12))
    payload = json.dumps({"schemaVersion": 1, "drafts": drafts}).encode()
    return b"YBT1" + wrapped + nonce + AESGCM(key).encrypt(nonce, payload, f"YboardDraftBatch1:{batch_id}".encode())


class AutomationTest(unittest.TestCase):
    def test_retry_preserves_corpus_and_only_trains_after_the_pilot_threshold(self):
        with TemporaryDirectory() as scratch:
            root = Path(scratch)
            path = root / "trainer.sqlite3"
            (root / "runs").mkdir()
            with database(path) as db:
                db.executescript(SCHEMA + AUTOMATION_SCHEMA)
                db.execute("INSERT INTO drafts VALUES ('old', 'older app', 'An earlier draft', 1)")
                db.execute("INSERT INTO training_schedule VALUES (1, 1, 0)")

            self.assertIsNone(reserve_automatic(path, root, 80))
            key = rsa.generate_private_key(public_exponent=65537, key_size=3072)
            batch = str(uuid4())
            drafts = [{"app": app, "text": f"This is a synthetic draft from {name} number {number}"}
                      for app, name in APP_NAMES.items() for number in range(31)]
            sealed = seal(key, batch, drafts)
            digest = hashlib.sha256(sealed).hexdigest()
            with self.assertRaises(InvalidTag):
                import_batch(path, str(uuid4()), digest, sealed, key)
            self.assertEqual(import_batch(path, batch, digest, sealed, key), 62)
            self.assertEqual(import_batch(path, batch, digest, sealed, key), 0)
            with database(path) as db:
                self.assertEqual(len(training_rows(db)), 51)
                self.assertEqual(db.execute("SELECT COUNT(*) FROM training_holdout").fetchone()[0], 12)

            job, drafts = reserve_automatic(path, root, 40)
            self.assertEqual(drafts, 51)
            self.assertIsNone(reserve_automatic(path, root, 40))
            run = root / "runs" / job
            self.assertEqual(len(json.loads((run / "corpus.json").read_text())), 40)
            (run / "personal.gguf").write_bytes(b"candidate")
            (run / "stats.json").write_text(json.dumps({"steps": 40, "training_seconds": 12.0, "base_loss": None}))
            with patch("web.current_adapter", return_value="incumbent"), \
                    patch("web.compare", return_value=(False, "Held-out loss increased")), \
                    patch("web.publish_adapter") as publish:
                run_job(path, root, job, "test-key", 2, 60, 40, drafts)
                publish.assert_not_called()
            with database(path) as db:
                self.assertEqual(db.execute("SELECT status FROM jobs").fetchone()[0], "held")
                self.assertEqual(db.execute("SELECT last_count FROM training_schedule").fetchone()[0], 51)

    def test_quality_gate_checks_both_apps(self):
        whatsapp, chatgpt = APP_NAMES
        current = {whatsapp: 3.5, chatgpt: 4.0}
        self.assertTrue(beats_current(current, {whatsapp: 3.4, chatgpt: 4.0}))
        self.assertFalse(beats_current(current, {whatsapp: 3.0, chatgpt: 4.1}))
        self.assertFalse(beats_current(current, current))
