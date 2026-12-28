"""Synthetic guard models only. These tests never enumerate or modify a phone."""
import copy,importlib.util,json,tempfile,time,unittest
from pathlib import Path
from unittest.mock import patch
ROOT=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('gphysical',ROOT/'tools/phase_g/physical_runner.py');g=importlib.util.module_from_spec(spec);spec.loader.exec_module(g)
def plan():
 return {'schema':2,'source_commit':'a'*40,'server_commit':g.PIN,'baseline_source':g.BASELINE,'synthetic_only':True,'live_sync_allowed':False,
 'manual_scope':{'favourite_keys':['tido:track:G_SYNTHETIC_0','tido:track:G_SYNTHETIC_1'],'accounts':['G_SYNTHETIC_ACCOUNT'],'max_seconds':120},
 'device':{'serial':'G_SYNTHETIC_SERIAL','user':10,'isolation':'dedicated-user','fingerprint_sha256':'b'*64},
 'endpoint':{'routing':{'mode':'rfc1918-ula'},'origin':'https://staging.example.org:9443','deployment':'00000000-0000-4000-8000-000000000010','generation':'00000000-0000-4000-8000-000000000011','image':'sha256:'+'c'*64,'normal_tls_go':True,'staging_independently_reviewed':True,'operator_receipt_sha256':'d'*64},
 'artifacts':{name:{'path':name+'.apk','package':g.TEST if name=='test' else g.TARGET,'sha256':str(i)*64,'version':13,'signer':'f'*64} for i,name in enumerate(['baseline','target','test'],1)}}
def approval(p):return {'schema':1,'source_commit':p['source_commit'],'plan_sha256':g.sha(json.dumps(p,sort_keys=True,separators=(',',':')).encode()),'independent_acceptance':True,'owner_device_endpoint_go':True,'review_url':'https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-123','expires_at':1100,'actions':['upgrade','stop']}
def grant(r,action):
 a=approval(r.plan);a.update(expires_at=int(time.time())+60,actions=[action]);r.bind_approval(a,action,a['plan_sha256'])
