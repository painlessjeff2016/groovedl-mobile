# GrooveDL 0.9.0 Phase C — isolated resource transport

Parent: `cc74dd31cc1c18a59cda63202604f0149262f5e6` (accepted Phase B).
Branch: `feature/0.9.0-phase-c-resource-transport`.
Server pin: `24ba7894049c2684775121bd0989be40372f3b49`,
0.8.9-alpha.6 / contract `0.4.5-draft`.
Handoff: server issue #1 comment 7832672188. This milestone is an isolated
implementation for independent review, not production readiness or D/E approval.

## Runtime gate and ownership

`ServerSessionManager.resourceAccess()` always throws
`LiveSynchronizationDisabled`, even after explicit authentication and regardless
of readiness advertising. `liveSynchronizationAllowed` stays false. Only the
module-internal `isolatedResourceAccess` test seam can exercise the actual A
credential/epoch machinery. Fake injected `ResourceAccess` implementations drive
synthetic tests; they do not change normal TLS trust or the production factory.
No Application hook, UI activation, worker, timer, release flag, provider HTTP
client, provider credential or production server call is introduced.

The independent A manager retains explicit startup activation, durable disable,
origin checks and credentials. Captured resource access binds origin, deployment,
account, generation, device session, vault revision and authentication epoch.
Before dispatch, after network completion, after parsing, after storage waits
and at final native commit the captured access is checked. The final commit is
serialized with epoch invalidation; no state lock is held during network reads
or pre-commit storage work. A current-session 401 invalidates identity/epoch
before durable credential disable. Logout/new login invalidates old access.

Bearer resource requests carry the existing Authorization plus exact deployment
and generation headers. The browser-only account assertion is not invented as a
new mandatory bearer header. No cookie jar is used. Redirects and automatic HTTP
follow-ups remain blocked, including GET 503/Retry-After:0. Mutations are one-shot.
A resource response has a 20 MiB decompressed byte ceiling; auth stays at 4 MiB.

## Contract and projections

`Resource` defines four distinct budgets/kind sets, checked against agreed
capabilities and pinned server/contract versions. It validates key grammar,
YouTube-only song identity, reserved settings/active keys, UTF-8 metadata budgets,
playlist occurrence uniqueness/order, tombstone and selection rules.
Metadata byte accounting includes serde_json arbitrary-precision exponent
normalization (a missing exponent plus sign adds one byte); raw request bytes
remain separately measured without rewriting caller numeric tokens. Limits are
100/200/8 KiB/1 MiB favourites; 25/50/32 KiB/1 MiB profiles;
10/2/8 MiB/10 MiB library, with 10,000 occurrences; and
100/200/16 KiB/2 MiB songs. There is no total collection count cap.

`RemoteRecord`, `JournalPage`, `ResourceList`, `WireMutation` and `MutationResult`
validate required shapes and exact int64 tokens without Double. Gaps in journal
revisions and repeated keys at different revisions are valid. Duplicate/out-of-
order revisions, cursor mismatch/nonprogress, malformed envelopes, unexpected
ack keys/order/outcomes, missing fields and null substitutions fail closed.
List is a typed diagnostic read, never bootstrap. Profile list selection is
separate from count/items. Selection clears arrive through the normal journal.

Quarantine markers are a separate read variant: null metadata, deleted:false,
quarantined:true. They are retained with revision and cursor, never converted to
{} or a tombstone, never writable. Clean/tombstone/current/journal/conflict
metadata is checked with the pinned recursive reserved-key policy. Retained wire state is rescanned before send or review projection; malformed
restored sensitive state stays retained and fails closed. No raw bodies
or metadata are logged. Public value wrappers redact their toString; there is no
new export path. A marker/unknown version cannot silently influence playback.

New profiles/preferences require full supported v1 authoring. Ordinary supported
v1 updates preserve unchanged unknown top-level fields and opaque rule entries
with their multiplicity/order. Known fields are validated differentially and
exact structural equality treats signed zero and numerically equal decimal
forms consistently. Artist IDs are opaque grammar-checked Tido identities, not
name matches. Legacy/future profile/preferences are retained but C offers no
conversion/repair authoring path. That UI/policy, history/maps, sanitization and
playback preference integration stay in D. No provider IDs are inferred.

