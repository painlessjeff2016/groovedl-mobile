# 0.9.0 Phase A: independent server foundation

This document records the accepted Phase A baseline. For the subsequent local-only
application dependency and persistence changes, see [Phase B](LOCAL_PERSISTENCE_PHASE_B.md).

Review baseline: Android `2ff5863c8c54e496072a6d4fb8547e51264722cd`.
Server runtime: `24ba7894049c2684775121bd0989be40372f3b49`.
Contract: `0.4.5-draft`. Scope follows
[`f9430c8` handoff](https://github.com/painlessjeff2016/GrooveDL-Server/blob/f9430c8/docs/ANDROID_INTEGRATION_0.9.0.md).

## Existing architecture and storage audit

`GrooveApplication` constructs the provider `SessionStore`, `TidoApi`, library,
playback and Daily Mix components. Provider credentials use `private_account`
SharedPreferences and the existing `groovedl.account.v1` key. Neither is used by
this module. Existing provider HTTP/media clients, Google/Eclipse login, streaming,
queue, history qualification and UI remain unchanged. The app manifest already
disables backup and cleartext traffic; this work adds no network exception.

The local stores are currently installation-owned, not server-account-owned:

| Boundary | Existing behaviour | Later migration requirement |
| --- | --- | --- |
| `LibraryStore.save` | Writes at most 500 rows | Transactional storage without silent truncation; retain original data and ownership review |
| `LibraryStore` history | Reads at most 1,000 events | Stable immutable event IDs, provenance and a durable outbox; no fabricated duration or qualification |
| `SavedPlaylists` | 100 playlists, 500 occurrences and 2 MiB limits | Preserve order, duplicate occurrences and IDs; large/offline/crash-safe migration |
| `DailyMixRepository` / `DailyMixEngine` | Local snapshots, favourites and name-based scoring | Keep local scoring independent of portable named taste profiles |
| Catalogue `Row` identities | Provider-dependent catalogue IDs | Explicit canonical mapping; imported YouTube IDs must never be guessed into Tido IDs |
| Playback/updater/settings stores | Local device behaviour | Keep queue, output, provider auth and updater settings local |

No local record is assigned to a remote account. No existing storage file is
opened by this foundation. Phase B migrations and resource adapters are absent.

## Architecture

The separate Android library `:server-client` reuses OkHttp 4.12.0, already used by
the app. The app does **not** depend on this module yet. Merely building/installing
the existing app cannot activate server networking. CI builds/tests the module
separately. There are no resource synchronization endpoints or background workers.

* `ServerOrigin`: canonical HTTPS root origins, IDNA/DNS/IP validation, explicit
  ports and rejection of userinfo, paths, query, fragments, controls and ambiguous
  numeric hosts. No redirect handling or cleartext fallback. Platform-ambiguous
  IDNA forms are conservatively rejected.
* `HttpsServerTransport`: a fresh cookie-free client, default platform TLS trust
  and hostname verification, no provider interceptors/authenticators, redirects,
  connection retry or password replay. Mutation bodies (including empty ones)
  are one-shot. A per-call network exchange guard prevents HTTP follow-ups from
  sending another request, including bodyless protected operations. Responses are bounded to 4 MiB for Phase A
  authentication/discovery. This is intentionally separate from the 20 MiB future
  resource synchronization response budget.
* `ExactJson`: strict UTF-8, duplicate-member rejection and raw lexical numeric
  tokens. Nonnegative int64 response values never pass through `Double`; exponent,
  decimal, signed zero and overflow are rejected. Literal opaque JSON objects are
  not interpreted as internal numeric sentinels.
* `ServerApi`: typed discovery, issuance, `/me`, sessions and revocation. Unknown
  contract/authentication policy fails closed. Login keeps opaque legacy account
  IDs; registration requires UUIDv4 account IDs; newly issued device IDs are
  UUIDv4. Passwords are neither trimmed nor normalized nor persisted. Issuance
  requests have no old bearer/cookie; only the staged token is used for `/me`.
* `AndroidServerStorage`: a separate `noBackupFilesDir/groovedl-server-v1`
  namespace and AES-GCM Android Keystore alias `groovedl.server.credential.v1`.
  Installation UUID is independent of credentials. Only the credential payload
  is encrypted; retained ownership partitions, cooldowns and local CAS revisions
  contain no bearer/password. No export or backup path exposes credentials.
* `PrivateAtomicBlob`: per-file process and OS locks, file fsync, atomic rename
  and parent-directory fsync. Unsupported/failing durability reports failure;
  it never falls back to asynchronous preferences or delete-and-rewrite.
* `AtomicCredentialVault`: exact revision CAS across instances; retains ownership
  partitions on logout. Durable disabled records can be written after key loss
  without decrypting old credentials. Unique operation IDs identify uncertain
  writes after rename/directory-fsync failures without erasing a different
  manager's newer record. Capacity exhaustion fails rather than truncating.
* `ServerSessionManager`: initially frozen, with no credential read/network until
  explicit activation. Approved origin/deployment and capabilities are checked
  before password transmission. Staged issuance must match `/me`; deployment and
  generation are rechecked before persistence. Immutable attempt epochs and disk
  revisions fence stale completions and cross-manager writes. Authenticated
  operations check dataset identity before and after their request.

Logout invalidates the epoch immediately, then durably removes the local bearer
before one optional remote revocation attempt. Remote uncertainty is returned;
there is no usable deferred bearer or retry queue. Failed writes block activation
until explicit local recovery succeeds. A new manager always starts frozen,
including after process death; there is no unattended restoration or sync.

`Retry-After` accepts ASCII delta seconds only, floors at 300 seconds and uses
saturating arithmetic with bounded positive jitter. Cooldowns are per canonical
origin, persisted without credentials. Within a process, deadlines use monotonic
time and are bound to durable vault revision, operation identity and seconds.
Any changed durable version conservatively restarts the full delay (even if its
duration is identical); clearing an expired version still requires its exact CAS.
Unrelated vault writes may conservatively restart a delay rather than shorten it.
After restart the full saved delay is conservatively reapplied. No timer
automatically resubmits a password.

A current-session 401 freezes authentication, clears the active identity and
advances the epoch under the state lock before waiting for storage disable.
New authenticated operations cannot start during a paused disable, and results
from already in-flight operations are rejected as stale. Failed durable disable
still enters storage-blocked recovery; a stale 401 cannot invalidate a newer login.

## Verification and limitations

Synthetic unit suites cover shared boundary cases, identity/origin partitioning,
unknown capabilities, malformed responses, literal opaque JSON, key loss,
pre-write and post-rename failures, restart, CAS, stale login/401 completions,
logout during a paused credential write and another manager's newer session.
Transport tests inspect actual OkHttp requests, cookie/redirect isolation,
bounded bodies and sanitized diagnostics. A loopback TLS test uses an ephemeral
test certificate and normal hostname verification, with no trust-all code or
production server access. Test-only CA injection is internal and absent from
the public transport constructor.

The shared contract response tests exercise all 96 lossless boundaries, all 37
response validation cases, all 16 origin cases, all 11 Retry-After cases and the
app-side legacy issuance cases. These do not replace the server's malformed
request/credential matrix: the client does not expose APIs for generating mixed
cookies/bearers or duplicate credentials. The copied standalone authoring schema
is reference material; Android validates wire DTOs directly, not via a JSON
Schema interpreter.

Three instrumented platform tests passed on a newly created disposable Android
15/API 35 x86_64 AVD. They exercise actual Android Keystore encryption and
nonexportable keys, private atomic file operations and directory fsync, key
deletion/disable recovery, installation identity and storage namespace isolation.
The earlier disk blocker was the `/tmp` tmpfs, not the workspace filesystem; the
new AVD uses ignored workspace build storage with ample space. It contained no
GrooveDL packages before installing only `org.groovedl.server.test`. No personal
AVD/app data, provider account or installed phone was accessed. Durability code
was unchanged. Physical-device hardware-backed Keystore, physical power loss and
actual process-kill tests remain unverified. JVM restart tests reconstruct
managers/vaults; they are not claims of physical power-loss testing.

The module and existing app unit tests, module lint, test APK assembly and app
debug assembly are the local verification commands. CI now includes module
unit/lint/test-APK builds; it does not claim emulator execution. Existing app
playback tests verify regression coverage, not a new real-provider smoke test.

Local correction results (2026-12-17): 40 foundation JUnit tests and 88 existing app JUnit
tests passed with zero failures/errors/skips. The 96 shared raw-token cases run
inside one foundation test; they are not counted as 96 JUnit methods. Five Python
tooling tests also passed. Module lint has zero errors and one advisory about a
newer OkHttp version; the existing 4.12.0 dependency was retained. App debug APK
and module Android test APK assembly succeeded. All three instrumentation tests
passed (`OK (3 tests)`). CI builds the instrumentation APK but does not execute
the emulator suite; its execution evidence here is local.

The follow-up regression uses a real ephemeral TLS server returning 503 with
`Retry-After: 0`, then 200 if retried. A stock OkHttp 4.12 repeatable POST sends
twice despite `retryOnConnectionFailure(false)`, confirming the review finding.
SDK login and registration each transmit exactly one complete password-bearing
request; logout, device revoke, revoke-others, inactive cleanup and `/me` also
send exactly one request. The guard may reject a follow-up after establishing a
TLS connection, but before any additional HTTP headers/body are sent. Tests use
an ephemeral trusted test certificate with normal hostname verification; no
application-interceptor response stubs are used for this regression.

Additional regressions cover two managers observing a replaced cooldown with
both identical and longer durations, a CAS race during cooldown clear, and a
paused 401 storage disable while a new authenticated operation is refused and
an older in-flight completion is discarded. Existing stale-401/new-login and
logout/storage failure tests remain in the suite.

Reproduction from repository root, with a configured JDK/Android SDK:

```sh
./gradlew :server-client:testDebugUnitTest :server-client:lintDebug :server-client:assembleDebugAndroidTest
./gradlew :app:testDebugUnitTest :app:assembleDebug
python3 -m unittest discover -s tools/tests -v
```

For platform tests, explicitly select a newly provisioned disposable emulator
(the run used `emulator-5580`), install only the module test APK and run:

```sh
adb -s emulator-5580 install server-client/build/outputs/apk/androidTest/debug/server-client-debug-androidTest.apk
adb -s emulator-5580 shell am instrument -w -e class org.groovedl.server.AndroidStorageTest org.groovedl.server.test/androidx.test.runner.AndroidJUnitRunner
```

## Review gate

This is an isolated Phase A foundation for independent review on server issues
#1 and #6. It does not request deployment, a release APK, server access, provider
mutations, production credentials, readiness changes or live synchronization.
Phase B must wait for review. Its first separate design concern is crash-safe,
lossless local storage and explicit ownership migration, including the 500-row
limits above.
