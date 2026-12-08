"""Private LAN dashboard and one durable training job at a time."""

from contextlib import contextmanager
from datetime import datetime
import hashlib
import hmac
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
from threading import Thread
import time
import urllib.error
import urllib.request
from uuid import uuid4

from flask import Flask, Response, abort, redirect, render_template, request, url_for
from werkzeug.utils import secure_filename

from corpus import MAX_LOG_BYTES, MAX_LOG_MIB, extract
from gemma_assets import ASSET_NAMES, BASE_SHA256, sha256_file


SERVICE = "https://yboard.yoavmor.com/personal-model/v1/"
MAX_ADAPTER_BYTES = 16 * 1024 * 1024
SCHEMA = """
CREATE TABLE IF NOT EXISTS imports (
    digest TEXT PRIMARY KEY, filename TEXT NOT NULL, drafts INTEGER NOT NULL, added REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS drafts (
    id TEXT PRIMARY KEY, app TEXT NOT NULL, text TEXT NOT NULL, observed REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS jobs (
    id TEXT PRIMARY KEY, corpus TEXT NOT NULL, status TEXT NOT NULL, detail TEXT NOT NULL, updated REAL NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS one_job ON jobs(status) WHERE status = 'running';
"""


@contextmanager
def database(path):
    connection = sqlite3.connect(path, timeout=10)
    connection.row_factory = sqlite3.Row
    try:
        with connection:
            yield connection
    finally:
        connection.close()


def import_log(path, filename, source):
    hasher = hashlib.sha256()
    for chunk in iter(lambda: source.read(1024 * 1024), b""):
        hasher.update(chunk)
    digest = hasher.hexdigest()
    with database(path) as db:
        if db.execute("SELECT 1 FROM imports WHERE digest = ?", (digest,)).fetchone():
            return "This log is already imported."
    source.seek(0)
    drafts = extract(source)
    if not drafts:
        return "No complete drafts were found in this log."
    with database(path) as db:
        added = db.execute("INSERT OR IGNORE INTO imports VALUES (?, ?, ?, ?)",
                           (digest, secure_filename(filename)[:100] or "Typing log", len(drafts), time.time()))
        if not added.rowcount:
            return "This log is already imported."
        db.executemany(
            """INSERT INTO drafts VALUES (?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET
                app=excluded.app, text=excluded.text, observed=excluded.observed WHERE excluded.observed > drafts.observed""",
            [(draft.key, draft.app, draft.text, draft.observed) for draft in drafts],
        )
    noun = "draft" if len(drafts) == 1 else "drafts"
    return f"Recovered {len(drafts)} {noun} from this log."


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def publish_adapter(path, key):
    size = path.stat().st_size
    if not 256 <= size <= MAX_ADAPTER_BYTES:
        raise ValueError("Adapter size is outside the download service limits.")
    digest = sha256_file(path)
    uri = SERVICE + digest + ".gguf"
    headers = {"Authorization": f"Bearer {key}", "User-Agent": "Yboard-Trainer/1.0"}
    client = urllib.request.build_opener(NoRedirect())
    upload = urllib.request.Request(uri, data=path.read_bytes(), method="PUT", headers={
        **headers, "Content-Type": "application/octet-stream",
    })
    with client.open(upload, timeout=60) as response:
        manifest = json.loads(response.read(4096))
    if (manifest.get("schemaVersion"), manifest.get("baseSha256"), manifest.get("sha256"), manifest.get("bytes")) != (
        1, BASE_SHA256, digest, size,
    ):
        raise ValueError("Cloudflare returned an invalid model receipt.")

    # KV edges may briefly serve the previous value.
    for attempt in range(7):
        try:
            with client.open(urllib.request.Request(uri, headers=headers), timeout=20) as response:
                if hashlib.sha256(response.read(MAX_ADAPTER_BYTES + 1)).hexdigest() == digest:
                    return
        except urllib.error.HTTPError as error:
            if error.code != 404:
                raise
        if attempt < 6:
            time.sleep(10)
    raise ValueError("Published bytes are still unavailable from Cloudflare. Retry delivery.")


def job_status(db_path, job_id, status, detail):
    with database(db_path) as db:
        db.execute("UPDATE jobs SET status = ?, detail = ?, updated = ? WHERE id = ?",
                   (status, detail, time.time(), job_id))


def run_job(db_path, directory, job_id, key, threads, seconds, steps):
    run = directory / "runs" / job_id
    assets = directory / "assets"
    adapter, stats = run / "personal.gguf", run / "stats.json"
    stage = "training"
    try:
        if not (adapter.exists() and stats.exists()):
            job_status(db_path, job_id, "running", "Fine-tuning Gemma")
            with (run / "training.log").open("a", encoding="utf-8") as output:
                subprocess.run([
                    sys.executable, str(Path(__file__).with_name("training.py")),
                    "--assets", str(assets), "--corpus", str(run / "corpus.json"),
                    "--artifact", str(adapter), "--stats", str(stats),
                    "--threads", str(threads), "--seconds", str(seconds), "--steps", str(steps),
                ], stdout=output, stderr=subprocess.STDOUT, check=True, timeout=seconds + 360)
        stage = "upload"
        job_status(db_path, job_id, "running", "Publishing and verifying the adapter")
        publish_adapter(adapter, key)
        summary = json.loads(stats.read_text(encoding="utf-8"))
        detail = f"{summary['steps']} steps · {summary['training_seconds']:g} s of training"
        if summary["base_loss"] is not None:
            detail += f" · Held-out loss {summary['base_loss']:g} → {summary['adapted_loss']:g}"
        job_status(db_path, job_id, "published", detail)
        (run / "corpus.json").unlink(missing_ok=True)
    except (OSError, ValueError, subprocess.SubprocessError, KeyError):
        detail = ("Cloudflare delivery could not be verified. Start again with the same drafts to retry the upload."
                  if stage == "upload" else "Training stopped before an adapter was verified. See the local training log.")
        job_status(db_path, job_id, "failed", detail)


