"""Fixture/helper checks only: these are NOT Rust/Android integration results."""
import hashlib, http.client, http.server, json, os, sqlite3, sys, tempfile, threading, unittest, uuid
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2]
sys.path.insert(0,str(ROOT/'tools/phase_e'))
from environment import Runtime, Fixture, Proxy, Server, PIN, SYNC, atomic

class OfflineRuntime(Runtime):
    def start(self):self.started=True
    def stop(self):self.started=False

class PhaseEEnvironmentTests(unittest.TestCase):
    def test_dependency_lock_and_exact_source_pin(self):
        self.assertEqual(PIN,'24ba7894049c2684775121bd0989be40372f3b49')
        self.assertEqual(hashlib.sha256((ROOT/'tools/phase_e/Cargo.lock').read_bytes()).hexdigest(),'d79d517f05b50f42767532cce0ceca99c3dd795c5c4d4d3b705c19d1f3f9d0e1')
    def test_atomic_files_have_private_permissions_and_exact_bytes(self):
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/'state';atomic(path,b'first');atomic(path,b'second')
            self.assertEqual(path.read_bytes(),b'second');self.assertEqual(path.stat().st_mode&0o777,0o600)
            self.assertFalse(path.with_suffix('.tmp').exists())
    def fixture(self,root):
        r=OfflineRuntime(root/'runtime',Path('unused'),18871)
        with r.connect() as db:
            db.execute('CREATE TABLE _sqlx_migrations(version INTEGER,checksum BLOB,success INTEGER)');db.execute('INSERT INTO _sqlx_migrations VALUES(1,?,1)',(b'pinned',))
            for table in ['favourites','favourite_changes','profiles','profile_changes','library','library_changes','songs','song_changes','media_mappings','media_mapping_changes','listening_events','listening_changes']:
                db.execute(f'CREATE TABLE {table}(value INTEGER)')
            db.execute('INSERT INTO favourites VALUES(9223372036854775807)')
        atomic(r.db.with_suffix('.dataset'),f'{uuid.uuid4()} {uuid.uuid4()}\n'.encode());return r
    def test_backup_restore_rotates_generation_preserves_deployment_and_safety_snapshot(self):
        with tempfile.TemporaryDirectory() as temp:
            r=self.fixture(Path(temp));before=r.identity();r.backup()
            with r.connect() as db:db.execute('INSERT INTO favourites VALUES(123)')
            result=r.restore();self.assertEqual(before['deployment'],result['deployment']);self.assertNotEqual(before['generation'],result['generation'])
            with r.connect() as db:self.assertEqual(db.execute('SELECT value FROM favourites').fetchall(),[(9223372036854775807,)])
            with sqlite3.connect(next(r.root.glob('pre-restore-*.sqlite3'))) as db:self.assertEqual(db.execute('SELECT COUNT(*) FROM favourites').fetchone()[0],2)
            self.assertTrue(r.started)
    def test_migration_mismatch_fails_closed_and_does_not_replace_database(self):
        with tempfile.TemporaryDirectory() as temp:
            r=self.fixture(Path(temp));r.backup();before=r.identity()
            with sqlite3.connect(r.root/'backup.sqlite3') as db:db.execute('UPDATE _sqlx_migrations SET checksum=?',(b'wrong',))
            with self.assertRaises(RuntimeError):r.restore()
            self.assertFalse(r.started);self.assertEqual(before,r.identity())
            with r.connect() as db:self.assertEqual(db.execute('SELECT value FROM favourites').fetchone()[0],9223372036854775807)
    def test_unknown_controls_and_noncredential_domains_do_not_mutate_fixture(self):
        with tempfile.TemporaryDirectory() as temp:
            f=Fixture(Path(temp),Path('unused'),[18871,18872])
            with self.assertRaises(RuntimeError):f.command('arbitrary-sql',{})
            self.assertEqual(f.matrix,{})
    def test_fixture_seeding_rejects_unlisted_table_names_without_mutation(self):
        with tempfile.TemporaryDirectory() as temp:
            r=self.fixture(Path(temp));before=r.digest()
            with self.assertRaises(StopIteration):r.seed('synthetic','favourites;DROP TABLE users','key','track',{})
            self.assertEqual(before,r.digest())

    def test_unit_proxy_forwarding_records_safe_inventory_and_rejects_control_without_nonce(self):
        with tempfile.TemporaryDirectory() as temp:
            f=Fixture(Path(temp),Path('unused'),[18871,18872]);identity={'deployment_id':str(uuid.uuid4()),'generation':str(uuid.uuid4())}
            atomic(f.runtimes[0].db.with_suffix('.dataset'),(identity['deployment_id']+' '+identity['generation']+'\n').encode())
            class Backend(http.server.BaseHTTPRequestHandler):
                def log_message(self,*args):pass
                def do_GET(self):
                    data=json.dumps(identity).encode();self.send_response(200);self.send_header('Content-Type','application/json');self.send_header('Cache-Control','no-store');self.send_header('X-Card','one');self.send_header('X-Card','two');self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data)
            backend=http.server.ThreadingHTTPServer(('127.0.0.1',0),Backend);f.runtimes[0].port=backend.server_port
            frontend=Server(('127.0.0.1',0),Proxy);frontend.fixture=f;frontend.runtime_index=0
            for server in [backend,frontend]:threading.Thread(target=server.serve_forever,daemon=True).start()
            try:
                client=http.client.HTTPConnection('127.0.0.1',frontend.server_port)
                client.request('GET','/api/v1/dataset');response=client.getresponse();self.assertEqual(response.status,200);self.assertEqual(response.headers.get_all('X-Card'),['one','two']);self.assertEqual(json.loads(response.read()),identity);client.close()
                client=http.client.HTTPConnection('127.0.0.1',frontend.server_port);client.request('POST','/_phase_e/identity',b'{}');response=client.getresponse();self.assertEqual(response.status,403);response.read();client.close()
                self.assertEqual(f.matrix[(0,'GET','/api/v1/dataset',200,'rust')],1)
                self.assertFalse(f.proxy_errors);self.assertTrue((Path(temp)/'network.jsonl').exists())
            finally:
                for server in [frontend,backend]:server.shutdown();server.server_close()

    def test_pre_request_hold_releases_and_forwards_exactly_once(self):
        with tempfile.TemporaryDirectory() as temp:
            f=Fixture(Path(temp),Path('unused'),[18871,18872]);calls=[];result=[]
            atomic(f.runtimes[0].db.with_suffix('.dataset'),f'{uuid.uuid4()} {uuid.uuid4()}\n'.encode())
            class Backend(http.server.BaseHTTPRequestHandler):
                def log_message(self,*args):pass
                def do_GET(self):
                    calls.append(self.path);self.send_response(200);self.send_header('Content-Type','application/json');self.send_header('Content-Length','2');self.end_headers();self.wfile.write(b'{}')
            backend=http.server.ThreadingHTTPServer(('127.0.0.1',0),Backend);f.runtimes[0].port=backend.server_port
            frontend=Server(('127.0.0.1',0),Proxy);frontend.fixture=f;frontend.runtime_index=0
            for server in [backend,frontend]:threading.Thread(target=server.serve_forever,daemon=True).start()
            hold=f.command('fault',{'path':'/api/v1/dataset','action':'hold','before':True})['id']
            def exchange():
                client=http.client.HTTPConnection('127.0.0.1',frontend.server_port,timeout=5)
                try:client.request('GET','/api/v1/dataset');response=client.getresponse();result.append((response.status,response.read()))
                except Exception as e:result.append(type(e).__name__)
                finally:client.close()
            worker=threading.Thread(target=exchange);worker.start()
            try:
                import time
                end=time.monotonic()+5
                while not f.command('barrier',{'id':hold})['reached'] and time.monotonic()<end:time.sleep(.01)
                self.assertTrue(f.command('barrier',{'id':hold})['reached']);self.assertEqual(calls,[])
                f.command('release',{'id':hold});worker.join(5)
                self.assertFalse(worker.is_alive());self.assertEqual(result,[(200,b'{}')]);self.assertEqual(calls,['/api/v1/dataset']);self.assertFalse(f.proxy_errors)
                self.assertEqual(f.matrix[(0,'GET','/api/v1/dataset',200,'rust')],1)
            finally:
                f.command('release',{'id':hold});worker.join(5)
                for server in [frontend,backend]:server.shutdown();server.server_close()
