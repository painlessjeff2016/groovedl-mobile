"""Destructive to synthetic fixture processes ONLY; requires an explicitly confirmed disposable AVD."""
from pathlib import Path
import argparse, subprocess, time, tempfile
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--adb',required=True,type=Path)
parser.add_argument('--serial',required=True)
parser.add_argument('--avd',required=True)
parser.add_argument('--confirm-fixture-only',action='store_true',required=True)
args=parser.parse_args()
root=Path(__file__).resolve().parents[1];adb=str(args.adb.resolve());serial=args.serial
if not serial.startswith('emulator-'):parser.error('Only an explicit emulator serial is accepted')
base=root/'.local-build/phase-a-disposable';base.mkdir(parents=True,exist_ok=True)
logs=Path(tempfile.mkdtemp(prefix='phase-d-process-',dir=base))
print('Receipts:',logs,flush=True)
def command(*args,timeout=30,check=True):
 return subprocess.run([adb,'-s',serial,*args],capture_output=True,text=True,timeout=timeout,check=check)
assert command('shell','getprop','ro.kernel.qemu').stdout.strip()=='1','Disposable emulator only'
assert command('emu','avd','name').stdout.splitlines()[0].strip()==args.avd,'Unexpected AVD; refusing process stops'
def instrument(package,klass,extras,log,timeout=90):
 args=['shell','am','instrument','-w','-e','class',klass]
 for key,value in extras.items():args+=['-e',key,value]
 args+=[package+'/androidx.test.runner.AndroidJUnitRunner']
 with (logs/log).open('w') as out:
  result=subprocess.run([adb,'-s',serial,*args],stdout=out,stderr=subprocess.STDOUT,timeout=timeout)
 text=(logs/log).read_text()
 assert result.returncode==0 and 'OK (1 test)' in text,(log,text[-4000:])
def held(package,klass,extras,tag,marker=None,wal=None,timeout=120,extra_wals=(),marker_path="no_backup/phase-d-restart/marker"):
 args=['shell','am','instrument','-w','-e','class',klass]
 for key,value in extras.items():args+=['-e',key,value]
 args+=[package+'/androidx.test.runner.AndroidJUnitRunner']
 path=logs/(tag+'-seed.txt')
 with path.open('w') as out:
  proc=subprocess.Popen([adb,'-s',serial,*args],stdout=out,stderr=subprocess.STDOUT)
  try:
   deadline=time.monotonic()+timeout
   while True:
    if marker is not None:
     result=command('shell','run-as','org.groovedl.android','cat',marker_path,check=False)
     ready=result.returncode==0 and result.stdout.strip()==marker
    else:ready=('phaseB=committed' if tag.endswith('b') else 'phaseC=sent') in path.read_text()
    if ready:break
    assert proc.poll() is None,(tag,path.read_text()[-4000:])
    assert time.monotonic()<deadline,(tag,'seed marker timeout',path.read_text()[-4000:])
    time.sleep(.1)
   target='org.groovedl.android' if package.startswith('org.groovedl.android') else 'org.groovedl.server.test'
   for filename in ([wal] if wal else [])+list(extra_wals):
    assert command('shell','run-as',target,'ls',filename,check=False).returncode==0,(tag,'WAL not open',filename)
   command('shell','am','force-stop',target);proc.wait(timeout=20)
   print(tag,'durable marker observed; fixture process force-stopped',flush=True)
  finally:
   if proc.poll() is None:
    command('shell','am','force-stop','org.groovedl.android' if package.startswith('org.groovedl.android') else 'org.groovedl.server.test',check=False)
    proc.terminate();proc.wait(timeout=20)
# New boundaries share one stable installation/fixture, never clear it between seed and verify.
held('org.groovedl.android.test','org.groovedl.android.PhaseDRestartProbe',{'phaseD':'seed-reservation'},'phase-d-reservation',marker='reservation-committed',wal='no_backup/phase-d-restart/private/local-music-v1.sqlite-wal')
instrument('org.groovedl.android.test','org.groovedl.android.PhaseDRestartProbe',{'phaseD':'verify-reservation'},'phase-d-reservation-verify.txt')
held('org.groovedl.android.test','org.groovedl.android.PhaseDRestartProbe',{'phaseD':'seed-outbox'},'phase-d-outbox',marker='outbox-sending',wal='no_backup/phase-d-restart/private/resource-transport-v1.sqlite-wal',extra_wals=['no_backup/phase-d-restart/private/portable-drafts-v1.sqlite-wal'])
instrument('org.groovedl.android.test','org.groovedl.android.PhaseDRestartProbe',{'phaseD':'verify-outbox'},'phase-d-outbox-verify.txt')
# New correction: recreate the actual provider adapter after an OS process stop.
for state in ['ready','sending']:
 held('org.groovedl.android.test','org.groovedl.android.MappingRestartProbe',{'mappingRestart':'seed-'+state},'phase-d-mapping-'+state,marker=state,marker_path='no_backup/phase-d-mapping-restart/marker',wal='no_backup/phase-d-mapping-restart/private/resource-transport-v1.sqlite-wal')
 instrument('org.groovedl.android.test','org.groovedl.android.MappingRestartProbe',{'mappingRestart':'verify-'+state},'phase-d-mapping-'+state+'-verify.txt')
# Existing accepted B/C probes, with actual process stops at their held durable statuses.
held('org.groovedl.android.test','org.groovedl.android.PhaseBRestartProbe',{'phaseB':'seed','hold':'1'},'phase-d-existing-b',wal='no_backup/phase-b-restart/private/local-music-v1.sqlite-wal')
instrument('org.groovedl.android.test','org.groovedl.android.PhaseBRestartProbe',{'phaseB':'verify'},'phase-d-existing-b-verify.txt')
held('org.groovedl.server.test','org.groovedl.server.ResourceRestartProbe',{'phaseC':'seed','hold':'1'},'phase-d-existing-c',wal='no_backup/phase-c-restart-fixture/resource-transport-v1.sqlite-wal')
instrument('org.groovedl.server.test','org.groovedl.server.ResourceRestartProbe',{'phaseC':'verify'},'phase-d-existing-c-verify.txt')
for stage in ['seed','verify','clear','empty']:
 instrument('org.groovedl.android.test','org.groovedl.android.PlaybackRestartProbe',{'playback_stage':stage},'phase-d-existing-playback-'+stage+'.txt')
 command('shell','am','force-stop','org.groovedl.android')
 print('playback',stage,'passed; process stopped before next stage',flush=True)
print('10 successful fresh-process/playback verifications; 6 held seeds intentionally terminated and excluded',flush=True)
