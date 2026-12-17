# 0.9.0 Phase A: independent server foundation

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
  connection retry or password replay. Responses are bounded to 4 MiB for Phase A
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
time; after restart the full saved delay is conservatively reapplied. No timer
automatically resubmits a password.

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

Three instrumented platform tests compile for actual Keystore, atomic files,
key deletion/disable recovery, installation identity and storage namespace
isolation. Running them is currently blocked: the fresh disposable API 35 AVD
requires 7,372.8 MiB for userdata and this environment has approximately 2,057.7
MiB free, even with a smaller requested partition. No existing AVD, app data or
installed device was used to bypass this limit. Physical-device Keystore,
power-loss/fsync and actual process-kill tests remain unverified. JVM restart
tests reconstruct managers/vaults; they are not claims of physical power-loss
testing. This platform validation gap must remain visible during independent
review; it must not be resolved by weakening durability semantics.

The module and existing app unit tests, module lint, test APK assembly and app
debug assembly are the local verification commands. CI now includes module
unit/lint/test-APK builds; it does not claim emulator execution. Existing app
playback tests verify regression coverage, not a new real-provider smoke test.

Local results (2026-12-16): 36 foundation JUnit tests and 88 existing app JUnit
tests passed with zero failures/errors/skips. The 96 shared raw-token cases run
inside one foundation test; they are not counted as 96 JUnit methods. Five Python
tooling tests also passed. Module lint has zero errors and one advisory about a
newer OkHttp version; the existing 4.12.0 dependency was retained. App debug APK
and module Android test APK assembly succeeded. Three instrumentation tests were
compiled but not executed for the disk-space reason above.

Reproduction from repository root, with a configured JDK/Android SDK:

```sh
./gradlew :server-client:testDebugUnitTest :server-client:lintDebug :server-client:assembleDebugAndroidTest
./gradlew :app:testDebugUnitTest :app:assembleDebug
python3 -m unittest discover -s tools/tests -v
```

## Review gate

This is an isolated Phase A foundation for independent review on server issues
#1 and #6. It does not request deployment, a release APK, server access, provider
mutations, production credentials, readiness changes or live synchronization.
Phase B must wait for review. Its first separate design concern is crash-safe,
lossless local storage and explicit ownership migration, including the 500-row
limits above.