def create_app(data_dir=None):
    app = Flask(__name__)
    app.config.update(MAX_CONTENT_LENGTH=MAX_LOG_BYTES + 64 * 1024, MAX_FORM_PARTS=8)
    directory = Path(data_dir or "/data")
    db_path = directory / "trainer.sqlite3"
    assets = directory / "assets"
    credentials = {name: (directory / "secrets" / name).read_text(encoding="utf-8").strip()
                   for name in ("dashboard-key", "download-key", "publish-key")}
    if any(not value.isascii() or len(value) != 43 for value in credentials.values()):
        raise RuntimeError("The trainer needs valid dashboard, download and publish keys")
    csrf = hmac.digest(credentials["dashboard-key"].encode(), b"yboard-form", "sha256").hex()
    threads = int(os.environ.get("TUNER_THREADS", "4"))
    seconds = int(os.environ.get("TUNER_TRAIN_SECONDS", "600"))
    steps = int(os.environ.get("TUNER_MAX_STEPS", "80"))
    (directory / "runs").mkdir(exist_ok=True)
    with database(db_path) as db:
        db.executescript(SCHEMA)
        db.execute("UPDATE jobs SET status = 'failed', detail = 'Restart interrupted the job. Start it again.' WHERE status = 'running'")

    def assets_ready():
        return all((assets / name).is_file() for name in ASSET_NAMES)

    @app.before_request
    def authenticate():
        if request.endpoint == "health":
            return None
        auth = request.authorization
        if auth is None or auth.username != "owner" or not hmac.compare_digest(
            (auth.password or "").encode(), credentials["dashboard-key"].encode()
        ):
            return Response("Enter your Yboard trainer credentials.", 401, {
                "WWW-Authenticate": 'Basic realm="Yboard trainer", charset="UTF-8"',
            })
        if request.method == "POST" and not hmac.compare_digest(request.form.get("csrf", "").encode(), csrf.encode()):
            abort(403)
        return None

    @app.after_request
    def private(response):
        response.headers.update({
            "Cache-Control": "private, no-store",
            "Content-Security-Policy": "default-src 'none'; style-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
            "Referrer-Policy": "no-referrer",
            "X-Content-Type-Options": "nosniff",
        })
        return response

    @app.get("/health")
    def health():
        return {"status": "ready"}

    def page(message=None, error=None, status=200):
        with database(db_path) as db:
            imports = db.execute("SELECT * FROM imports ORDER BY added DESC LIMIT 12").fetchall()
            job = db.execute("SELECT * FROM jobs ORDER BY updated DESC LIMIT 1").fetchone()
            count = db.execute("SELECT COUNT(DISTINCT text) FROM drafts").fetchone()[0]
        return render_template("trainer.html", records=imports, job=job, count=count, assets=assets_ready(),
                               csrf=csrf, download_key=credentials["download-key"], message=message, error=error,
                               minutes=seconds // 60, steps=steps,
                               date=lambda value: datetime.fromtimestamp(value).astimezone().strftime("%d %b %Y, %H:%M")), status

    @app.get("/")
    def index():
        return page()

    @app.errorhandler(413)
    def oversized(_error):
        return page(error=f"Choose a Yboard log of {MAX_LOG_MIB} MiB or less.", status=413)

    @app.post("/import")
    def upload_log():
        file = request.files.get("log")
        if not file or not file.filename:
            return page(error="Choose a Yboard typing log.", status=400)
        if file.stream.seek(0, os.SEEK_END) > MAX_LOG_BYTES:
            return oversized(None)
        file.stream.seek(0)
        try:
            return page(message=import_log(db_path, file.filename, file.stream))
        except (ValueError, UnicodeError) as error:
            return page(error=str(error), status=400)

    @app.post("/train")
    def start():
        if not assets_ready():
            return page(error="Prepare the verified Gemma assets before training.", status=409)
        with database(db_path) as db:
            db.execute("BEGIN IMMEDIATE")
            if db.execute("SELECT 1 FROM jobs WHERE status = 'running'").fetchone():
                return redirect(url_for("index"), code=303)
            texts = [row[0] for row in db.execute("SELECT DISTINCT text FROM drafts ORDER BY text")]
            if not texts:
                return page(error="Import a typing log with complete drafts first.", status=409)
            data = json.dumps(texts, ensure_ascii=False).encode()
            digest = hashlib.sha256(data).hexdigest()
            prior = db.execute("SELECT * FROM jobs WHERE corpus = ? ORDER BY updated DESC LIMIT 1", (digest,)).fetchone()
            if prior and prior["status"] == "published":
                return page(message="The current drafts were already trained and published.")
            job_id = prior["id"] if prior else uuid4().hex
            run = directory / "runs" / job_id
            run.mkdir(exist_ok=True)
            (run / "corpus.json").write_bytes(data)
            db.execute("INSERT OR REPLACE INTO jobs VALUES (?, ?, 'running', 'Preparing training', ?)",
                       (job_id, digest, time.time()))
        Thread(target=run_job, args=(db_path, directory, job_id, credentials["publish-key"], threads, seconds, steps),
               daemon=True).start()
        return redirect(url_for("index"), code=303)

    return app