C invokes the strict parser with depth 128, one million parsed nodes per wire
value, and 4,096 characters per numeric token. Stored immutable intent may hold
base/local/mutation copies and uses a 3.1 million node budget. Budget rejection
stops before cursor/ack apply; it never skips a value. These defensive parse
budgets do not change the server contract or claim a process-memory ceiling.
Existing local/B parsing retains its original unbounded node/number defaults;
the new budgets cannot impose a collection limit on legacy local migration.

## Additive local transactions

`SQLiteResourceStorage` uses a separate no-backup `resource-transport-v1.sqlite`,
created only by an explicit caller. It does not migrate or open existing B,
provider or playback storage at app startup. SQLite WAL and synchronous=FULL
apply. Each partition/resource/internal name is stored in ordered 64 KiB BLOB
chunks; values are not subjected to B's 512 KiB CursorWindow bound. A local
32 MiB per-value bound accommodates a maximum base + intent + mutation, while
network responses retain their separate 20 MiB bound. Reads strictly decode
UTF-8 and stop on corrupt/over-budget storage. No destructive corruption handler.

Remote records, independent resource cursors and journal serials commit together.
Per-partition storage versions fence staged review against changes in any
resource. B local revisions/outbox sequence are never server revisions. Validated
remote application writes only this independent remote namespace, never B rows
and never generates B outbox loops. Dirty local intent, original base and current
remote stay separate; absence is never a deletion. Failed/reordered/stale pages
cannot advance a cursor. Push revisions never become pull cursors.

## Wire intent, acknowledgements and retries

Only after all four journals bootstrap to has_more:false may an explicit reviewed
intent be frozen. Base revision comes from the remote baseline, 0 for absent new
records only. A stable local source-operation/key to wire-operation map, exact
mutation, source revision, original base and intent are persisted before send.
Caller-owned metadata maps/lists are detached and strictly UTF-8 validated before
validation/storage; mutation serialization cannot race later edits of those maps.
`ReviewedResourceSource` binds an explicitly reviewed B snapshot to the exact
account partition, source operation/current local revision and occurrence
snapshot. It checks source freshness again after storage waits at commit. It
rejects unowned, foreign, queue, recent, provider and out-of-scope sources. C
accepts explicit synthetic projections; it does not automatically translate a
favourite collection, playlist or provider identity into wire records. Multi-item
projection supplies separately reviewed immutable operations with a stable
source/key mapping. No automatic ownership assignment.

Batch membership is durable before send. Response loss, 5xx retry, process death
and new local work cannot change the uncertain batch's bytes. Safe 413/507 split
persists child groups of the same immutable mutations/base revisions. Each send
claim and attempt count is durable before I/O. After crash, explicit same-scope
recovery is required; startup performs no network work.

All response items are validated before any acknowledgement is committed. Mixed
applied/unchanged/conflict is expected. An ack changes only the exact claimed
operation/request identity; newer B edits are untouched. B outbox snapshots are
retained as original evidence: C's separate ledger records acknowledgement; C
never deletes B operations. This deliberately avoids a cross-database destructive
ack. Future dispatch must consult the ledger, not treat every retained B snapshot
as unsent. Conflict retains original base/local/server, including null, tombstone
and quarantine variants. It cannot retry or rebase automatically. Explicit
`reconcile` requires re-pull, current reviewed remote, a newly reviewed source
operation and confirmation; it atomically links a new intent while retaining
original conflict evidence. No automatic three-way winner is chosen.

Every valid push result requires a subsequent journal pull. Identical-content
unchanged is not operation-ID deduplication; retry after an intervening edit may
conflict. A separate durable batch/request claim prevents delayed/replayed
acknowledgement from touching another operation.

