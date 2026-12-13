"""Exercise the production retention predicate and pending-count index on a large in-memory journal."""
from pathlib import Path
import re
import sqlite3
from time import perf_counter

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
size = 200_000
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
base_query = re.search(r'BACKUP_QUERY="(.*?)"', store).group(1)
count_query = re.search(r'"(SELECT COUNT\(\*\) FROM events WHERE session_id=\? AND sequence<=\?)"', store).group(1)
count_plan = db.execute("EXPLAIN QUERY PLAN " + count_query, ("s", size)).fetchall()
assert len(count_plan) == 1 and "USING COVERING INDEX" in count_plan[0][3], count_plan
start = perf_counter()
assert db.execute(count_query, ("s", size)).fetchone()[0] == size
print(f"PASS: 1 indexed count for {size} rows in {(perf_counter()-start)*1000:.2f} ms, {count_plan[0][3]}")
filter_pending = re.search(r'pendingOnly\?["]([^"]+confirmed_at IS NULL[^"]*)"', store).group(1)
suffix = re.search(r'"( AND sequence>\? AND sequence<=\? ORDER BY sequence LIMIT 32)"', store).group(1)
for only_pending in (False, True):
    query = base_query + (filter_pending if only_pending else "") + suffix
    args = ("s", "5") if only_pending else ("s",)
    plan = db.execute("EXPLAIN QUERY PLAN " + query, (*args, 0, size)).fetchall()
    assert len(plan) == 1 and "USING INDEX" in plan[0][3], plan
    if only_pending:
        assert "event_pending" in plan[0][3], plan
    start = perf_counter()
    after = batches = processed = payload_bytes = 0
    step = 101 if only_pending else 1
    while after < size:
        rows = db.execute(query, (*args, after, size)).fetchall()
        payload_bytes += sum(len(row[2]) for row in rows)
        batches += 1
        assert len(rows) <= 32
        for row in rows:
            after += step
            assert row[0] == after
            processed += 1
        if len(rows) < 32:
            break
    assert processed == (pending if only_pending else size)
    print(f"PASS: {processed} backup rows, {batches} indexed local reads, {payload_bytes} synthetic payload bytes, 32 rows max, {(perf_counter()-start)*1000:.2f} ms")
# Extract the actual guard for the one-row encrypted journal update. The
# host simulates ciphertext, while Android tests exercise real encryption.
method = store[store.index("    void recordVerificationFailure("):store.index("    void requireReview(")]
guard = re.search(r'String where="([^"]+)"', method).group(1)
read = "SELECT payload FROM events WHERE " + guard
write = "UPDATE events SET payload=? WHERE " + guard
seq = pending * 101
key = ("s", str(seq), str(seq))
for statement, args in ((read, key), (write, ("with-reason", *key))):
    plan = db.execute("EXPLAIN QUERY PLAN " + statement, args).fetchall()
    assert len(plan) == 1 and re.search(r"SEARCH (?:TABLE )?events USING INDEX", plan[0][3]), plan
start = perf_counter()
assert db.execute(read, key).fetchall() == [("sealed",)]
assert db.execute(write, ("with-reason", *key)).rowcount == 1
elapsed = (perf_counter() - start) * 1000
assert db.execute(read, key).fetchall() == [("with-reason",)]
for wrong in (("other", str(seq), str(seq)), ("s", str(seq), "101"), ("s", "1", "1"),
              ("s", str(101 * 103), str(101 * 103))):
    assert db.execute(write, ("invalid", *wrong)).rowcount == 0
for field in ("response", "response_result"):
    db.execute(f"UPDATE events SET {field}='saved' WHERE event_id=?", (str(seq),))
    assert db.execute(write, ("invalid", *key)).rowcount == 0
    db.execute(f"UPDATE events SET {field}=NULL WHERE event_id=?", (str(seq),))
assert db.execute("SELECT sequence FROM events WHERE payload <> 'sealed'").fetchall() == [(seq,)]
print(f"PASS: {size} synthetic events, indexed refusal read and update {elapsed:.3f} ms, stale/settled rows protected")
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
