"""Offline cache policy/tunnel guards; no Docker, real endpoint or device."""
import http.client,importlib.util,json,socket,socketserver,threading,unittest
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2]
def load(name,path):
 spec=importlib.util.spec_from_file_location(name,ROOT/path)
 module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module);return module
stage=load('gcache_stage','tools/phase_g/staging.py')
RECOVERY='/api/v1/dataset/recovery'
OLD='24ba7894049c2684775121bd0989be40372f3b49'
PIN='fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb'
CACHE=[('Cache-Control','no-store')]

class CachePolicy(unittest.TestCase):
 def test_all_reported_recovery_statuses_pass_only_with_one_no_store(self):
  for method,status,raw in [('GET',200,b'{"account_id":"G"}'),('HEAD',200,b''),('GET',401,b''),('GET',409,b''),('GET',500,b''),('HEAD',500,b''),('POST',405,b''),('OPTIONS',405,b'')]:
   with self.subTest(method=method,status=status):
    stage.require_api_response(RECOVERY,method,status,CACHE,raw)
    for bad in [[],[('Cache-Control','private')],[('Cache-Control','public, max-age=60')],CACHE+CACHE,[('Cache-Control','no-store, max-age=60')]]:
     with self.assertRaises(RuntimeError):stage.require_api_response(RECOVERY,method,status,bad,raw)
 def test_recovery_body_and_validators_fail_closed(self):
  for method,status,headers,body in [('HEAD',200,CACHE,b'body'),('GET',409,CACHE,b'body'),('GET',304,CACHE,b''),('POST',200,CACHE,b''),('GET',200,CACHE+[('ETag','G')],b'{}'),('GET',401,CACHE+[('Last-Modified','G')],b''),('GET',200,CACHE+[('Set-Cookie','G')],b'{}')]:
   with self.subTest(method=method,status=status):
    with self.assertRaises(RuntimeError):stage.require_api_response(RECOVERY,method,status,headers,body)
 def test_unrelated_api_still_requires_no_store(self):
  stage.require_api_response('/api/v1/favourites','GET',200,CACHE,b'{}')
  with self.assertRaises(RuntimeError):stage.require_api_response('/api/v1/favourites','GET',200,[],b'{}')
 def test_active_pins_agree_and_historical_plan_is_rejected(self):
  for path in ['tools/phase_e/environment.py','tools/phase_g/prepare_image.py','tools/phase_g/physical_runner.py','tools/phase_g/staging.py']:
   self.assertIn("PIN='"+PIN+"'",(ROOT/path).read_text())
  for path in ['tools/phase_g/dependencies.json','tools/phase_g/templates/plan.json']:
   self.assertEqual(json.loads((ROOT/path).read_text())['server_commit'],PIN)
  runner=load('gcache_runner','tools/phase_g/physical_runner.py')
  plan=json.loads((ROOT/'tools/phase_g/templates/plan.json').read_text())
  plan['server_commit']=OLD
  with self.assertRaisesRegex(runner.Blocked,'source_pin_required'):runner.validate_plan(plan)
  self.assertFalse(plan['live_sync_allowed'])
  self.assertFalse(plan['endpoint']['normal_tls_go'])
  self.assertFalse(plan['endpoint']['staging_independently_reviewed'])
  approval=json.loads((ROOT/'tools/phase_g/templates/approval.json').read_text())
  self.assertFalse(approval['independent_acceptance'])
  self.assertFalse(approval['owner_device_endpoint_go'])

class Tunnel(unittest.TestCase):
 def test_rejects_other_destination_and_passes_opaque_loopback_bytes(self):
  class Echo(socketserver.BaseRequestHandler):
   def handle(self):
    self.request.sendall(self.request.recv(1024))
  with socketserver.ThreadingTCPServer(('127.0.0.1',0),Echo) as backend,stage.CacheTunnelServer(('127.0.0.1',0),stage.CacheTunnel) as tunnel:
   tunnel.target_port=backend.server_address[1];tunnel.allowed=0;tunnel.denied=0
   for server in (backend,tunnel):threading.Thread(target=server.serve_forever,daemon=True).start()
   try:
    client=http.client.HTTPConnection('127.0.0.1',tunnel.server_address[1],timeout=3)
    try:
     client.request('CONNECT','outside.invalid:443')
     r=client.getresponse();self.assertEqual((r.status,r.read()),(403,b''))
    finally:client.close()
    self.assertEqual((tunnel.allowed,tunnel.denied),(0,1))
    with socket.create_connection(tunnel.server_address,timeout=3) as sock:
     sock.sendall(f'CONNECT localhost:{tunnel.target_port} HTTP/1.1\r\nHost: localhost:{tunnel.target_port}\r\n\r\n'.encode())
     reply=b''
     while not reply.endswith(b'\r\n\r\n'):
      chunk=sock.recv(1);self.assertTrue(chunk);reply+=chunk
     self.assertIn(b'200 Connection Established',reply)
     payload=b'G_OPAQUE_LOOPBACK_BYTES'
     sock.sendall(payload);received=b''
     while len(received)<len(payload):
      chunk=sock.recv(1024);self.assertTrue(chunk);received+=chunk
     self.assertEqual(payload,received)
    self.assertEqual((tunnel.allowed,tunnel.denied),(1,1))
   finally:
    tunnel.shutdown();backend.shutdown()

if __name__=='__main__':unittest.main()