401 freezes A and retains intent. 403 and 400/415/422 stop; malformed/unknown
responses stop without partial ack. A single-item 413/507 stops; push 507 splits
only because the pinned contract guarantees whole-batch rollback. Pull/list 507
stops without advancing cursor. Network/other 5xx and 429 use persisted bounded
attempts (maximum five), bounded exponential delay plus jitter; strict
Retry-After uses accepted saturating parsing/minimum policy. Managed resource
429 also reuses A's durable per-origin cooldown and freeze, so a fresh manager
cannot bypass it; its sending claim remains retained for explicit recovery.
Injected transports exercise the wire-level delayed-retry path. No automatic
password retry. There is no background retry scheduler.

## Generation restoration

A reset/account/identity mismatch freezes the captured partition without changing
its headers or moving data. `GenerationRecovery` accepts only the same canonical
origin/deployment/account and a different generation. Different account or
deployment needs a separate explicit ownership procedure; C refuses to infer one.
It freezes old state, creates an isolated new-generation staging marker and pulls
all journals from zero, including reused numeric revisions. A mid-bootstrap
identity change aborts staging. Existing staged data cannot be silently adopted.
After a fresh verified access to the same new identity, explicit aborted-stage
restart archives every partial value under its old stage ID before clearing the
active namespace and beginning from zero. Each interrupted reset remains blocked;
no old evidence is overwritten or automatically reissued.

Review exposes old remote, retained local/wire evidence and new remote differences,
plus a caller-supplied snapshot of other local evidence; sensitive evidence is
blocked. Review hashes and partition versions prevent approval after changed
remote or local input. Explicit approval promotes the staged baseline only;
old partition, pending operations and absent records stay retained. No intent is
reissued, rebased or deleted by promotion. Any later reconciled intent needs a
new explicit review. No account/generation switch can reuse an old request.

## Evidence and limits

Upstream fixture/document provenance and Git blob/SHA-256 hashes are in
`server-client/src/test/resources/contract/phase-c/PROVENANCE.json`.
Generated HTTP capture provenance is separate in `CAPTURE_PROVENANCE.json`.
The unmodified pinned Rust source was extracted into a disposable directory:
45 Rust tests passed. Its validator passed actual captures for 30 success routes,
101 error route/status combinations, 29 auth combinations and 20 guarded routes.
159 resource responses were retained for Android decoder tests. Older server
capture helpers lack identity headers; those rows receive synthetic headers only
for codec tests. Guarded captures retain actual headers. Original request bodies
are not in the capture artifact: ack key/order matching is tested independently
with fault injection, not claimed as proven by these captures.

JVM suites cover budgets, lexical boundaries, shared fixtures, literal opaque
objects, large collections, dirty/remote separation, durable batch retries and
splits, conflicts, commit failures, stale/delayed pages/acks, reset/staging,
identity/session/storage races and production gating. Instrumentation covers
actual chunked SQLite/reopen/rollback, source-account binding and unchanged B
local edits. The external Phase C restart probe holds the process after the
send claim; its verifier checks 10,000 repeated-track occurrences, a large exact
baseline, stable operation/base/cursor and exact retry after process termination.
Final actual counts and exact-commit CI are posted on server issues #1/#6, with
generation evidence on #4.

Physical key hardware, physical power loss, installed-user migration, real
provider requests and full disposable-server Android end-to-end acceptance are
not claimed. E remains responsible for end-to-end acceptance. No main merge,
version promotion, deployment, public exposure, installed server access, real
credentials/library, live dispatcher, mobile_sync_ready=true or D work occurs.

## Local acceptance run — 2026-12-18

The submitted source passed debug and instrumentation assembly, app/foundation
JVM suites (96 + 89 = **185**, zero failures/errors/skips), both lint tasks and
five Python fixture-tool tests. Native runs on the disposable API 34 emulator
passed 61 app tests, six foundation/SQLite tests, four correctly force-stopped
playback restart stages, one B post-kill verifier and one C post-kill verifier:
**73 successful native test executions**. Held seed processes intentionally
terminated by the external controller are not passing tests.

