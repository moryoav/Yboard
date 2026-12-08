import base64
from io import BytesIO
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from corpus import MAX_LOG_BYTES, extract, utf16_length
from gemma_assets import ASSET_NAMES
from web import create_app, database


def log(*events):
    return "\n".join(json.dumps({
        "schema": 1, "recording": "test", "editor": "compose",
        "time": f"2026-12-08T00:00:{index:02d}Z", **event,
    }) for index, event in enumerate(events)).encode()


def new_editor(**overrides):
    return {"event": "editor_started", "app": "com.whatsapp", "inputType": 1, "imeOptions": 0, **overrides}


def editor_edit(text, offset=0, operation="commit"):
    return {"event": "editor_edit", "after": picture(text, offset), "operations": [{"operation": operation, "accepted": True}]}


def picture(text, offset=0):
    return {"beforeCursor": text, "selected": "", "afterCursor": "", "offset": offset}


CLOSE = {"event": "editor_finished"}


class CorpusTest(unittest.TestCase):
    def test_last_whole_version_uses_selection_when_offsets_are_missing(self):
        intended = "Tomorrow \u05d1\u05d1\u05d5\u05e7\u05e8 \U0001f604"
        cursor = utf16_length(intended)
        recovered = extract(log(new_editor(), editor_edit("Tomorrow later"),
                                editor_edit(intended, offset=None), {
                                    "event": "selection", "editorText": picture(intended, None), "to": [cursor, cursor],
                                }, CLOSE))
        self.assertEqual([row.text for row in recovered], [intended])

    def test_private_partial_and_explicitly_deleted_drafts_are_skipped(self):
        for events in ((new_editor(imeOptions=0x1000000), editor_edit("Private sample")),
                       (new_editor(inputType=0x81), editor_edit("Password sample")),
                       (new_editor(), editor_edit("Earlier text"), editor_edit("Tail only", offset=20)),
                       (new_editor(), editor_edit("Discard me"), editor_edit("", operation="delete"))):
            self.assertEqual(extract(log(*events, CLOSE)), [])

    def test_clear_can_finish_multiple_drafts_in_the_same_composer(self):
        selection = {"event": "selection", "editorText": picture(""), "to": [0, 0]}
        drafts = extract(log(new_editor(), editor_edit("First draft"), selection, editor_edit("Second draft"), CLOSE))
        self.assertEqual([draft.text for draft in drafts], ["First draft", "Second draft"])
        self.assertNotEqual(drafts[0].key, drafts[1].key)


class DashboardTest(unittest.TestCase):
    def test_import_is_deduplicated_and_persists_without_triggering_a_job(self):
        with tempfile.TemporaryDirectory() as sandbox, patch("web.Thread") as worker:
            directory = Path(sandbox)
            credentials = directory / "secrets"
            credentials.mkdir()
            for name, letter in (("dashboard-key", "A"), ("download-key", "B"), ("publish-key", "C")):
                (credentials / name).write_text(letter * 43)
            assets = directory / "assets"
            assets.mkdir()
            for name in ASSET_NAMES:
                (assets / name).touch()
            headers = {"Authorization": "Basic " + base64.b64encode(("owner:" + "A" * 43).encode()).decode()}
            app = create_app(directory)
            client = app.test_client()
            self.assertEqual(client.get("/").status_code, 401)
            form = client.get("/", headers=headers).get_data(as_text=True)
            csrf = form.split('name="csrf" type="hidden" value="', 1)[1].split('"', 1)[0]
            self.assertEqual(client.post("/train", headers=headers).status_code, 403)
            self.assertEqual(client.post("/train", headers=headers, data={"csrf": csrf}).status_code, 409)
            draft_log = log(new_editor(), editor_edit("See you soon"), CLOSE)
            padding = log({"event": "recording_started", "padding": "x" * 65536}) + b"\n"
            content = padding * ((MAX_LOG_BYTES - len(draft_log)) // len(padding)) + draft_log
            for expected in ("Recovered 1 draft", "This log is already imported."):
                result = client.post("/import", headers=headers, data={
                    "csrf": csrf, "log": (BytesIO(content), "fixture.jsonl"),
                })
                self.assertIn(expected, result.get_data(as_text=True))
            worker.assert_not_called()
            reopened = create_app(directory).test_client()
            self.assertIn("1 unique draft ready for training", reopened.get("/", headers=headers).get_data(as_text=True))
            self.assertEqual(reopened.post("/train", headers=headers, data={"csrf": csrf}).status_code, 303)
            worker.return_value.start.assert_called_once()
            with database(directory / "trainer.sqlite3") as db:
                self.assertEqual(db.execute("SELECT COUNT(*) FROM jobs").fetchone()[0], 1)
                self.assertEqual(db.execute("SELECT text FROM drafts").fetchone()[0], "See you soon")


if __name__ == "__main__":
    unittest.main()
