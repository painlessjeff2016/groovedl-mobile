#!/usr/bin/env python3
"""Build an accepted-F storage compatibility APK with an explicitly hashed isolation-only overlay."""
import argparse,hashlib,io,json,os,shutil,subprocess,tarfile,tempfile
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2];BASELINE='1b582ad6eff45bf225bc30da16dad768b5fd8652'
def run(args,**kwargs):return subprocess.check_output(list(map(str,args)),**kwargs)
def main():
 p=argparse.ArgumentParser();p.add_argument('--sdk',type=Path,required=True);p.add_argument('--jdk',type=Path,required=True);p.add_argument('--gradle-user-home',type=Path,default=ROOT/'.local-build/gradle');p.add_argument('--inspection-only',action='store_true');a=p.parse_args();os.umask(0o077)
 need=ROOT/'.signing/debug.keystore'
 if not need.is_file() and not a.inspection_only:raise SystemExit('Retained signer missing; do not invent an upgrade key')
 root=Path(tempfile.mkdtemp(prefix='phase-g-baseline-',dir=ROOT/'.local-build'))
 with tarfile.open(fileobj=io.BytesIO(run(['git','-C',ROOT,'archive',BASELINE]))) as t:t.extractall(root,filter='data')
 files=[]
 def edit(name,old,new):
  p=root/name;s=p.read_text();assert old in s;s=s.replace(old,new);p.write_text(s);files.append(name)
 edit('app/build.gradle.kts','    buildTypes {','    buildTypes {\n        create("physicalPilot") { initWith(getByName("debug")); applicationIdSuffix=".physicalpilot"; matchingFallbacks.add("debug") }')
 name='app/src/physicalPilot/res/values/strings.xml';label=root/name;label.parent.mkdir(parents=True);label.write_text('<resources><string name="app_name">GrooveDL SYNTHETIC PILOT · F BASELINE · GATED</string></resources>\n');files.append(name)
 edit('app/src/main/java/org/groovedl/android/AppUpdates.kt','!context.packageName.endsWith(".pilot")','!context.packageName.endsWith(".pilot")&&!context.packageName.endsWith(".physicalpilot")')
 edit('app/src/main/java/org/groovedl/android/UpdateUi.kt','activity.packageName.endsWith(".pilot")','activity.packageName.endsWith(".pilot")||activity.packageName.endsWith(".physicalpilot")')
 edit('app/src/main/java/org/groovedl/android/TidoApi.kt','class TidoApi(val store: SessionStore) {','class TidoApi(val store: SessionStore, private val networkAllowed:Boolean=true) {')
 edit('app/src/main/java/org/groovedl/android/TidoApi.kt','private val client = OkHttpClient.Builder().connectTimeout','private val client = OkHttpClient.Builder().addInterceptor { chain -> if(!networkAllowed)throw UserError("This isolated synthetic pilot forbids provider requests.");chain.proceed(chain.request()) }.connectTimeout')
 edit('app/src/main/java/org/groovedl/android/GrooveApplication.kt','api = TidoApi(account)','api = TidoApi(account,packageName!="org.groovedl.android.physicalpilot")')
 overlay=hashlib.sha256()
 for name in sorted(set(files)):
  raw=(root/name).read_bytes();overlay.update(name.encode());overlay.update(b'\x00');overlay.update(hashlib.sha256(raw).digest())
 key=root/'.signing/debug.keystore'
 if need.is_file():key.parent.mkdir();shutil.copyfile(need,key)
 env=os.environ|{'JAVA_HOME':str(a.jdk.resolve()),'ANDROID_HOME':str(a.sdk.resolve()),'ANDROID_SDK_ROOT':str(a.sdk.resolve()),'GRADLE_USER_HOME':str(a.gradle_user_home.resolve())}
 try:
  with (root/'build.log').open('wb') as log:subprocess.run(['sh','./gradlew',':app:assemblePhysicalPilot','--offline','--no-daemon'],cwd=root,env=env,stdout=log,stderr=subprocess.STDOUT,check=True)
  apk=root/'app/build/outputs/apk/physicalPilot/app-physicalPilot.apk';out=ROOT/'.local-build/phase-g-baseline-artifacts';out.mkdir(exist_ok=True);shutil.copyfile(apk,out/'app-physical-baseline.apk')
  receipt={'baseline_source':BASELINE,'overlay_sha256':overlay.hexdigest(),'overlay_files':sorted(set(files)),'storage_migration_source_unchanged':True,'signing':'retained' if need.is_file() else 'ephemeral-ci-inspection-only','apk_sha256':hashlib.sha256(apk.read_bytes()).hexdigest()}
  (out/'provenance.json').write_text(json.dumps(receipt,indent=2)+'\n');print(json.dumps(receipt))
 finally:
  if key.exists():key.unlink() # Only the private export's copy. Original key remains untouched.
if __name__=='__main__':main()
