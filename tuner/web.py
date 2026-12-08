"""Private LAN dashboard and one durable training job at a time."""

from datetime import datetime
import hashlib
import hmac
import json
import os
from pathlib import Path
import random
import re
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
from draft_inbox import DraftInbox, sync_forever
from gemma_assets import ASSET_NAMES, BASE_SHA256, sha256_file
from storage import AUTOMATION_SCHEMA, database, training_rows
from training_quality import APP_NAMES, MIN_HOLDOUT, compare


SERVICE = "https://yboard.yoavmor.com/personal-model/v1/"
MAX_ADAPTER_BYTES = 16 * 1024 * 1024
NEW_DRAFTS_TO_TRAIN = 50
SECONDS_PER_DAY = 86_400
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


def current_adapter(key, destination=None):
    client = urllib.request.build_opener(NoRedirect())
    headers = {"Authorization": f"Bearer {key}", "User-Agent": "Yboard-Trainer/1.0"}
    with client.open(urllib.request.Request(SERVICE + "manifest.json", headers=headers), timeout=20) as response:
        manifest = json.loads(response.read(4096))
    if not isinstance(manifest, dict):
        raise ValueError("Invalid published adapter manifest")
    digest, size = manifest.get("sha256", ""), manifest.get("bytes")
    if (manifest.get("schemaVersion"), manifest.get("baseSha256")) != (1, BASE_SHA256) or not (
        isinstance(digest, str) and re.fullmatch(r"[0-9a-f]{64}", digest)
        and type(size) is int and 256 <= size <= MAX_ADAPTER_BYTES
    ):
        raise ValueError("Invalid published adapter manifest")
    if destination is not None:
        with client.open(urllib.request.Request(SERVICE + digest + ".gguf", headers=headers), timeout=30) as response:
            contents = response.read(size + 1)
        if len(contents) != size or hashlib.sha256(contents).hexdigest() != digest:
            raise ValueError("Published adapter failed checksum validation")
        destination.write_bytes(contents)
    return digest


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


def reserve_job(db, directory, rows, sample=None, heldout=None):
    texts = [row["text"] for row in rows]
    data = json.dumps(texts, ensure_ascii=False).encode()
    digest = hashlib.sha256(data).hexdigest()
    prior = db.execute("SELECT * FROM jobs WHERE corpus = ? ORDER BY updated DESC LIMIT 1", (digest,)).fetchone()
    if prior and prior["status"] == "published":
        return None
    job_id = uuid4().hex
    if prior and prior["status"] == "failed":
        prior_run = directory / "runs" / prior["id"]
        if (prior_run / "benchmark.json").exists() == (heldout is not None):
            job_id = prior["id"]
    run = directory / "runs" / job_id
    run.mkdir(exist_ok=True)
    (run / "corpus.json").write_bytes(data if sample is None else json.dumps(sample, ensure_ascii=False).encode())
    if heldout is not None:
        (run / "benchmark.json").write_text(json.dumps(heldout, ensure_ascii=False), encoding="utf-8")
    db.execute("INSERT OR REPLACE INTO jobs VALUES (?, ?, 'running', 'Preparing training', ?)",
               (job_id, digest, time.time()))
    return job_id


def report_auto_result(db_path, job_id, count, status, detail):
    with database(db_path) as db:
        db.execute("UPDATE jobs SET status=?, detail=?, updated=? WHERE id=?", (status, detail, time.time(), job_id))
        db.execute("UPDATE training_schedule SET last_count=? WHERE id=1", (count,))


def run_job(db_path, directory, job_id, key, threads, seconds, steps, automatic_count=None):
    run = directory / "runs" / job_id
    assets = directory / "assets"
    adapter, stats = run / "personal.gguf", run / "stats.json"
    benchmark, baseline = run / "benchmark.json", run / "benchmark-base.gguf"
    stage = "training"
    try:
        if not (adapter.exists() and stats.exists()):
            job_status(db_path, job_id, "running", "Fine-tuning Gemma")
            with (run / "training.log").open("a", encoding="utf-8") as output:
                command = [
                    sys.executable, str(Path(__file__).with_name("training.py")),
                    "--assets", str(assets), "--corpus", str(run / "corpus.json"),
                    "--artifact", str(adapter), "--stats", str(stats),
                    "--threads", str(threads), "--seconds", str(seconds), "--steps", str(steps),
                ]
                if automatic_count is not None:
                    command.append("--external-benchmark")
                subprocess.run(command, stdout=output, stderr=subprocess.STDOUT, check=True, timeout=seconds + 360)
        summary = json.loads(stats.read_text(encoding="utf-8"))
        detail = f"{summary['steps']} steps · {summary['training_seconds']:g} s of training"
        if summary["base_loss"] is not None:
            detail += f" · Held-out loss {summary['base_loss']:g} → {summary['adapted_loss']:g}"
        already_published = False
        if automatic_count is not None:
            stage = "evaluation"
            job_status(db_path, job_id, "running", "Checking held-out next words")
            baseline_digest = current_adapter(key, baseline)
            already_published = baseline_digest == sha256_file(adapter)
            if not already_published:
                improves, result = compare(assets, baseline, adapter, json.loads(benchmark.read_text(encoding="utf-8")))
                if not improves:
                    report_auto_result(db_path, job_id, automatic_count, "held", result)
                    (run / "corpus.json").unlink(missing_ok=True)
                    benchmark.unlink(missing_ok=True)
                    return
                if current_adapter(key) != baseline_digest:
                    raise ValueError("The published model changed during evaluation")
                detail += f" · {result}"
        stage = "upload"
        if not already_published:
            job_status(db_path, job_id, "running", "Publishing and verifying the adapter")
            publish_adapter(adapter, key)
        if automatic_count is None:
            job_status(db_path, job_id, "published", detail)
        else:
            report_auto_result(db_path, job_id, automatic_count, "published", detail)
        (run / "corpus.json").unlink(missing_ok=True)
        benchmark.unlink(missing_ok=True)
    except (OSError, ValueError, subprocess.SubprocessError, KeyError, RuntimeError):
        detail = {
            "training": "Training stopped before an adapter was verified. See the local training log.",
            "evaluation": "The held-out model comparison could not be completed. Automatic training will retry.",
            "upload": "Cloudflare delivery could not be verified. The trainer can retry the upload.",
        }[stage]
        job_status(db_path, job_id, "failed", detail)
    finally:
        baseline.unlink(missing_ok=True)


