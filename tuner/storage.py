"""SQLite access shared by the dashboard and the draft inbox."""

from contextlib import contextmanager
import sqlite3


AUTOMATION_SCHEMA = """
CREATE TABLE IF NOT EXISTS synced_batches (
    id TEXT PRIMARY KEY, digest TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS training_holdout (
    text TEXT PRIMARY KEY, app TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS training_schedule (
    id INTEGER PRIMARY KEY CHECK(id = 1),
    last_count INTEGER NOT NULL, last_attempt REAL NOT NULL
);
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


def training_rows(db):
    return db.execute("""SELECT text, app, MAX(observed) AS observed FROM drafts
                         WHERE text NOT IN (SELECT text FROM training_holdout)
                         GROUP BY text ORDER BY text""").fetchall()