An initial unchanged Daily Mix test failed its empty-result assertion; the
isolated eight-test class and subsequent complete app runs passed without any
Daily Mix implementation or assertion changes. The precise intermittent cause
was not established. One held B seed exceeded its 45-second controller window;
the corrected seed was stopped immediately after its committed marker and its
fresh-process verifier passed. The timed-out harness attempt is excluded above.
No storage durability setting or test assertion was weakened.

Local instrumented APK SHA-256 values (debug/test signers, not release artifacts):

- `app/build/outputs/apk/debug/app-debug.apk`: `283d1e1c7816ef7feac8a3468f14bd6b3fc3a84642da651ad215714191f356b6`
- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`: `454ceecc30042963cc4794f9740eec0b6b86a00c52bfeb5efc29cf02e1283e6f`
- `server-client/build/outputs/apk/androidTest/debug/server-client-debug-androidTest.apk`: `c5244b2e6b848602fd6c5b07b48dd69e432592604542805695b98a614153aab6`

Exact-commit GitHub CI and issue resubmission links are recorded on the existing
server review issues after pushing. CI uses its own ephemeral signer, so these
local artifact hashes are not CI artifact identities.

## Independent review corrections C1–C5 (after 087be0f)

Review: server issue #1 comment 7855834289, with #4/#6 follow-up findings.
The server remains pinned to 24ba789 / 0.4.5-draft. No D/E, production/live
synchronization, provider or installed-user work is enabled.

C1: each send claim and outcome advances a durable resource refresh epoch. Pull
requests capture cursor, journal serial and refresh epoch; delayed pre-push or
in-flight pages cannot clear a later acknowledgement's required refresh. An
incremental has_more page marks pagination incomplete even after an earlier
completed bootstrap. Durable in-flight claims block new admission. Bootstrap,
refresh and stage-promotion checks now run inside the actual prepare, batch and
claim writer transactions across every resource, not only earlier read calls.
Push revisions still never advance pull cursors. Explicit interrupted recovery
invalidates outstanding pull tickets before releasing sending claims.

C2: B exposes a separate scope-bound current snapshot including tombstones and
occurrences for ownership/revision checks. Ordinary UI get/snapshot remain
active-only. The reviewed bridge can therefore prepare a current explicit
SavedPlaylists.delete tombstone using its known remote base. It rejects foreign
scope, unknown remote target and stale deletion after a newer local edit.
Playlist wire keys must equal the reviewed local document UUID; C does not
invent an alternate mapping. No B outbox evidence is deleted by acknowledgement.

C3: ResourceTransaction.at addresses another partition/resource under the SAME
native SQLite writer snapshot. Dirty partition versions are updated once each
at the same commit. Generation begin, archived restart, review and promotion
use this boundary for old/new namespaces. Recursive native C-store transaction
calls fail closed; callers use at() instead. Every retained remote is bounded-
parsed through RemoteRecord/resource/metadata/privacy validation and checked
against its storage key, just like a new response. Original malformed/sensitive
bytes are retained while review/promotion stops. Retained wire validation is
shared by engine and recovery. Local evidence is detached once per snapshot;
that same validated value is hashed and returned. A final comparison validates
current evidence after waits; promotion rebuilds the coherent snapshot and
checks old version, fresh version, stage, digest and evidence together. Aborted
or changed snapshots cannot be promoted using an older review.

C4: applied acknowledgements require revision > sent base; unchanged requires
positive revision >= sent base. MAX is checked by comparison, never base+1
arithmetic. Full batch validation still precedes any acknowledgement. A frozen
base must have the mutation's key, kind and revision. Retained intent operation,
source operation, source revision, key/kind/deleted/metadata and durable source
mapping are validated before send or projection. Malformed restored mappings
never transmit and are not automatically repaired or discarded.

C5: CredentialVault.withRevision holds the backing-store lock from exact enabled
revision verification through the final native commit. AtomicCredentialVault
uses its existing DurableBlob serialization; Android's implementation includes
the shared process mutex AND cross-process file lock. Unsupported vaults fail
closed instead of claiming the guarantee. Potentially blocking source/evidence
checks execute BEFORE entering that fence; after the waits the lock is acquired,
revision rechecked, then the per-manager epoch/active-session lock covers commit.
No path holds a manager state lock while waiting on B/evidence or acquiring the
vault lock. Other managers' disable/login/CAS operations cannot cross this
linearization point. A current 401 reaches its in-memory epoch freeze before any
post-response vault read or durable-disable wait. Accepted cooldown, password
replay and startup-activation policies remain unchanged.

New JVM regressions exercise delayed empty/nonempty pre-push pages, incomplete
pagination, final admission/claim changes, active push/pull/prepare interleaving,
relative acknowledgement boundaries including MAX, invalid final result with no
partial ack, restored base/intent/source mismatches, both old/new malformed or
sensitive baselines, evidence read/mutation races, old-version/stage-abort races,
and two managers disabling/switching during prepare/page/ack/promotion final
waits. They also verify revocation serialization after an already-entered commit
and immediate 401 freeze while another holder owns the shared vault lock.

New native cases cover actual B playlist deletion/ack/reopen and stale/foreign/
wrong-key rejection; coherent old/new namespace rollback/commit and versioning;
delayed pre-push pull rejection after reopen; retained sensitive/malformed
recovery values; and a real PrivateAtomicBlob/Keystore-backed revision lock held
through an actual SQLite commit. Physical-device hardware and physical power
loss are still outside the evidence, and C remains pending independent review.

Correction validation supersedes the implementation-run counts above: **199 JVM
tests** (96 app + 103 foundation), zero failures/errors/skips; five Python tests;
both lint tasks and all debug/instrumentation builds passed. On the disposable
emulator, 63 app tests and ten foundation/storage tests passed, followed by four
playback restart stages and B/C fresh-process verifiers: **79 successful native
executions**. Both seeds were actually force-stopped after their durable marker;
terminated seeds are excluded from the count. The new 401/shared-vault-lock and
multi-manager final-check races passed without weakening any A tests. No test
failed during this correction validation.

Local correction test artifact SHA-256 values (not CI/release signer identities):

- `app/build/outputs/apk/debug/app-debug.apk`: `6d7c003c1590b4a87bc3b3bdd2486a1575f94771991d4cd4bb4d34f14db74455`
- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`: `cd1dca4b5f5bf0d3fe636050a485a76d04c959d68126121ce7d2be23582d7b17`
- `server-client/build/outputs/apk/androidTest/debug/server-client-debug-androidTest.apk`: `45cf0e154814d913cfe7948033609d448fd707e8a16e02696fd2b6bf64f75967`

