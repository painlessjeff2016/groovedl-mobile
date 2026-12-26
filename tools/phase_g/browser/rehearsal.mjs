// Actual pinned server UI in a disposable normal-verification browser profile.
// Private fixture CA is confined to this local browser; never copied into Android APKs/devices.
import fs from 'node:fs';
import https from 'node:https';
const cfg=JSON.parse(fs.readFileSync(process.argv[2],'utf8'));
const {firefox,expect}=await import(cfg.playwright);
const result={engine:'Firefox',actual_browser:true,physical:false,normal_tls_verification:true,fixture_ca_scope:'disposable-local-browser-only',cases:{}};
const need=v=>{if(!v)throw Error('G browser regression failed; private details withheld');};
function request(method,path,body=null,headers={}){
 return new Promise((resolve,reject)=>{
  const data=body===null?null:JSON.stringify(body);
  const q=https.request(cfg.origin+path,{method,ca:fs.readFileSync(cfg.ca),headers:{...headers,...(data?{'Content-Type':'application/json','Content-Length':Buffer.byteLength(data)}:{})}},r=>{let text='';r.on('data',b=>text+=b);r.on('end',()=>resolve({status:r.statusCode,headers:r.headers,text}));});
  q.on('error',()=>reject(Error('G local HTTPS transport failed')));q.end(data);
 });
}
async function control(name,value={}){const r=await request('POST','/_g/'+name,value,{'X-G-Pilot-Nonce':cfg.nonce});if(r.status!==200)throw Error('G local control failed: '+name+' HTTP '+r.status);return JSON.parse(r.text);}
async function open(page){
 const first=page.waitForResponse(r=>r.url()===cfg.origin+'/api/v1/me'&&r.request().method()==='GET');
 await page.goto(cfg.origin);const response=await first;await response.finished();
 if(response.status()===200)await expect(page.locator('#dashboard')).toBeVisible();else{need(response.status()===401);await expect(page.locator('#auth')).toBeVisible();}
}
async function login(page,user){
 if(await page.locator('#logout').isVisible())await page.locator('#logout').click();
 await expect(page.locator('#auth')).toBeVisible();await page.locator('#login input[name=username]').fill(user.username);await page.locator('#login input[name=password]').fill(cfg.password);await page.locator('#submit').click();await expect(page.locator('#dashboard')).toBeVisible();await expect(page.locator('#submit')).toBeEnabled();
}
async function favourite(page,title){await page.locator('[data-view=favourites]').click();await page.locator('#favourite-form input[name=title]').fill(title);await page.locator('#favourite-form button[type=submit]').click();await expect(page.locator('#favourite-list')).toContainText(title);}
async function download(page,button){
 try{const pending=page.waitForEvent('download',{timeout:10000});await page.locator(button).click();const d=await pending;return fs.readFileSync(await d.path(),'utf8');}
 catch(error){const notice=await page.locator('#notice').textContent();const auth=await page.locator('#auth-error').textContent();throw Error('Browser export did not download; UI notice: '+notice+'; auth notice: '+auth);}
}
let browser;let contexts=[];
try{
 const options={headless:true,ignoreHTTPSErrors:false,acceptDownloads:true,firefoxUserPrefs:{'network.proxy.type':1,'network.proxy.ssl':'127.0.0.1','network.proxy.ssl_port':cfg.proxy_port,'network.proxy.http':'127.0.0.1','network.proxy.http_port':cfg.proxy_port,'network.proxy.no_proxies_on':'','network.proxy.allow_hijacking_localhost':true,'browser.cache.disk.enable':true,'browser.cache.memory.enable':true,'network.http.use-cache':true}};
 const a=await firefox.launchPersistentContext(cfg.profiles[0],options);const b=await firefox.launchPersistentContext(cfg.profiles[1],options);contexts=[a,b];let external=0;let pageErrors=0;
 for(const context of contexts){
  context.on('request',request=>{if(!request.url().startsWith(cfg.origin+'/'))external++;});
  context.on('page',page=>page.on('pageerror',()=>pageErrors++));
 }
 const page=await a.newPage();const tab=await a.newPage();const other=await b.newPage();
 await open(page);await login(page,cfg.users.A);await favourite(page,'G browser A');
 const positiveBefore=(await control('cache-positive-count')).count;
 for(let i=0;i<2;i++){
  const body=await page.evaluate(async nonce=>{const r=await fetch('/_g/cache-positive',{cache:'default',headers:{'X-G-Pilot-Nonce':nonce}});return r.text();},cfg.nonce);
  need(body==='G_SYNTHETIC_CACHE_CONTROL');
 }
 need((await control('cache-positive-count')).count===positiveBefore+1);
 result.cases.cacheable_control_proves_browser_cache_enabled='PASS';
 const cacheBefore=(await control('recovery-count')).count;
 for(let i=0;i<2;i++){
  const response=await page.evaluate(async account=>{const r=await fetch('/api/v1/dataset/recovery',{cache:'default',headers:{'X-GrooveDL-Web':'1','X-GrooveDL-Account':account}});return {status:r.status,cache:r.headers.get('Cache-Control'),body:await r.text()};},cfg.users.A.user_id);
  need(response.status===200&&response.cache==='no-store'&&JSON.parse(response.body).account_id===cfg.users.A.user_id);
 }
 need((await control('recovery-count')).count===cacheBefore+2);result.cases.actual_default_cache_recovery_roundtrips='PASS';

 await open(other);await login(other,cfg.users.B);await favourite(other,'G browser B');
 await other.locator('[data-view=favourites]').click();await expect(other.locator('#favourite-list')).not.toContainText('G browser A');
 const cookies=await a.cookies();need(cookies.length===1&&cookies[0].httpOnly&&cookies[0].secure&&cookies[0].sameSite==='Strict');
 result.cases.normal_https_secure_httponly_cookie_and_two_user_isolation='PASS';
 // Quarantine projection and actual sanitize confirmation; raw reserved values must never reach DOM/export.
 await page.locator('[data-view=profiles]').click();await expect(page.locator('#profile-list')).toContainText('Quarantined');need(!(await page.locator('body').textContent()).includes('SYNTHETIC_PRIVATE_SENTINEL'));
 page.once('dialog',dialog=>dialog.accept());await page.getByRole('button',{name:'Sanitize current record',exact:true}).click();await expect(page.locator('#notice')).toContainText('sanitized');
 await page.locator('[data-view=backups]').click();const exported=await download(page,'#personal-export');const parsed=JSON.parse(exported);need(parsed.format_version===2&&!exported.includes('SYNTHETIC_PRIVATE_SENTINEL')&&exported.includes('G browser A')&&!exported.includes('G browser B'));
 result.cases.quarantine_sanitize_and_same_account_personal_export_v2='PASS';
 result.active_case='cross_tab_draft_export';
 // Shared-cookie tab switch must not render another user's records or discard the old account's draft.
 await page.locator('[data-view=profiles]').click();await page.locator('#profile-form input[name=name]').fill('G_UNSENT_A');await open(tab);await login(tab,cfg.users.B);
 const switchedBefore=(await control('recovery-count')).count;
 const wrongRecovery=await page.evaluate(async account=>{const r=await fetch('/api/v1/dataset/recovery',{cache:'default',headers:{'X-GrooveDL-Web':'1','X-GrooveDL-Account':account}});return {status:r.status,cache:r.headers.get('Cache-Control'),body:await r.text()};},cfg.users.A.user_id);
 need(wrongRecovery.status===409&&wrongRecovery.cache==='no-store'&&wrongRecovery.body==='');
 need((await control('recovery-count')).count===switchedBefore+1);result.cases.wrong_account_cannot_reuse_cached_recovery='PASS';
 await page.locator('[data-view=favourites]').click();await expect(page.locator('#auth')).toBeVisible();need(!(await page.locator('#favourite-list').textContent()).includes('G browser B'));
 await login(page,cfg.users.A);await expect(page.locator('#draft-recovery')).toBeVisible();const draft=await download(page,'#draft-export');need(draft.includes('G_UNSENT_A')&&!draft.includes('G browser B'));
 result.cases.cross_tab_account_assertion_and_same_account_draft_export='PASS';
 // Real old-A HTTP response is held by the local TLS proxy after backend completion.
 const barrier=await control('hold',{path:'/api/v1/favourites'});
 await page.locator('[data-view=favourites]').click();
 for(let i=0;i<100;i++){if((await control('barrier',{id:barrier.id})).reached)break;await new Promise(r=>setTimeout(r,40));}
 need((await control('barrier',{id:barrier.id})).reached);
 await login(page,cfg.users.B);await control('release',{id:barrier.id});await page.locator('[data-view=favourites]').click();await expect(page.locator('#favourite-list')).toContainText('G browser B');await expect(page.locator('#favourite-list')).not.toContainText('G browser A');
 result.cases.delayed_json_after_login_identity_transition='PASS';
 result.active_case='cookie_bearer_boundaries';
 // Cookie cannot authorize the mobile bearer endpoint without explicit browser assertion.
 const cookie=(await b.cookies()).find(c=>c.name==='groovedl_session');need(cookie);
 const mobile=await request('GET','/api/v1/me',null,{'Cookie':'groovedl_session='+cookie.value});need(mobile.status===401&&mobile.headers['cache-control']==='no-store');
 const duplicate=await request('GET','/api/v1/me',null,{'Authorization':['Bearer '+cfg.users.A.token,'Bearer '+cfg.users.B.token]});need(duplicate.status===401&&duplicate.headers['cache-control']==='no-store');
 const mixed=await request('GET','/api/v1/me',null,{'Authorization':'Bearer '+cfg.users.A.token,'Cookie':'groovedl_session='+cookie.value});need(mixed.status===401);
 result.cases.cookie_bearer_kind_isolation_and_duplicate_mixed_credentials='PASS';
 const otherMe=await other.evaluate(async()=>{const r=await fetch('/api/v1/me',{headers:{'X-GrooveDL-Web':'1'}});return r.json();});
 const revoke=await request('DELETE','/api/v1/devices/'+otherMe.device_id,null,{'Authorization':'Bearer '+cfg.users.B.token});need(revoke.status===200);
 await other.locator('#favourite-refresh').click();await expect(other.locator('#auth')).toBeVisible();
 const current=await page.evaluate(async()=>{const r=await fetch('/api/v1/me',{headers:{'X-GrooveDL-Web':'1'}});return r.json();});await control('expire',{user:cfg.users.B.user_id,device:current.device_id});await page.locator('#favourite-refresh').click();await expect(page.locator('#auth')).toBeVisible();
 result.cases.own_account_revoke_and_browser_expiry='PASS';
 // Actual handler throttling: no injected 429 response or clock bypass.
 for(let i=0;i<6;i++){
  const throttled=await request('POST','/api/v1/login',{username:'G_RETRY_UNKNOWN',password:cfg.password,device:'G local retry probe'});
  need(throttled.status===(i===5?429:401)&&throttled.headers['cache-control']==='no-store');
  if(i===5)need(throttled.headers['retry-after']==='300'&&JSON.parse(throttled.text).error.code==='rate_limited');
 }
 result.cases.actual_https_retry_after_and_authentication_throttle='PASS';
 result.active_case='backup_restore_and_frozen_export';
 // Real pinned online backup and restore, while an authenticated browser retains unsent edits.
 await login(page,cfg.users.A);await page.locator('[data-view=profiles]').click();await page.locator('#profile-form input[name=name]').fill('G_BEFORE_FREEZE');await control('backup');
 await favourite(page,'G_AFTER_BACKUP');await control('revoke-app-a');await control('restore');
 const resurrected=await request('GET','/api/v1/me',null,{'Authorization':'Bearer '+cfg.users.A.token});need(resurrected.status===200);await control('revoke-app-a');
 result.cases.database_restore_session_revocation_rollback_caveat='PASS_OBSERVED_AND_REVOKED_AGAIN';
 await page.locator('#favourite-refresh').click();await expect(page.locator('#notice')).toContainText('reset');await expect(page.locator('#draft-recovery')).toBeVisible();
 await page.locator('[data-view=profiles]').click();await page.locator('#profile-form input[name=name]').fill('G_AFTER_FREEZE');const recovered=await download(page,'#draft-export');need(recovered.includes('G_AFTER_FREEZE')&&recovered.includes('G_BEFORE_FREEZE')&&!recovered.includes('G browser B'));
 result.cases.actual_restore_freeze_and_export_edits_after_freezing='PASS';
 await page.screenshot({path:cfg.report.replace('.json','.png'),mask:[page.locator('#account'),page.locator('#welcome')]});
 need(external===0&&pageErrors===0);result.external_requests=external;result.page_errors=pageErrors;result.status='PASS_LOCAL_BROWSER_ONLY';
}catch(error){result.status='FAIL_OR_BLOCKED';result.error_class=error.constructor.name;let message=error.message;for(const secret of [cfg.origin,cfg.password,cfg.nonce,...Object.values(cfg.users).map(u=>u.token)])message=message.replaceAll(secret,'<redacted>');result.diagnostic=message.slice(0,1500);process.exitCode=1;}
finally{for(const c of contexts)await c.close();if(browser)await browser.close();fs.writeFileSync(cfg.report,JSON.stringify(result,null,2)+'\n');console.log(JSON.stringify({status:result.status,cases:Object.keys(result.cases).length}));}
