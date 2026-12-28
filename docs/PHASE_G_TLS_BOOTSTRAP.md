# Proposed Phase G credential-free TLS bootstrap (source amendment)

Responds to independent review [8154942661](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-8154942661).
This is a source/contract proposal, not installation or instrumentation approval.
Accepted pins remain Android 005aa6d and server fe5ed58 / contract 0.4.5-draft
until independent amendment acceptance. Provider authentication, playback, local
music storage, Daily Mixes and public/live gates are unchanged.

## Separate stages and approvals

The former schema-2 inactive physical plan is not approved and cannot be reused.
The command-line physical runner now rejects schema 2. Its validator retains
schema-2 support only for existing synthetic model tests, not physical execution.
New private schema-3 plans explicitly say `purpose: tls-bootstrap` or
`purpose: synthetic-pilot`; their different canonical hashes require different
independent exact-plan acceptance and explicit bounded owner GO.

1. Review source and tests at an exact new commit. Rebuild and audit retained-key
   F baseline/isolation overlay, new target and test pair. CI ephemeral APKs are
   inspection-only. Source acceptance does not approve a device or endpoint.
2. Restore ordinary authorized Tailscale connectivity on the actual ADB PC.
   Installing/joining a VPN or changing routes requires explicit owner approval
   for that infrastructure action. No SSH proxy, hosts/DNS override, alternate
   operator, broad CGNAT admission or certificate bypass substitutes for the
   accepted direct origin/node DNS allowlist and normal hostname/CA TLS checks.
3. Review the exact private bootstrap plan and operator receipt, actual phone
   identity/user/fingerprint and normal APK/signer/version/positive UID, all-user
   pilot absence, baseline/test hashes/signer and bounded lifecycle. Keep all
   approval flags off until independent exact-plan acceptance and separate owner
   confirmation. The bootstrap plan intentionally has `normal_tls_go: false`.
4. Only then, a bootstrap approval may allow `install-bootstrap`, `probe-tls`
   and `stop`. No seed, upgrade, credentials, music writes or synchronization.
   `install-bootstrap` refuses either package already present, installs only
   exact baseline/test and checks positive UID evidence after each mutation.
5. A successful app-level probe yields a private immutable receipt. Prepare a
   distinct schema-3 synthetic-pilot plan with that receipt path/hash and
   `normal_tls_go: true`. Independently review and obtain new owner approval.
   Full pilot starts at seed → upgrade → verify-upgrade → run → collect → stop;
   full runner cannot install the baseline. No automatic stage advancement.

## Bootstrap plan contract (private, local; not a server API extension)

Exact top-level fields: schema (3), purpose (`tls-bootstrap`), source_commit,
server_commit, baseline_source, synthetic_only (true), live_sync_allowed (false),
device, endpoint, artifacts, bootstrap_seconds (integer 30–120).
Device retains all accepted physical, cross-user, positive UID and normal-app
identity requirements. Artifacts contains **only baseline and test**, same signer,
fixed package identities; baseline version 13. Endpoint fields are exactly origin,
routing, deployment, generation, image, normal_tls_go (false),
staging_independently_reviewed (true), operator_receipt_path and
operator_receipt_sha256. Exact-node Tailscale routing is mandatory. No account,
password, token, manual scope, credential file or target artifact is admitted.

Approval is separately bound to canonical sorted compact JSON SHA-256, exact
source, review URL, owner confirmation, action allowlist and expiry. The bootstrap
expiry must be within bootstrap_seconds; monotonic and wall expiry are checked.
Repeated commands do not renew the approval. Recheck before every mutation;
failed validation halts subsequent actions, reporting unknown/partial execution
if authorized execution began. No uninstall/clear/reset fallback exists.

The fixed probe configuration contains only origin, routing, expected deployment
and generation, selected user, max_seconds, absolute Android elapsed-time deadline
and plan hash. Read-only `/proc/uptime` establishes that deadline before transfer;
probe startup cannot reset it. Configuration and fixed receipt are the only new
pilot-sandbox files; “music_data_writes: false” excludes those tooling files,
never claims zero filesystem activity. No normal-app storage or provider/server
credential vault is opened, and no music database, seed or UI is opened by probe.
The physical-only audited PhaseGTlsBootstrapRunner suppresses only the pilot
Application.onCreate during bootstrap. It requires the fixed probe class/flag;
all other physical instrumentation delegates to ordinary startup. Normal
distribution instrumentation continues to use AndroidJUnitRunner. A dedicated disposable-emulator
check verifies library/account/playback remain uninitialized and no pilot music
databases exist. Android attaches the isolated Application and platform providers;
no normal-app process or private data is involved.