## Remaining C2/C3 local-evidence lease (after 954a84d)

Review: [server issue #1 comment 7863545330](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-7863545330).
The final callback alone did not protect external local evidence while waiting
for the unchanged vault revision lock. This follow-up preserves C1–C5 and adds
owner serialization; it does not redefine approval as an immutable-snapshot-only
operation.

Production prepare/reconcile now require a `ReviewedSource` lease owner rather
than a bare Boolean callback. The owner is acquired before any C transaction and
held through the final native commit/rollback. `ReviewedResourceSource` takes a
B SQLite writer transaction and the existing per-path shared-handle mutex,
reads operation/occurrences/current tombstone coherently, and keeps that lease
open until C returns. SQLite also excludes independent-connection/process
writers. Final checks use detached B values protected by this still-held writer;
they do not open another database transaction. Same-thread reentrant B edits
inside the lease fail closed. Ordinary UI read/deletion behavior is unchanged.
B remains read-only in this bridge: no B journal/outbox/ownership row is changed
by preparation, acknowledgement, recovery review or promotion.

Generation review/approval similarly require a `RecoveryEvidence` lease owner
and acquire it before reading or opening C storage. Both the initial detached
snapshot and final comparison occur within that lease, which stays held during
vault contention and the C native commit. The default is the immutable Null
owner, not a callback over unprotected data. `OwnedRecoveryEvidence` provides an
explicit in-memory owner: inputs/reads are detached, replacements serialize
behind leases, and reentrant edits/leases or escaped reader use are rejected.
It is not an adapter for B or persistent evidence: any future persistent evidence
adapter must implement the same lifetime with its own database writer lease,
including exclusion of other processes. There is no production overload that
silently wraps an arbitrary callback with a no-op lease. Existing synthetic
single-thread/fault-injection callback helpers exist only in test source sets.

Lock order is **local owner/B writer -> C writer -> credential backing-file lock
-> manager state lock**. No C transaction acquires a new local owner, and no
local reader acquires/reenters the non-reentrant vault lock. Source/evidence
reads still run before vault acquisition, as required by C5, but their owner
lease is already held and remains held through commit. Credential revocation
and current-session 401 fencing are unchanged. These are synchronous local transactions; network calls are not made while
holding the local evidence lease.

New deterministic JVM regressions hold the same enabled vault revision after
the final local read during prepare, reconcile, review and promotion. A local
writer attempts an edit while the vault is held; it must wait, and the recorded
order must be C commit followed by local edit. An edit that commits before lease
acquisition instead rejects the stale approval, retaining exact pending/stage
bytes and prior review evidence. Fresh explicit review succeeds. Additional
checks cover caller-owned mutable values and reentrant edits.

New native regressions repeat the actual B-source prepare race through a
PrivateAtomicBlob file lock and SQLite commit using a second B helper, then
reopen B/C and verify original/new outbox snapshots. Another test independently
opens SQLite, proving writer exclusion beyond the B mutex. Recovery review and
promotion repeat the same-revision race using the real Keystore-backed vault
and native SQLite, preserve old pending bytes, reject a later stale approval,
and verify successful fresh approval/promotion after reopen. No test needs
personal data, production access or weakened storage durability.

Follow-up validation: **203 JVM tests** (96 app + 107 foundation), no failures,
errors or skips; five Python tests; both lint tasks, debug APK and instrumentation
APK builds passed. The four new JVM methods exercise four same-revision race
variants plus stale review, ownership and reader-lifetime cases. The three new
native methods exercise B preparation/independent writer exclusion and both
recovery review/promotion. All eleven native foundation/storage tests passed.
B/C process-kill probes remain present and compile; this focused follow-up uses
native close/reopen assertions rather than rerunning the prior force-stop probes.
Physical-device hardware, physical power loss and full E acceptance remain open.

The initial 65-test app suite run had one failure in the unchanged mini-player
input-injection test (`FavouriteArtistsUiTest.tappingTheMiniPlayerArtistExpandsNowPlayingInsteadOfNavigating`,
Now Playing visibility wait at line 88). All new source lease cases passed in
that run. No UI behavior, assertion or timeout was changed. A second complete run repeated
that failure and the previously documented intermittent Daily Mix empty-result
failure. An isolated mini-player attempt captured a System UI ANR dialog
covering the player. A later attempt was interrupted by emulator shutdown
(exit 143); it is excluded from passing counts. After restarting the same
non-wiped disposable AVD without an overlapping build, the entire unchanged
65-test app suite passed. The native foundation/storage rerun also passed all
11 tests: **76 successful native executions** in the final complete runs. The
Daily Mix intermittent cause remains undiagnosed; its implementation/assertions
were not modified. This is not a claim that every validation attempt passed.

Final local test artifact SHA-256 values (not CI/release signer identities):

- `app-debug.apk`: `0c104b76a42feb780a53a932ea96c23ebccd72d85a1395f7cc523b4484005281`
- `app-debug-androidTest.apk`: `2fadf00cc590f3ea822c889947a066d40bcc165243fdd41408d1db5c039c8419`
- `server-client-debug-androidTest.apk`: `fd5293728947e84e35c4a799993ddc2db7c9e272ce0e359d99dc1ec4ae36791d`

Independent C acceptance remains pending. The production resource factory still
throws unconditionally and live synchronization stays false. D/E, server
changes, deployment, production/personal data access and merge/release actions
remain outside this milestone.
