"""Recover completed editor snapshots from Yboard typing diagnostics."""

from dataclasses import dataclass
from datetime import datetime
from io import BytesIO
import json


MAX_LOG_MIB = 64
MAX_LOG_BYTES = MAX_LOG_MIB * 1024 * 1024


@dataclass
class Draft:
    key: str
    app: str
    text: str
    observed: float


def utf16_length(value):
    return len(value.encode("utf-16-le", errors="surrogatepass")) // 2


def snapshot(value, cursor=None):
    """Return the whole editor when the start and end are both observable."""
    if not isinstance(value, dict):
        return None
    before, selected, after = value.get("beforeCursor"), value.get("selected") or "", value.get("afterCursor")
    if not all(isinstance(part, str) for part in (before, selected, after)) or utf16_length(after) >= 512:
        return None
    offset = value.get("offset")
    if offset is None and isinstance(cursor, list) and len(cursor) == 2 and all(type(pos) is int for pos in cursor):
        if max(cursor) - min(cursor) == utf16_length(selected):
            offset = min(cursor) - utf16_length(before)
    return before + selected + after if offset == 0 else None


def usable_editor(row):
    # Match the keyboard's personalization exclusions, including explicit private editors.
    field, options = row.get("inputType"), row.get("imeOptions")
    return (type(field) is int and type(options) is int and field & 0xF == 1
            and field & 0xFF0 not in {0x10, 0x20, 0x80, 0x90, 0xD0, 0xE0}
            and options & 0x01000000 == 0)


class Editor:
    def __init__(self, key, app):
        self.key = key
        self.app = app
        self.segment = 0
        self.text = None
        self.edited = False
        self.pending = False

    def finish(self, observed):
        value = self.text.strip() if self.text is not None else ""
        draft = None
        if self.edited and not self.pending and any(char.isalpha() for char in value):
            draft = Draft(f"{self.key}/{self.segment}", self.app, value, observed)
        self.segment += 1
        self.text = None
        self.edited = False
        self.pending = False
        return draft


def extract(source):
    """Return candidates at editor close or composer clear, with stable IDs across exports."""
    lines = BytesIO(source) if isinstance(source, bytes) else source
    editors, drafts = {}, []
    saw_row = False
    for index, raw_line in enumerate(lines):
        try:
            line = raw_line.decode("utf-8-sig" if index == 0 else "utf-8")
        except UnicodeError as error:
            raise ValueError("Choose a Yboard typing log saved as UTF-8.") from error
        if not line.strip():
            continue
        try:
            row = json.loads(line)
            if not isinstance(row, dict) or row.get("schema") != 1 or not isinstance(row.get("event"), str):
                raise ValueError()
            observed = datetime.fromisoformat(row["time"].replace("Z", "+00:00")).timestamp()
        except (ValueError, KeyError, TypeError, AttributeError, OverflowError) as error:
            raise ValueError("The file contains an invalid Yboard typing log entry.") from error
        saw_row = True
        session, identity = row.get("recording"), row.get("editor")
        if not isinstance(session, str) or not isinstance(identity, str):
            continue
        key = (session, identity)
        event = row["event"]
        if event == "editor_started":
            if usable_editor(row) and isinstance(row.get("app"), str):
                editors[key] = Editor(f"{session}/{identity}", row["app"])
            continue
        editor = editors.get(key)
        if editor is None:
            continue
        finished = None
        if event == "editor_edit":
            operations = row.get("operations") or []
            if not isinstance(operations, list) or not all(isinstance(op, dict) for op in operations):
                raise ValueError("The file contains an invalid editor operation.")
            edits = [op for op in operations if op.get("accepted") is not False and op.get("operation") in {
                "commit", "compose", "replace", "delete", "send_key", "send_delete_key", "send_enter",
            }]
            after = snapshot(row.get("after"))
            if edits:
                editor.edited = True
                editor.pending = after is None
                if after is not None:
                    editor.text = after
            if after == "":
                if edits:
                    # A delete from the keyboard cleared this draft.
                    editor.edited = False
                finished = editor.finish(observed)
        elif event == "selection":
            value = snapshot(row.get("editorText"), row.get("to"))
            if value == "":
                finished = editor.finish(observed)
            elif value is not None:
                editor.text = value
                editor.pending = False
        elif event == "editor_finished":
            finished = editor.finish(observed)
            del editors[key]
        if finished is not None:
            drafts.append(finished)
    if not saw_row:
        raise ValueError("Choose a Yboard typing log with recorded events.")
    return drafts
