"""Measure allocated SQLite B-tree pages of the ISOLATED synthetic capacity DB.
Use a consistent backup of its own SQLite file; no access to Wrangler's state or accounts.
Works with Windows Python builds that omit the optional dbstat virtual table.
"""
import json, sqlite3, sys, tempfile, struct
from pathlib import Path
base=Path(sys.argv[1]).resolve()
assert base.parent==Path(tempfile.gettempdir()).resolve() and base.name.startswith('cloudtv-library-synthetic-')
for p in base.rglob('*.sqlite'):
    with sqlite3.connect(p.resolve().as_uri()+'?mode=ro',uri=True) as src:
        if not src.execute("SELECT 1 FROM sqlite_master WHERE name='library_entities'").fetchone(): continue
        with tempfile.TemporaryDirectory(prefix='marco-library-pages-') as t:
            copy=Path(t)/'snapshot.sqlite'
            with sqlite3.connect(copy) as c:
                src.backup(c)
                roots=c.execute("SELECT name,rootpage FROM sqlite_master WHERE rootpage>0").fetchall()
            c.close()
            data=copy.read_bytes();size=int.from_bytes(data[16:18],'big');size=65536 if size==1 else size;usable=size-data[20]
            def vint(page,i):
                n=0
                for k in range(9):
                    v=page[i];i+=1
                    if k==8:return (n<<8)|v,i
                    n=(n<<7)|(v&127)
                    if v<128:return n,i
                raise AssertionError
            def measure(root):
                todo=[root];seen=set()
                def pg(n):return memoryview(data)[(n-1)*size:n*size]
                while todo:
                    n=todo.pop()
                    if n in seen:continue
                    seen.add(n);page=pg(n);h=100 if n==1 else 0;tag=page[h];assert tag in (2,5,10,13)
                    interior=tag in (2,5);num=int.from_bytes(page[h+3:h+5],'big')
                    if interior:todo.append(int.from_bytes(page[h+8:h+12],'big'))
                    start=h+(12 if interior else 8)
                    for j in range(num):
                        pos=int.from_bytes(page[start+2*j:start+2*j+2],'big')
                        if interior:todo.append(int.from_bytes(page[pos:pos+4],'big'));pos+=4
                        if tag==5:continue
                        plen,pos=vint(page,pos)
                        if tag==13:_,pos=vint(page,pos)
                        top=(usable-35 if tag==13 else (usable-12)*64//255-23)
                        if plen<=top:continue
                        minimum=(usable-12)*32//255-23;k=minimum+(plen-minimum)%(usable-4);local=k if k<=top else minimum
                        ov=int.from_bytes(page[pos+local:pos+local+4],'big')
                        while ov:
                            assert ov not in seen;seen.add(ov);ov=int.from_bytes(pg(ov)[:4],'big')
                return len(seen)*size
            print(json.dumps({name:measure(n) for name,n in roots if name.startswith(('library_','sqlite_autoindex_library_'))}))
        break
else:raise RuntimeError('synthetic SQLite file missing')
