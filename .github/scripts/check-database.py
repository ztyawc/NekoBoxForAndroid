"""Exercise the exported Room schema and rollback-journal behavior with file-backed SQLite."""
import json
import re
import sqlite3
import sys
import tempfile
from pathlib import Path
from xml.etree import ElementTree


def schema(name, version):
    path = Path("app/schemas") / ("io.nekohasekai.sagernet.database." + name) / f"{version}.json"
    entities = json.loads(path.read_text())["database"]["entities"]
    return {e["tableName"]: e["createSql"].replace("${TABLE_NAME}", e["tableName"]) for e in entities}


old = schema("SagerDatabase", 6)
new = schema("SagerDatabase", 7)
assert all(new[name] == sql for name, sql in old.items())
assert new.keys() - old.keys() == {"subscription_snapshots"}

legacy = sqlite3.connect(":memory:")
for create in schema("SagerDatabase", 1).values():
    legacy.execute(create)
legacy.execute("INSERT INTO proxy_groups VALUES (1, 1, 0, 'legacy', 1, NULL, 0)")
source = Path("app/src/main/java/io/nekohasekai/sagernet/database/SagerDatabase.kt").read_text()
for sql in re.findall(r'db.execSQL\("(ALTER TABLE [^"]+)"\)', source):
    legacy.execute(sql)
assert legacy.execute("SELECT name, isSelector, frontProxy, landingProxy FROM proxy_groups").fetchall() == [
    ("legacy", 0, -1, -1)
]
assert "shadowTLSBean" in {row[1] for row in legacy.execute("PRAGMA table_info(proxy_entities)")}
legacy.close()
print("Legacy group migration retained the existing row with sharing options disabled")

with tempfile.TemporaryDirectory() as folder:
    path = Path(folder)
    settings = sqlite3.connect(path / "configuration.db")
    settings.execute(schema("preference.PublicDatabase", 1)["KeyValuePair"])
    settings.execute("INSERT INTO KeyValuePair VALUES ('previous', 5, X'01')")
    settings.commit()
    settings.close()

    db = sqlite3.connect(path / "sager_net.db")
    db.execute("PRAGMA foreign_keys = ON")
    db.execute("PRAGMA journal_mode = TRUNCATE")
    for create in old.values():
        db.execute(create)
    db.execute("INSERT INTO proxy_groups VALUES (1, 1, 0, 'original', 1, NULL, 0, 0, -1, -1)")
    db.execute(new["subscription_snapshots"])
    db.execute("INSERT INTO subscription_snapshots VALUES (1, 0, X'02', X'03')")
    db.commit()
    db.execute("ATTACH DATABASE ? AS restore_settings", (str(path / "configuration.db"),))
    try:
        with db:
            db.execute("DELETE FROM proxy_groups")
            assert not db.execute("SELECT * FROM subscription_snapshots").fetchall()
            db.execute("DELETE FROM restore_settings.KeyValuePair")
            db.execute("INSERT INTO restore_settings.KeyValuePair VALUES ('duplicate', 5, X'00')")
            db.execute("INSERT INTO restore_settings.KeyValuePair VALUES ('duplicate', 5, X'01')")
    except sqlite3.IntegrityError:
        pass
    else:
        raise AssertionError("expected failed settings write")
    assert db.execute("SELECT name FROM proxy_groups").fetchall() == [("original",)]
    assert db.execute("SELECT payload FROM subscription_snapshots").fetchall() == [(bytes([2]),)]
    assert db.execute("SELECT key FROM restore_settings.KeyValuePair").fetchall() == [("previous",)]

    # Exercise the same statements used for partial restores, including reused node IDs.
    android = Path("app/src/main/java/io/nekohasekai/sagernet")
    restore = (android / "backup/BackupRestore.kt").read_text()
    keep_marks, drop_marks = re.findall(r'"(DELETE FROM restore_settings.KeyValuePair [^"]+)"', restore)
    insert = re.search(r'"(INSERT INTO restore_settings.KeyValuePair [^"]+)"', restore).group(1)
    marks = ("favoriteProfileIds", "recentProfileIds")
    with db:
        for key in marks:
            db.execute(insert, (key, 5, b"1,2"))
        db.execute(keep_marks, marks)
        db.execute(insert, ("nightTheme", 5, b"2"))
    rows = "SELECT key, value FROM restore_settings.KeyValuePair"
    expected = {marks[0]: b"1,2", marks[1]: b"1,2", "nightTheme": b"2"}
    assert dict(db.execute(rows)) == expected
    try:
        with db:
            db.execute("DELETE FROM proxy_groups")
            db.execute(drop_marks, marks)
            db.execute(insert, (marks[0], 5, b"3"))
            db.execute(insert, (marks[0], 5, b"4"))
    except sqlite3.IntegrityError:
        pass
    else:
        raise AssertionError("expected failed favorites write")
    assert dict(db.execute(rows)) == expected
    assert db.execute("SELECT name FROM proxy_groups").fetchall() == [("original",)]
    with db:
        db.execute(drop_marks, marks)
        assert dict(db.execute(rows)) == {"nightTheme": b"2"}
        db.execute(insert, (marks[0], 5, b"3"))
    assert dict(db.execute(rows)) == {marks[0]: b"3", "nightTheme": b"2"}
    print("Settings and profile restores isolated favorites and local history, including rollback")
    db.execute("DETACH DATABASE restore_settings")
    db.close()
print("Room v6 to v7 schema, cascade and two-file SQLite rollback passed")

reports = Path("app/build/test-results") / (sys.argv[1] if len(sys.argv) > 1 else "testOssDebugUnitTest")
suites = [ElementTree.parse(path).getroot() for path in reports.glob("TEST-*.xml")]
total = sum(int(suite.attrib["tests"]) for suite in suites)
assert total > 0 and all(int(s.attrib[k]) == 0 for s in suites for k in ("failures", "errors"))
print(f"JVM tests passed: {total}")
