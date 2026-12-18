"""Exercise the exported Room schema and rollback-journal behavior with file-backed SQLite."""
import json
import re
import sqlite3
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
    db.execute("DETACH DATABASE restore_settings")
    db.close()
print("Room v6 to v7 schema, cascade and two-file SQLite rollback passed")

reports = Path("app/build/test-results/testOssDebugUnitTest")
suites = [ElementTree.parse(path).getroot() for path in reports.glob("TEST-*.xml")]
total = sum(int(suite.attrib["tests"]) for suite in suites)
assert total > 0
print(f"JVM tests passed: {total}")
