"""Synthetic fixtures only; original export stays byte-identical and repeated import does not duplicate records."""
import base64,hashlib,json,os,sqlite3,subprocess,sys,tempfile,unittest
from contextlib import closing
from pathlib import Path
TOOL=Path(__file__).resolve().parents[1]/'scripts/migrate_offline.py'
class Migration(unittest.TestCase):
 def test_import_and_replay(self):
  with tempfile.TemporaryDirectory() as td:
   d=Path(td);source=d/'old.sqlite';target=d/'staging.sqlite';approval=d/'approved.json';approval.write_text('[1,2,3]',encoding='utf-8')
   salt=os.urandom(32);h='pbkdf2-sha256$100000$'+salt.hex()+'$'+hashlib.pbkdf2_hmac('sha256',os.urandom(32),salt.hex().encode('ascii'),100000).hex()
   with closing(sqlite3.connect(source)) as db, db:
    db.executescript('CREATE TABLE user(id INTEGER PRIMARY KEY,username,role,is_active,password_hash);CREATE TABLE site(id INTEGER PRIMARY KEY,key,name,type,api,is_active,is_home_search,priority,tags);CREATE TABLE subscription(id INTEGER PRIMARY KEY);')
    db.executemany('INSERT INTO user VALUES(?,?,?,?,?)',[(1,'test_adm','admin','1',h),(2,'test_vip','advanced','0',h),(3,'reset_me','user','1','unrecognized')])
    db.executemany('INSERT INTO site VALUES(?,?,?,?,?,?,?,?,?)',[(1,'fixture','test',1,'https://cms.example.invalid/api','0','0',1,'["样例"]'),(2,'private','private',1,'https://cms.example.invalid/?key=test','1','1',2,'')])
    db.execute('INSERT INTO subscription VALUES(1)')
   digest=hashlib.sha256(source.read_bytes()).hexdigest()
   def run(mode):return json.loads(subprocess.check_output([sys.executable,str(TOOL),mode,str(source),'--batch','synthetic','--approved-users',str(approval),'--target',str(target)]))
   dry=run('dry-run');self.assertFalse(target.exists());self.assertEqual(dry['exceptions']['password_reset_required'],1)
   self.assertEqual(run('import')['verified'],{'user':2,'site':1});self.assertEqual(run('import')['verified'],run('verify')['verified'])
   with closing(sqlite3.connect(target)) as db, db:
    self.assertEqual(db.execute('SELECT count(*) FROM legacy_import').fetchone()[0],3)
    self.assertEqual(db.execute("SELECT enabled FROM users WHERE username='test_vip'").fetchone()[0],0)
    self.assertEqual(db.execute('SELECT enabled FROM lines').fetchone()[0],0)
    self.assertEqual(db.execute('SELECT count(*) FROM line_tags').fetchone()[0],1)
   self.assertEqual(digest,hashlib.sha256(source.read_bytes()).hexdigest())
if __name__=='__main__':unittest.main()
