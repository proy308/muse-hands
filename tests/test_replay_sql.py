#!/usr/bin/env python3
"""Regression test for the v0.1.2 replay prune bug.

Android SQLiteDatabase.delete() binds selection args as TEXT. The prune
predicate was `expires_at + 5 < ?`; the arithmetic expression has no column
affinity, and in SQLite any INTEGER sorts before any TEXT, so the comparison
was always true and every replay row was deleted before the exists() check.
Same command UUID was therefore accepted twice on the physical S22.

This test extracts the actual prune predicate from ReplayDb.java and runs it
against a real SQLite database with a TEXT bind, exactly as Android does.
"""
import pathlib
import re
import sqlite3

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCE = (ROOT / "android/src/com/prashantroy/musehands/ReplayDb.java").read_text()

match = re.search(r'db\.delete\("replay","([^"]+)"', SOURCE)
assert match, "prune delete predicate not found in ReplayDb.java"
predicate = match.group(1)
assert "CAST(? AS INTEGER)" in predicate, (
    f"prune predicate must CAST the TEXT bind to INTEGER, got: {predicate}"
)

db = sqlite3.connect(":memory:")
db.execute(
    "CREATE TABLE replay(command_id TEXT PRIMARY KEY, expires_at INTEGER NOT NULL)"
)
db.execute("INSERT INTO replay VALUES (?, ?)", ("abc", 1030))

# Prune at now=1001 with a TEXT bind, as Android delete() does.
# Row expires 1030, skew 5, so it must survive.
cur = db.execute(f"DELETE FROM replay WHERE {predicate}", ("1001",))
assert cur.rowcount == 0, f"unexpired replay row pruned (deleted {cur.rowcount})"
assert db.execute("SELECT count(*) FROM replay").fetchone()[0] == 1
print("PASS unexpired replay row survives TEXT-bound prune")

# Prune at now=1036: 1030 + 5 < 1036, row is genuinely expired.
cur = db.execute(f"DELETE FROM replay WHERE {predicate}", ("1036",))
assert cur.rowcount == 1, f"expired replay row not pruned (deleted {cur.rowcount})"
assert db.execute("SELECT count(*) FROM replay").fetchone()[0] == 0
print("PASS expired replay row pruned after skew")
print("2 replay SQL tests passed")