class Guards(unittest.TestCase):
 def test_complete_synthetic_plan_is_structurally_valid(self):g.validate_plan(plan())
 def test_dispatch_scope_is_exact_and_time_bounded(self):
  for key,value in [('favourite_keys',['tido:track:any']),('accounts',[]),('max_seconds',True),('max_seconds',601)]:
   p=plan();p['manual_scope'][key]=value
   with self.assertRaises(g.Blocked):g.validate_plan(p)
 def test_normal_or_other_package_never_admitted(self):
  for field in ['baseline','target','test']:
   p=plan();p['artifacts'][field]['package']='org.groovedl.android'
   with self.assertRaises(g.Blocked):g.validate_plan(p)
 def test_selected_user_and_physical_serial_are_required(self):
  for changes in [{'serial':''},{'serial':'emulator-5582'},{'user':0},{'user':True},{'isolation':'current-personal'}]:
   p=plan();p['device'].update(changes)
   with self.assertRaises(g.Blocked):g.validate_plan(p)
 def test_tls_and_independent_staging_go_cannot_be_implied(self):
  for key in ['normal_tls_go','staging_independently_reviewed']:
   p=plan();p['endpoint'][key]=False
   with self.assertRaises(g.Blocked):g.validate_plan(p)
 def test_no_cleartext_untrusted_localhost_or_noncanonical_origin(self):
  for value in ['http://example.org','https://localhost:8443','https://example.test','https://example.org/','https://user@example.org','https://Example.org','https://example.org:443','https://example.org?x=1']:
   with self.assertRaises(g.Blocked):g.canonical_origin(value)
 def test_only_explicit_rfc1918_or_ula_addresses(self):
  for value in ['10.1.2.3','172.16.0.1','192.168.2.1','fd01::1']:self.assertTrue(g.private_address(value))
  for value in ['127.0.0.1','169.254.1.1','8.8.8.8','::1','fe80::1','2001:db8::1']:self.assertFalse(g.private_address(value))
 def test_same_signer_and_unchanged_version_required(self):
  for change in ['signer','version']:
   p=plan();p['artifacts']['target'][change]='e'*64 if change=='signer' else 14
   with self.assertRaises(g.Blocked):g.validate_plan(p)
 def test_approval_is_explicit_exact_action_bounded_and_source_bound(self):
  p=plan();a=approval(p);g.approved(p,a,'upgrade',a['plan_sha256'],now=1000)
  for changes in [{'owner_device_endpoint_go':False},{'independent_acceptance':False},{'source_commit':'b'*40},{'expires_at':999},{'expires_at':1000000},{'actions':['stop']},{'review_url':'https://example.org/not-review'}]:
   bad=a|changes
   with self.assertRaises(g.Blocked):g.approved(p,bad,'upgrade',a['plan_sha256'],now=1000)
  with self.assertRaises(g.Blocked):g.approved(p,a,'upgrade','',now=1000)
 def test_mutated_plan_cannot_reuse_old_approval(self):
  p=plan();a=approval(p);p['device']['serial']='G_OTHER_SYNTHETIC'
  with self.assertRaises(g.Blocked):g.approved(p,a,'upgrade',a['plan_sha256'],now=1000)
 def test_private_plan_refuses_world_readable_and_symlinks(self):
  with tempfile.TemporaryDirectory() as d:
   p=Path(d)/'plan.json';p.write_text('{}');p.chmod(0o644)
   with self.assertRaises(g.Blocked):g.private_json(p)
   p.chmod(0o600);self.assertEqual({},g.private_json(p));link=Path(d)/'link';link.symlink_to(p)
   with self.assertRaises((g.Blocked,OSError)):g.private_json(link)
 def test_each_step_rechecks_device_and_no_command_runs_after_mismatch(self):
  p=plan();r=g.Runner(p,'adb','tools');calls=[];grant(r,'upgrade')
  r.verify=lambda:calls.append('verify');r.operator_receipt=lambda:None;r.device=lambda:calls.append('post-check')
  with patch.object(g,'command',side_effect=lambda *a,**k:calls.append('command') or ''):
   r.step(['install','test.apk']);self.assertEqual(['verify','command','post-check'],calls)
   r.verify=lambda:(_ for _ in ()).throw(g.Blocked('device_identity_changed'))
   with self.assertRaises(g.Blocked):r.step(['install','test.apk'])
   self.assertEqual(['verify','command','post-check'],calls)
 def test_installed_pair_is_revalidated_after_other_preflights(self):
  p=plan();r=g.Runner(p,'adb','tools');r.expected={g.TARGET:{'sha256':'expected'}};r.artifacts=lambda:None;r.device=lambda:None;r.endpoint=lambda:None;r.installed=lambda package:{'sha256':'changed'}
  def command(args,**kwargs):return p['source_commit'] if 'rev-parse' in args else ''
  with patch.object(g,'command',side_effect=command):
   with self.assertRaisesRegex(g.Blocked,'installed_pair_changed'):r.verify()
 def test_stop_checks_identity_but_never_waits_for_unreachable_endpoint(self):
  p=plan();r=g.Runner(p,'adb','tools');r.offline_stop=True;r.artifacts=lambda:None;r.device=lambda:None;r.endpoint=lambda:(_ for _ in ()).throw(AssertionError('Must not contact unavailable endpoint'))
  with patch.object(g,'command',side_effect=lambda args,**kwargs:p['source_commit'] if 'rev-parse' in args else ''):r.verify()
 def test_missing_installed_package_is_detected_without_failing_pm_path(self):
  r=g.Runner(plan(),'adb','tools');calls=[]
  def shell(*args):
   calls.append(args);self.assertEqual(('pm','list','packages'),args[:3]);return ''
  r.shell=shell;self.assertIsNone(r.installed(g.TARGET));self.assertEqual(1,len(calls))
 def test_artifact_manifest_boolean_and_fixture_checks(self):
  import zipfile
  with tempfile.TemporaryDirectory() as d:
   apk=Path(d)/'synthetic.apk'
   with zipfile.ZipFile(apk,'w') as z:z.writestr('classes.dex',b'G_SYNTHETIC_NO_FIXTURE')
   outputs=["package: name='"+g.TARGET+"' versionCode='13'\napplication-label:'SYNTHETIC PILOT'",'android:usesCleartextTraffic(1)=false\nandroid:allowBackup(2)=false\nandroid:authorities(3)="'+g.TARGET+'.updates"\nandroid:authorities(4)="'+g.TARGET+'.androidx-startup"','certificate SHA-256 digest: '+'a'*64]
   with patch.object(g,'command',side_effect=outputs):self.assertEqual(g.TARGET,g.artifact(apk,Path('tools'))['package'])
   with zipfile.ZipFile(apk,'w') as z:z.writestr('classes.dex',b'X-Phase-E-Nonce')
   with patch.object(g,'command',side_effect=outputs):
    with self.assertRaisesRegex(g.Blocked,'fixture_controller'):g.artifact(apk,Path('tools'))
 def test_stopped_project_guard_preserves_ownership_checks(self):
  spec=importlib.util.spec_from_file_location('gstaging',ROOT/'tools/phase_g/staging.py');stage=importlib.util.module_from_spec(spec);spec.loader.exec_module(stage)
  obj=stage.Stage.__new__(stage.Stage);obj.container='G_CONTAINER';obj.project='gdg_synthetic';obj.image_config='sha256:'+'a'*64;obj.network='G_NET';obj.volume='G_VOLUME'
  container={'Config':{'Labels':{'org.groovedl.run':obj.project}},'Image':obj.image_config,'Mounts':[{'Destination':'/data','Type':'volume','Name':obj.volume}],'NetworkSettings':{'Networks':{obj.network:{'IPAddress':''}}},'State':{'Running':False}}
  network={'Internal':True,'Labels':{'org.groovedl.run':obj.project}}
  with patch.object(stage,'run',side_effect=[json.dumps([container]).encode(),json.dumps([network]).encode()]):obj.guard(require_running=False)
  with patch.object(stage,'run',side_effect=[json.dumps([container]).encode(),json.dumps([network]).encode()]):
   with self.assertRaises(RuntimeError):obj.guard()
  container['Mounts'][0]['Name']='UNRELATED_VOLUME'
  with patch.object(stage,'run',return_value=json.dumps([container]).encode()):
   with self.assertRaises(RuntimeError):obj.guard(require_running=False)
 def test_unsupported_action_cannot_be_approved(self):
  p=plan();a=approval(p)
  for action in ['clear','uninstall','reboot','trust-all','arbitrary-class']:
   with self.assertRaises(g.Blocked):g.approved(p,a,action,a['plan_sha256'],now=1000)