def sample_training_rows(rows, steps):
    if len(rows) <= steps:
        return [row["text"] for row in rows]
    chronologically = sorted(rows, key=lambda row: row["observed"])
    recent_count = (steps + 1) // 2
    boundary = len(rows) - max(recent_count, len(rows) // 3)
    rng = random.Random(174)
    sampled = rng.sample(chronologically[:boundary], steps - recent_count)
    sampled += rng.sample(chronologically[boundary:], recent_count)
    return [row["text"] for row in sampled]


def reserve_automatic(db_path, directory, steps):
    now = time.time()
    with database(db_path) as db:
        db.execute("BEGIN IMMEDIATE")
        state = db.execute("SELECT last_count, last_attempt FROM training_schedule WHERE id=1").fetchone()
        if now - state["last_attempt"] < SECONDS_PER_DAY or db.execute("SELECT 1 FROM jobs WHERE status='running'").fetchone():
            return None
        rows = training_rows(db)
        if len(rows) - state["last_count"] < NEW_DRAFTS_TO_TRAIN:
            return None
        heldout = [(r["app"], r["text"]) for r in db.execute("SELECT app, text FROM training_holdout ORDER BY app, text")]
        if any(sum(group == app for group, _ in heldout) < MIN_HOLDOUT for app in APP_NAMES):
            return None
        job_id = reserve_job(db, directory, rows, sample_training_rows(rows, steps), heldout)
        db.execute("UPDATE training_schedule SET last_attempt=? WHERE id=1", (now,))
        if job_id is None:
            db.execute("UPDATE training_schedule SET last_count=? WHERE id=1", (len(rows),))
            return None
        return job_id, len(rows)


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
        db.executescript(AUTOMATION_SCHEMA)
        db.execute("INSERT OR IGNORE INTO training_schedule VALUES (1, ?, 0)", (len(training_rows(db)),))
        db.execute("UPDATE jobs SET status = 'failed', detail = 'Restart interrupted the job. Start it again.' WHERE status = 'running'")

    inbox = None
    private_key = directory / "secrets" / "training-private.pem"
    import_key = directory / "secrets" / "training-import-key"
    if private_key.is_file() and import_key.is_file():
        inbox = DraftInbox(db_path, private_key, import_key.read_text(encoding="utf-8").strip(),
                           urllib.request.build_opener(NoRedirect()))

    def assets_ready():
        return all((assets / name).is_file() for name in ASSET_NAMES)

    def maybe_train():
        if assets_ready() and (job := reserve_automatic(db_path, directory, steps)):
            job_id, count = job
            run_job(db_path, directory, job_id, credentials["publish-key"], threads, seconds, steps, count)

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
            count = len(training_rows(db))
            last_count = db.execute("SELECT last_count FROM training_schedule WHERE id=1").fetchone()[0]
            holdout = dict(db.execute("SELECT app, COUNT(*) FROM training_holdout GROUP BY app").fetchall())
        return render_template("trainer.html", records=imports, job=job, count=count, assets=assets_ready(),
                               auto=inbox is not None, new_drafts=max(0, count - last_count),
                               threshold=NEW_DRAFTS_TO_TRAIN, holdout=holdout, apps=APP_NAMES, holdout_min=MIN_HOLDOUT,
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
            rows = training_rows(db)
            if not rows:
                return page(error="Import a typing log with complete drafts first.", status=409)
            job_id = reserve_job(db, directory, rows)
            if job_id is None:
                return page(message="The current drafts were already trained and published.")
        Thread(target=run_job, args=(db_path, directory, job_id, credentials["publish-key"], threads, seconds, steps),
               daemon=True).start()
        return redirect(url_for("index"), code=303)

    if inbox is not None:
        Thread(target=sync_forever, args=(inbox, maybe_train), name="yboard-draft-sync", daemon=True).start()
    return app