## App-level TLS probe

`PhaseGTlsBootstrapTest` runs only in the audited physical test package targeting
the separate pilot UID. It does not call the physical UI, local music database,
session manager or credential storage. Shared test-only `PhaseGTlsBootstrap`
uses the same `PhaseGPrivatePolicy.client` as the physical pilot, default Android
trust and hostname verification, exact nonempty DNS answers, no proxy, cookies,
authenticator, redirects or connection-failure retries. Duplicate HTTP follow-up
attempts for either path are blocked before a second transmission of that path.

Exactly two unauthenticated GETs are allowed, dataset then capabilities. No
Authorization/Cookie header or request body. Dataset body and identity headers
must match the reviewed deployment/generation exactly; capabilities must match
0.8.9-alpha.6 / 0.4.5-draft and literal mobile_sync_ready false. Both responses
must be 200 JSON and no-store, each <=1 MiB. Capabilities does not carry dataset
headers in the accepted server, so those headers are required on dataset only.
Wrong identity, empty/mixed/drifted DNS, redirect, untrusted CA, bad hostname,
oversized/malformed body, readiness true or expired window prevents success.
Only the production probe entrypoint supplies the client/default trust; the
internal client/clock seam is used solely by synthetic local TLS JVM tests.

Receipt has fixed fields: schema, PASS, plan hash, default_android_tls true,
requests 2, credentials_sent false, music_data_writes false. Instrumentation
refuses existing receipt/config attempts; it does not overwrite old evidence.
Failure leaves the isolated packages and failed-attempt artifacts in place.
A retry/cleanup strategy requires independent review; do not clear data to retry.
The operator copies only this fixed receipt, verifies exact contents/types,
rechecks device/artifact/endpoint and stores a new private 0600 no-follow,
exclusive-create wrapper with bootstrap plan/digest and completion time. Existing
or symlink output is rejected before phone mutation. Empty failed output remains
failed evidence and never qualifies as a PASS.

A later full plan binds this entire receipt hash. Before every full-runner
mutation, verify receipt integrity, exact accepted source/device/endpoint/node/
image/dataset/operator-receipt and baseline/test pair, and age <=24h (future
timestamps rejected). A changed receipt, identity or source requires new review;
receipt alone never grants approval. Full pilot retains 120-second foreground,
100 requests, two changes/request, 20 attempted changes and fixed synthetic keys
under its separate reviewed plan. Public/live and real-data recovery gates stay off.

## Supervised endpoint lifecycle and current blockers

The private endpoint's existing owned manual socket is acceptable only in a held,
monitored operator SSH session. At window entry validate exact container address,
image/dataset, socket/service text and Tailscale route/node pins; preserve all
unrelated routes/services. Record initial socket state; start only if needed;
restore initial state in a finally path when the supervised window ends. No
linger, boot enablement, global unit/network/trust or production data change.
If session/socket/identity changes, stop further commands immediately. Bootstrap
also rechecks the endpoint after each mutation. Endpoint failure still permits
an explicitly approved scoped stop with artifact/device/UID checks.

Actual operator-PC Tailnet connectivity is still blocked; no VPN setup change
was performed by this amendment. Android TLS remains NOT_RUN, not inferred from
Linux/browser evidence. New source, retained artifacts, exact bootstrap plan and
bounded owner GO all need independent review before physical installation.
No destructive main-phone lock/key/power-loss test; report NOT_RUN. R1–R4 real-data
recovery specification/acceptance remains a distinct workstream and no existing
personal installation or production data is an input to these changes.
# Expiration dispatch correction

Both physical runners bind one exact approval once, derive a fixed monotonic
deadline from its wall expiry (and bootstrap budget), and recheck both clocks
after slow preflight immediately before every mutation. Command waits use the
smaller of 120 seconds and remaining approval budget. Expiry, timeout or failed
post-check halts that runner; an already-started action is unknown/partial, never
claimed cancelled or rolled back. Stop still needs exact owned package identity
and its own explicitly approved action/window; expiry does not authorize cleanup.

Final readback/verification and private receipt serialization/fsync/publication
must also complete within budget. Failed receipts must not be used as PASS proof.
No authorization is silently extended. Regression tests use synthetic clocks and
commands only. See [operator connectivity diagnosis](PHASE_G_OPERATOR_CONNECTIVITY.md)
for the separate, read-only operator-PC blocker and infrastructure approval boundary.

