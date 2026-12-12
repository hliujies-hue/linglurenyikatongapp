"""Exercise the production retention predicate and pending-count index on a large in-memory journal."""
from pathlib import Path
import re
import sqlite3

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
store = (base / "TerminalStore.java").read_text(encoding="utf-8")
runtime = (base / "TerminalRuntime.java").read_text(encoding="utf-8")
assert "if(clock!=null)store.cleanup(clock.at(SystemClock.elapsedRealtime()));" in runtime
assert "store.cleanup(System.currentTimeMillis())" not in runtime
assert "if(removed<256)" in store

db = sqlite3.connect(":memory:")
for prefix in ("CREATE TABLE sessions", "CREATE TABLE events", "CREATE INDEX event_pending"):
    db.execute(re.search(r'"(' + prefix + r'[^"]+)"', store).group(1))
db.execute("INSERT INTO sessions(id,snapshot,state) VALUES('s','sealed','ACTIVE')")
size = 100_000
db.executemany(
    "INSERT INTO events(session_id,sequence,event_id,payload,confirmed_at,created_at,recovery_lookup)"
    " VALUES('s',?,?,'sealed',?,?,?)",
    ((i, str(i), None if i % 101 == 0 else 2, 99 if i % 7 == 0 else 1, int(i % 103 == 0))
     for i in range(1, size + 1)),
)
pending_sql = re.search(r'"(SELECT COUNT\(\*\) FROM events WHERE session_id=\? AND confirmed_at IS NULL)"', store).group(1)
plan = db.execute("EXPLAIN QUERY PLAN " + pending_sql, ("s",)).fetchall()
assert any("event_pending" in row[3] for row in plan), plan
pending = db.execute(pending_sql, ("s",)).fetchone()[0]
assert pending == size // 101
delete = "DELETE FROM events WHERE " + re.search(r'db\.delete\("events","([^"]+)"', store).group(1)
expected = {i for i in range(1, size + 1) if i == 5 or i % 101 == 0 or i % 7 == 0 or i % 103 == 0}
passes = 0
while True:
    deleted = db.execute(delete, ("5", "5")).rowcount
    assert 0 <= deleted <= 256
    passes += 1
    if deleted < 256:
        break
assert passes > 1
assert {i for i, in db.execute("SELECT sequence FROM events")} == expected
assert db.execute(pending_sql, ("s",)).fetchone()[0] == pending
db.close()
print(f"PASS: {size} synthetic records, {passes} retention batches, all pending / review / lookup / recent records preserved")
