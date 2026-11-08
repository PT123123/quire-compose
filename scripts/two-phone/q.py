"""Query a pulled quire.db pair (db + wal side by side) for sync-test evidence.

Usage:  py -I q.py <label> <command> [arg]
Commands:
  find <marker>   notes whose body matches, with id/uuid/deleted_at
  count           notes/pages/blocks totals
  peers           parsed sync.peers rows (id, ip:port, last_seen)
  log [n]         newest n rows of sync.log (default 15)
  uuid <marker>   id/uuid/body/deleted_at, one per line
Label selects %TEMP%\\quire-2phone\\<label>\\quire.db (see fetch-db.ps1).
"""
import json
import sqlite3
import sys
import tempfile
import time
from pathlib import Path

label = sys.argv[1]
cmd = sys.argv[2] if len(sys.argv) > 2 else "find"
marker = sys.argv[3] if len(sys.argv) > 3 else ""
db = Path(tempfile.gettempdir()) / "quire-2phone" / label / "quire.db"
con = sqlite3.connect(str(db))

if cmd == "find":
    rows = con.execute(
        "select id, uuid, substr(body,1,90), deleted_at from notes"
        " where body like ? order by created desc",
        (f"%{marker}%",),
    ).fetchall()
    print(f"[{label}] match={len(rows)}")
    for r in rows[:10]:
        print(" ", r)
elif cmd == "count":
    print(label,
          "notes=", con.execute("select count(*) from notes").fetchone()[0],
          "pages=", con.execute("select count(*) from pages").fetchone()[0],
          "blocks=", con.execute("select count(*) from blocks").fetchone()[0])
elif cmd == "peers":
    v = con.execute("select value from settings where key='sync.peers'").fetchone()
    if v:
        for p in json.loads(v[0]):
            ls = time.strftime("%m-%d %H:%M:%S", time.localtime(p["last_seen"])) if p.get("last_seen") else "-"
            print(f'  {p["id"][:34]:34} {p["kind"]:8} {p["ip"]}:{p["port"]} seen={ls} paired={p.get("paired")}')
elif cmd == "log":
    n = int(marker) if marker else 15
    v = con.execute("select value from settings where key='sync.log'").fetchone()
    if v:
        for r in json.loads(v[0])[-n:][::-1]:
            print(" ", r)
elif cmd == "uuid":
    for r in con.execute(
        "select id, uuid, substr(body,1,60), deleted_at from notes where body like ?",
        (f"%{marker}%",),
    ):
        print(r)
else:
    print(__doc__)
