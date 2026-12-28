#!/usr/bin/env python3
"""Run real HTTPS Android/pinned-Rust tests in a NEW explicitly disposable AVD only."""
from pathlib import Path
import argparse, atexit, ssl, urllib.request, hashlib, json, os, shutil, subprocess, sys, tarfile, tempfile, time
sys.path.insert(0,str(Path(__file__).parent/'phase_e'))
from environment import PIN, Fixture, serve, run, atomic
sys.path.insert(0,str(Path(__file__).parent))
from phase_g.physical_runner import package_names, package_uids
ROOT=Path(__file__).resolve().parents[1]

def main():
    if not __debug__:raise RuntimeError("Optimized Python is not supported for disposable safety checks")
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--server-source',type=Path,required=True);parser.add_argument('--sdk',type=Path,required=True)
    parser.add_argument('--jdk',type=Path,required=True);parser.add_argument('--avdmanager',type=Path,required=True)
    parser.add_argument('--serial',required=True);parser.add_argument('--avd',required=True)
    parser.add_argument('--confirm-fixture-only',action='store_true',required=True)
    parser.add_argument('--skip-build',action='store_true',help='Use already compiled Android APKs; Rust is always pinned/built')
    parser.add_argument('--rust-tests',action='store_true')
    parser.add_argument('--schema-tests',action='store_true')
    parser.add_argument('--pilot-smoke',action='store_true',help='Install/launch the gated .pilot APK only inside this fresh disposable emulator')
    parser.add_argument('--phase-f-method',choices=['settingsComponentDrivesIdentityOwnershipPreviewDispatcherAndProjection','actualConflictsUseServerAndBOwnedKeepLocalLineageSurviveReopen','serverDecisionCrashAndStaleEvidenceRetainOriginals','serverDecisionCannotOverwriteConcurrentBEdit'],help='Explicit development-only single product method; not acceptance evidence')
    parser.add_argument('--phase-f-only',action='store_true',help='Development-only: skip E methods when iterating Phase F; not full acceptance evidence')
    parser.add_argument('--phase-f',action='store_true',help='Exercise actual Phase F UI/manual dispatcher with synthetic fixture access only')
    parser.add_argument('--phase-g-only',action='store_true',help='Development-only G recovery tests; never full acceptance evidence')
    parser.add_argument('--phase-g',action='store_true',help='Include G scoped recovery regressions; never authorizes physical devices')
    parser.add_argument('--regressions',action='store_true',help='Also execute complete A-D native suites')
    args=parser.parse_args()
    assert not args.phase_g_only or args.phase_g and not args.regressions and not args.pilot_smoke,'--phase-g-only requires G without regressions/pilot smoke'
    assert not args.phase_g or args.phase_f and not args.phase_f_only,'--phase-g requires full --phase-f validation'
    assert not args.phase_f_only or args.phase_f,"--phase-f-only requires --phase-f"
    assert not args.phase_f_method or args.phase_f_only,"--phase-f-method requires --phase-f-only"
    assert not args.pilot_smoke or args.phase_f and not args.phase_f_only,"--pilot-smoke requires full --phase-f validation"
    assert args.serial=='emulator-5582' and args.avd=='phase_e_integration','Only the explicitly reserved Phase E fixture target is allowed'
    source=args.server_source.resolve();sdk=args.sdk.resolve();jdk=args.jdk.resolve();adb=sdk/'platform-tools/adb'
    assert run(['git','-C',source,'rev-parse','HEAD']).decode().strip()==PIN
    assert run(['git','-C',source,'status','--porcelain']).strip()==b'','Pinned source must be clean'
    os.umask(0o077)
    root=Path(tempfile.mkdtemp(prefix='phase-e-',dir=ROOT/'.local-build'));print('Private receipts:',root,flush=True)
    manifest={'server_commit':PIN,'android_commit':run(['git','rev-parse','HEAD'],cwd=ROOT).decode().strip(),'tracked_source_dirty':bool(run(['git','status','--porcelain'],cwd=ROOT)),'categories':{},'cleanup':False,'development_only':args.phase_f_only or args.phase_g_only,'development_method':args.phase_f_method}
    private=root/'private';private.mkdir();atexit.register(lambda:shutil.rmtree(private,ignore_errors=True));exported=private/'source';exported.mkdir()
    archive=run(['git','-C',source,'archive',PIN]);archivefile=private/'source.tar';archivefile.write_bytes(archive)
    with tarfile.open(archivefile) as bundle:bundle.extractall(exported,filter='data')
    shutil.copyfile(ROOT/'tools/phase_e/Cargo.lock',exported/'Cargo.lock')
    manifest['dependency_lock_sha256']=hashlib.sha256((exported/'Cargo.lock').read_bytes()).hexdigest()
    env=os.environ|{'JAVA_HOME':str(jdk),'ANDROID_HOME':str(sdk),'ANDROID_SDK_ROOT':str(sdk),'ANDROID_USER_HOME':str(private/'android-user'),'ANDROID_AVD_HOME':str(private/'android-user/avd'),'GRADLE_USER_HOME':str(ROOT/'.local-build/gradle'),'CARGO_TARGET_DIR':str(ROOT/'.local-build/phase-d-cargo-target'),'CARGO_BUILD_JOBS':'2'}
    def command(cmd,name,timeout=1800,input=None):
        with (root/name).open('wb') as log:
            p=subprocess.run([str(x) for x in cmd],cwd=ROOT,env=env,input=input,stdout=log,stderr=subprocess.STDOUT,timeout=timeout)
        assert p.returncode==0,f'Fixture step failed; private receipt: {name}'
    command(['cargo','build','--locked','--offline','--manifest-path',exported/'Cargo.toml'],'rust-build.log')
    if args.rust_tests:
        env['GROOVEDL_CONTRACT_CAPTURE']=str(private/'rust-http.jsonl')
        command(['cargo','test','--locked','--offline','--manifest-path',exported/'Cargo.toml','--','--test-threads=1'],'rust-tests.log')
        import re
        results=re.findall(r'test result: ok\. (\d+) passed', (root/'rust-tests.log').read_text());manifest['categories']['rust_tests']=sum(map(int,results))
    if args.schema_tests:
        shutil.copyfile(ROOT/'tools/phase_e/package-lock.json',exported/'tests/package-lock.json')
        manifest['schema_lock_sha256']=hashlib.sha256((exported/'tests/package-lock.json').read_bytes()).hexdigest()
        with (root/'schema-install.log').open('wb') as log:
            result=subprocess.run(['npm','ci','--offline','--prefix',str(exported/'tests'),'--userconfig','/dev/null','--ignore-scripts','--no-audit','--no-fund'],env=env,stdout=log,stderr=subprocess.STDOUT,timeout=180)
        assert result.returncode==0,'Pinned schema dev dependencies unavailable offline'
        for script in ['validate-contract','browser-drafts','taste-preferences-draft','auth-security-draft']:
            with (root/(script+'.log')).open('wb') as log:result=subprocess.run(['node','tests/'+script+'.mjs'],cwd=exported,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=180)
            assert result.returncode==0,'Pinned schema/reference checks failed'
        manifest['categories']['schema_reference_commands']=4
    binary=Path(env['CARGO_TARGET_DIR'])/'debug/groovedl-server';manifest['binary_sha256']=hashlib.sha256(binary.read_bytes()).hexdigest()
    manifest['rust_toolchain']=run(['rustc','--version']).decode().strip()
    manifest['toolchains']={'python':sys.version.split()[0],'cargo':run(['cargo','--version']).decode().strip(),'java':run([jdk/'bin/java','-version']).decode().strip(),'adb':run([adb,'version']).decode().strip(),'node':run(['node','--version']).decode().strip(),'emulator':(sdk/'emulator/source.properties').read_text().strip(),'system_image':(sdk/'system-images/android-35/default/x86_64/source.properties').read_text().strip()}
    if not args.skip_build:
        command(['./gradlew',':app:assembleDebug',':app:assembleDebugAndroidTest',':server-client:assembleDebugAndroidTest',':app:testDebugUnitTest',':server-client:testDebugUnitTest',':app:lintDebug',':server-client:lintDebug']+([':app:assemblePilot'] if args.pilot_smoke else [])+['--offline','--no-daemon'],'android-build.log')
    command([args.avdmanager.resolve(),'create','avd','-n',args.avd,'-k','system-images;android-35;default;x86_64','--device','pixel_7'],'avd-create.log',input=b'no\n')
    configfile=Path(env['ANDROID_AVD_HOME'])/(args.avd+'.avd')/'config.ini'
    image=sdk/'system-images/android-35/default/x86_64'
    assert image.is_dir() and configfile.is_file()
    # Older standalone avdmanager may write paths relative to its own parent SDK.
    lines=[line for line in configfile.read_text().splitlines() if not line.startswith('image.sysdir.1')]
    configfile.write_text('\n'.join(lines)+'\nimage.sysdir.1 = '+str(image)+'\n')
    import secrets
    # Dedicated CA and hostname-validated leaf; no trust-all or release trust configuration.
    command(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-keyout',private/'ca.key','-out',private/'ca.pem','-days','2','-subj','/CN=GrooveDL Phase E disposable CA','-addext','basicConstraints=critical,CA:TRUE','-addext','keyUsage=critical,keyCertSign,cRLSign','-addext','subjectKeyIdentifier=hash'],'ca.log')
    command(['openssl','req','-newkey','rsa:2048','-nodes','-keyout',private/'leaf.key','-out',private/'leaf.csr','-subj','/CN=localhost'],'leaf.log')
    (private/'ext').write_text('subjectAltName=DNS:localhost\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid,issuer\n')
    command(['openssl','x509','-req','-in',private/'leaf.csr','-CA',private/'ca.pem','-CAkey',private/'ca.key','-CAcreateserial','-out',private/'leaf.pem','-days','2','-extfile',private/'ext'],'sign.log')
    fixture=Fixture(private,binary,[18871,18872]+([18873,18874] if args.phase_f else []));proxies=[];emulator=None
    def device(*parts,check=True):
        p=subprocess.run([str(adb),'-s',args.serial,*map(str,parts)],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=120)
        if check:assert p.returncode==0,'Disposable device command failed'
        return p.stdout
    def instrument(klass,extras,name,timeout=900,held=None):
        cmd=[str(adb),'-s',args.serial,'shell','am','instrument','-w','-e','class','org.groovedl.android.'+klass,'-e','phaseEFixture','confirmed']
        for k,v in extras.items():cmd+=['-e',k,str(v)]
        cmd+=['org.groovedl.android.test/androidx.test.runner.AndroidJUnitRunner']
        log=root/name
        with log.open('wb') as out:
            p=subprocess.Popen(cmd,stdout=out,stderr=subprocess.STDOUT)
            if held:
                deadline=time.monotonic()+timeout
                while True:
                    value=device('shell','run-as','org.groovedl.android','cat','no_backup/phase-e/'+held+'/marker',check=False).decode().strip()
                    if value=='held':break
                    assert p.poll() is None and time.monotonic()<deadline,'Held native fixture failed or timed out'
                    time.sleep(.1)
                seed=json.loads(device('shell','run-as','org.groovedl.android','cat','no_backup/phase-e/'+held+'/state.json'))
                remote=fixture.command('exists',{'resource':'favourites','user':seed['account'],'key':'tido:track:process' if held=='f-process' else 'restart-track','server':2 if held=='f-process' else 0})['exists']
                expected=held in ['remote-commit','ack-before-pull','pending-state','f-process']
                assert remote==expected,'Remote commit boundary differs from held seed'
                manifest.setdefault('process_boundaries',[]).append({'boundary':held,'remote_current_record':remote,'expected':expected})
                device('shell','am','force-stop','org.groovedl.android');p.wait(20)
                manifest['categories']['held_seeds']=manifest['categories'].get('held_seeds',0)+1
                return
            p.wait(timeout)
        text=log.read_text()
        import re
        attempt=re.search(r'Tests run: (\d+),  Failures: (\d+)',text)
        if attempt:manifest.setdefault('failed_native_suites',[]).append({'receipt':name,'tests':int(attempt.group(1)),'failures':int(attempt.group(2))})
        assert p.returncode==0 and 'OK (' in text and 'FAILURES' not in text and 'INSTRUMENTATION_FAILED' not in text,'Native fixture failed; inspect private receipt '+name
        import re
        count=int(re.search(r'OK \((\d+) tests?\)',text).group(1));manifest['categories']['native_method_executions']=manifest['categories'].get('native_method_executions',0)+count
    try:
        fixture.start()
        for i,port in enumerate([18443,18444]+([18445,18446] if args.phase_f else [])):proxies.append(serve(fixture,port,i,private/'leaf.pem',private/'leaf.key'))
        config={'origin':'https://localhost:18443','otherOrigin':'https://localhost:18444','nonce':fixture.nonce,'password':secrets.token_hex(24),'run':root.name,'ca':(private/'ca.pem').read_text(),'adminToken':fixture.runtimes[0].admin['token']}
        if args.phase_f:config.update({'fOrigin':'https://localhost:18445','fOtherOrigin':'https://localhost:18446','fAdminToken':fixture.runtimes[2].admin['token']})
        manifest['fixture_pairs']={'E':[0,1],**({'F':[2,3]} if args.phase_f else {})}
        preflight=urllib.request.Request(config['origin']+'/api/v1/dataset',headers={'X-Phase-E-Client':'host-preflight'})
        with urllib.request.urlopen(preflight,context=ssl.create_default_context(cafile=str(private/'ca.pem')),timeout=10) as response:
            assert response.status==200 and json.load(response)['deployment_id']==fixture.runtimes[0].identity()['deployment']
        fixture.sync_forbidden=[config['password'].encode(),b'LOCAL_ONLY_SENTINEL',b'PROVIDER_E_SENTINEL']
        atomic(private/'config.json',json.dumps(config).encode())
        assert args.serial not in run([adb,'devices']).decode(),'Reserved disposable serial already exists; refusing to reuse it'
        emulatorlog=(root/'emulator.log').open('wb')
        emulator=subprocess.Popen([str(sdk/'emulator/emulator'),'-avd',args.avd,'-port','5582','-no-window','-no-audio','-no-snapshot','-no-boot-anim','-gpu','swiftshader','-cores','2'],env=env,stdout=emulatorlog,stderr=subprocess.STDOUT)
        for _ in range(600):
            assert emulator.poll() is None,'Disposable emulator exited'
            if device('shell','getprop','sys.boot_completed',check=False).decode().strip()=='1':break
            time.sleep(.2)
        else:raise RuntimeError('Fresh AVD boot timeout')
        assert device('shell','getprop','ro.kernel.qemu').decode().strip()=='1'
        assert device('emu','avd','name').decode().splitlines()[0].strip()==args.avd
        manifest['fixture_device']={'sdk':device('shell','getprop','ro.build.version.sdk').decode().strip(),'fingerprint':device('shell','getprop','ro.build.fingerprint').decode().strip(),'fresh_avd':args.avd}
        # Keep only this freshly created fixture awake for real coordinate-tap regressions.
        device('shell','settings','put','system','screen_off_timeout','2147483647')
        device('shell','input','keyevent','KEYCODE_WAKEUP')
        device('shell','wm','dismiss-keyguard')
        for port in [18443,18444]+([18445,18446] if args.phase_f else []):device('reverse',f'tcp:{port}',f'tcp:{port}')
        manifest['apk_sha256']={}
        for apk in ['app/build/outputs/apk/debug/app-debug.apk','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk','server-client/build/outputs/apk/androidTest/debug/server-client-debug-androidTest.apk']:
            manifest['apk_sha256'][apk]=hashlib.sha256((ROOT/apk).read_bytes()).hexdigest()
            assert b'Success' in device('install','-r',ROOT/apk)
        # Fresh install permission prompts must not intercept existing coordinate-tap UI tests.
        device('shell','pm','grant','org.groovedl.android','android.permission.POST_NOTIFICATIONS')
        device('shell','run-as','org.groovedl.android','mkdir','-p','no_backup/phase-e')
        copied=subprocess.run([str(adb),'-s',args.serial,'shell','-T',"run-as org.groovedl.android sh -c 'umask 077; cat > no_backup/phase-e/config.json'"],input=(private/'config.json').read_bytes(),stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=30)
        assert copied.returncode==0,'Private device fixture transfer failed'
        assert not args.phase_f_only or args.phase_f
        if not args.phase_f_only and not args.phase_g_only:instrument('PhaseEIntegrationTest',{},'integration.txt')
        assert not args.phase_f_method or args.phase_f_only
        if args.phase_f and not args.phase_g_only:
            before=manifest['categories'].get('native_method_executions',0)
            instrument('PhaseFProductTest'+('#'+args.phase_f_method if args.phase_f_method else ''),{},'phase-f-product.txt')
            manifest['categories']['phase_f_product_methods']=manifest['categories']['native_method_executions']-before
            if not args.phase_f_method:
                screenshot=subprocess.run([str(adb),'-s',args.serial,'exec-out','run-as','org.groovedl.android','cat','no_backup/phase-e/f-product-ui.png'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=30)
                assert screenshot.returncode==0 and screenshot.stdout.startswith(b'\x89PNG'),'Synthetic product UI evidence missing'
                (root/'phase-f-product-ui.png').write_bytes(screenshot.stdout)
                instrument('PhaseFRestartProbe',{'phaseF':'seed'},'phase-f-process-seed.txt',held='f-process')
                instrument('PhaseFRestartProbe',{'phaseF':'verify'},'phase-f-process-verify.txt')
                manifest['categories']['phase_f_process_verifiers']=1
        if args.phase_g:
            before=manifest['categories'].get('native_method_executions',0)
            instrument('PhaseGRecoveryTest',{},'phase-g-recovery.txt')
            manifest['categories']['phase_g_recovery_methods']=manifest['categories']['native_method_executions']-before
        for mode in ([] if args.phase_f_only or args.phase_g_only else ['before-local-commit','local-commit','wire-claim','remote-commit','ack-before-pull','pending-state','history-reservation']):
            instrument('PhaseEProcessProbe',{'phaseE':'seed','boundary':mode},'process-'+mode+'-seed.txt',held=mode)
            instrument('PhaseEProcessProbe',{'phaseE':'verify','boundary':mode},'process-'+mode+'-verify.txt')
        manifest['categories']['phase_e_process_verifiers']=0 if args.phase_f_only or args.phase_g_only else 7
        if args.schema_tests:
            shutil.copyfile(ROOT/'tools/phase_e/validate-network.mjs',exported/'tests/validate-network-e.mjs')
            with (root/'network-schema.log').open('wb') as log:
                result=subprocess.run(['node','tests/validate-network-e.mjs',str(private/'network.jsonl')],cwd=exported,env=env,stdout=log,stderr=subprocess.STDOUT,timeout=180)
            assert result.returncode==0,'Actual network response schema validation failed'
            manifest['categories']['network_schema_validated']=sum(1 for _ in (private/'network.jsonl').open())
        if args.regressions:
            classes=['PhaseCSourceTest','PhaseBCorrectionsTest','LocalPersistenceTest','LocalLibraryUiTest','DailyMixRepositoryTest','SavedPlaylistsTest','FavouriteArtistsStoreTest','FavouriteArtistsUiTest','LyricsUiTest','NowPlayingLayoutTest','MediaBrowserTest','PlaybackStoreTest','QualityExtrasTest','AppUpdatesArchiveTest','PhaseDSourceTest','ProviderFenceTest','PhaseDUiTest','PhaseDDraftEvidenceTest']
            before=manifest['categories'].get('native_method_executions',0)
            instrument(','.join('org.groovedl.android.'+x for x in classes).removeprefix('org.groovedl.android.'),{},'ad-app.txt')
            manifest['categories']['ad_app_methods']=manifest['categories']['native_method_executions']-before
            command([sys.executable,ROOT/'tools/phase_d_process_probes.py','--adb',adb,'--serial',args.serial,'--avd',args.avd,'--confirm-fixture-only'],'ad-process.txt')
            command([adb,'-s',args.serial,'shell','am','instrument','-w','-e','class',','.join('org.groovedl.server.'+x for x in ['AndroidStorageTest','ResourceStorageTest','PhaseCCorrectionsStorageTest','PhaseDStorageTest','PhaseDCorrectionsStorageTest']),'org.groovedl.server.test/androidx.test.runner.AndroidJUnitRunner'],'ad-foundation.txt')
            foundation=(root/'ad-foundation.txt').read_text();assert 'OK (18 tests)' in foundation and 'FAILURES' not in foundation
            assert '10 successful fresh-process/playback verifications' in (root/'ad-process.txt').read_text()
            manifest['categories']['ad_foundation_methods']=18;manifest['categories']['ad_process_verifiers']=10;manifest['categories']['ad_held_seeds']=6
        if args.pilot_smoke:
            assert args.phase_f and not args.phase_f_only,'Pilot smoke is full isolated acceptance only'
            pilot=ROOT/'app/build/outputs/apk/pilot/app-pilot.apk';assert pilot.is_file()
            manifest['pilot_apk_sha256']=hashlib.sha256(pilot.read_bytes()).hexdigest()
            before=sum(fixture.matrix.values());assert b'Success' in device('install',pilot)
            for _ in range(2):
                device('shell','am','start','-W','-n','org.groovedl.android.pilot/org.groovedl.android.MainActivity')
                time.sleep(3)
                device('shell','am','force-stop','org.groovedl.android.pilot')
            assert sum(fixture.matrix.values())==before,'Gated pilot launch emitted fixture network traffic'
            manifest['categories']['gated_pilot_cold_launches']=2
        if args.phase_g and not args.phase_g_only:
            # This block is reachable only after this runner created/verified its disposable AVD.
            # Never call the physical runner or relax its emulator rejection.
            target='org.groovedl.android.physicalpilot';test=target+'.test'
            apks=[ROOT/'.local-build/phase-g-baseline-artifacts/app-physical-baseline.apk',ROOT/'app/build/outputs/apk/physicalPilot/app-physicalPilot.apk',ROOT/'app/build/outputs/apk/androidTest/physicalPilot/app-physicalPilot-androidTest.apk']
            assert all(p.is_file() for p in apks),'Build/audit the G baseline and separate target/test pair first'
            assert device('shell','pm','path',target,check=False).strip()==b'','Fresh G fixture package already exists'
            def coexistence(mode,name):
                command([adb,'-s',args.serial,'shell','am','instrument','-w','-e','class','org.groovedl.android.PhaseGCoexistenceProbe','-e','phaseEFixture','confirmed','-e','phaseGCoexistence',mode,'org.groovedl.android.test/androidx.test.runner.AndroidJUnitRunner'],name)
                raw=(root/name).read_text();assert 'OK (1 test)' in raw and 'FAILURES' not in raw
                device('shell','am','force-stop','org.groovedl.android')
            coexistence('seed','g-coexistence-seed.txt')
            normal_path=device('shell','pm','path','org.groovedl.android').strip()
            normal_uid=package_uids(device('shell','pm','list','packages','-U','--user','0','org.groovedl.android').decode(),'org.groovedl.android',0)['org.groovedl.android']
            def uid_inventory(stage,expected):
                listed=package_names(device('shell','pm','list','packages','--user','0',target).decode(),target)
                assert listed==expected,'Unexpected installed pilot packages'
                pilots=package_uids(device('shell','pm','list','packages','-U','--user','0',target).decode(),target,0)
                all_uids=package_uids(device('shell','pm','list','packages','-U','--user','0','org.groovedl.android').decode(),'org.groovedl.android',0)
                assert set(pilots)==expected and {p:u for p,u in all_uids.items() if p.startswith(target)}==pilots,'Missing or inconsistent UID evidence'
                known={p:u for p,u in all_uids.items() if p in {'org.groovedl.android',target,test}}
                assert set(known)==expected|{'org.groovedl.android'} and known['org.groovedl.android']==normal_uid
                assert len(set(known.values()))==len(known),'Normal/pilot/test UID collision'
                previous={p:u for row in manifest.get('g_uid_inventory',[]) for p,u in row['uids'].items()}
                assert all(previous.get(p,u)==u for p,u in known.items()),'App UID changed during upgrade'
                manifest.setdefault('g_uid_inventory',[]).append({'stage':stage,'uids':known})
            uid_inventory('before-install',set())
            assert b'Success' in device('install',apks[0]);uid_inventory('after-baseline',{target})
            assert b'Success' in device('install',apks[2]);uid_inventory('after-test',{target,test})
            # Validate the exact multi-user run-as syntax without any credential material.
            transfer=subprocess.run([str(adb),'-s',args.serial,'shell','-T',"run-as "+target+" --user 0 sh -c 'umask 077; mkdir -p no_backup/phase-g; cat > no_backup/phase-g/transfer-probe'"],input=b'G_SYNTHETIC_TRANSFER',stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=30)
            assert transfer.returncode==0 and device('shell','run-as',target,'--user','0','cat','no_backup/phase-g/transfer-probe')==b'G_SYNTHETIC_TRANSFER'
            def gtest(klass,mode,name):
                args2=[adb,'-s',args.serial,'shell','am','instrument','-w','-e','class','org.groovedl.android.'+klass]
                if mode:args2+=['-e','phaseGUpgrade',mode]
                args2+=[test+'/org.groovedl.android.PhaseGTlsBootstrapRunner'];command(args2,name)
                raw=(root/name).read_text();assert 'OK (1 test)' in raw and 'FAILURES' not in raw
            # Dedicated bootstrap runner suppresses only the isolated Application's
            # music/provider/vault initialization; no endpoint or credentials.
            command([adb,'-s',args.serial,'shell','am','instrument','-w','-e','class','org.groovedl.android.PhaseGTlsBootstrapTest#bootstrapStartsWithoutMusicOrCredentialStores','-e','phaseGTlsBootstrap','confirmed',test+'/org.groovedl.android.PhaseGTlsBootstrapRunner'],'g-bootstrap-isolation.txt')
            assert 'OK (1 test)' in (root/'g-bootstrap-isolation.txt').read_text()
            manifest['categories']['g_bootstrap_initialization_checks']=1
            coexistence('verify','g-coexistence-after-install.txt')
            gtest('PhaseGUpgradeTest','seed','g-upgrade-seed.txt')
            device('shell','am','force-stop',target);uid_inventory('before-upgrade',{target,test})
            assert b'Success' in device('install','-r',apks[1]);uid_inventory('after-upgrade',{target,test})
            gtest('PhaseGUpgradeTest','verify','g-upgrade-verify.txt');device('shell','am','force-stop',target)
            gtest('PhaseGUpgradeTest','verify','g-upgrade-reopen.txt');gtest('PhaseGPhysicalGateTest',None,'g-physical-gate.txt')
            coexistence('verify','g-coexistence-after-upgrade.txt')
            assert device('shell','pm','path','org.groovedl.android').strip()==normal_path
            uid_inventory('after-reopen',{target,test})
            manifest['categories']['g_positive_uid_inventory_checks']=len(manifest['g_uid_inventory'])
            manifest['categories']['g_main_session_preservation_checks']=2
            manifest['categories']['g_main_session_fixture_seeds']=1
            manifest['categories']['g_disposable_upgrade_checks']=4
            manifest['categories']['g_disposable_run_as_transfer']=1
            manifest['g_upgrade_artifact_sha256']=[hashlib.sha256(p.read_bytes()).hexdigest() for p in apks]
            manifest['physical_device']='NOT_RUN'
        assert fixture.violations==0 and not fixture.proxy_errors
        manifest['result']='passed'
    finally:
        if emulator is not None:
            device('emu','kill',check=False)
            try:emulator.wait(30)
            except subprocess.TimeoutExpired:emulator.kill();emulator.wait()
        for proxy in proxies:proxy.shutdown();proxy.server_close()
        fixture.close()
        manifest['http_inventory']=[{'server':k[0],'method':k[1],'path':k[2],'status':k[3],'source':k[4],'count':v}for k,v in sorted(fixture.matrix.items())]
        for name in ['rust-http.jsonl','network.jsonl']:
            path=private/name
            if path.exists():manifest[name]={'records':sum(1 for _ in path.open()),'sha256':hashlib.sha256(path.read_bytes()).hexdigest(),'retained':False}
        manifest['credential_domain_violations']=fixture.violations
        manifest['fixture_control_errors']=fixture.control_errors
        manifest['proxy_errors']=fixture.proxy_errors
        # Private keys, passwords, device userdata, DB/WAL/backups and generated credentials are removed.
        shutil.rmtree(private);manifest['cleanup']=True
        (root/'receipt.json').write_text(json.dumps(manifest,indent=2)+'\n')
        print('Receipt:',root/'receipt.json',flush=True)
if __name__=='__main__':main()
