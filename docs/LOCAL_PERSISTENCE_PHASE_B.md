# 0.9.0 Phase B: local persistence and migration

Branch: `feature/0.9.0-phase-b-local-persistence`, based on accepted Android
`71e8db403878dbc5eb21768569e95a7bb9688d64`. Server remains pinned to
`24ba7894049c2684775121bd0989be40372f3b49`, contract `0.4.5-draft`.
Scope: [issue #1 handoff](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-7811167314),
[issue #6 gate](https://github.com/painlessjeff2016/GrooveDL-Server/issues/6#issuecomment-7811170981).
This is local development, not permission to upgrade an installed app, deploy,
merge, promote a version or synchronize user data.

## Audit and existing paths

| Existing boundary | Finding | Phase B behaviour |
| --- | --- | --- |
| `LibraryStore.save` | `take(500)` on every write, asynchronous preferences, read/modify/write protected only per instance | Existing facade now uses SQLite transactions; no collection count cap; atomic toggle/recent operations across instances |
| Library favourites/artists/albums/queue/recent | Mixed provider/native IDs and no remote ownership | Keep IDs/provenance and ordering unchanged; defaults remain explicitly unowned |
| `listening_history` | 1,000-item scoring retention also discarded durable plays; no event identity or observed player duration | Separate immutable event store and pending account operations; only the scoring projection retains the 1,000 limit |
| `SavedPlaylists` | Separate AtomicFile and preference index; 100 playlists, 500 tracks, 2 MiB per file; repeat identity was only array position | Normalized playlist/occurrence rows in one transaction, no playlist/count/aggregate JSON limit; UUID per occurrence |
| Orphaned playlist files | Index could omit completed snapshots | All legacy files archived; valid primary snapshots imported independently of the old index |
| Daily Mix and radio | Use LibraryStore histories/favourites and local snapshot caches | Same facades and scoring models; existing cache retention stays independent of pending history |
| MainActivity, car browser and PlaybackService | Read those facades directly; large lists were inflated into views at once | Existing paths use the database; view windows of 200 do not change the full collection or Play/Shuffle queue |
| PlaybackStore/PlaybackSnapshot | Device checkpoint has its own 4 MiB/10,000-entry bounds | Remains a local-only playback checkpoint, not account synchronization or playlist storage |
| Profile import/export | Private provider setup, not a music-library backup | Provider SessionStore/profile import/updater remain independent; no credentials are included in music migration sources |
| Backup/restore | Application backup disabled; no existing public music DB import/export API | New DB is in noBackupFilesDir. Raw snapshots are recoverable through the local recovery API; no implicit restored-data merge/upload |

No claim is made that rows already discarded by the old cap can be recovered.
Original source files are never rewritten, deleted or replaced by migration.
Legacy `.bak`/`.new` artifacts are archived for review, not guessed into an
authoritative primary snapshot. Unknown fields/kinds and corrupt input remain
recoverable rather than disappearing behind `JSONArray.objects()` filtering.

## Storage and transaction invariants

`LocalMusicDatabase` uses platform SQLite; no new external storage dependency.
Schema version 1 lives at `noBackupFilesDir/local-music-v1.sqlite`, with WAL and
FULL synchronous writes. Busy timeout uses Android's query API. Corruption
handling explicitly retains files instead of Android's default destructive
recreation; unsupported schema versions stop rather than resetting the DB.
Missing/unsupported completion markers on a nonempty database also stop instead
of overlaying older legacy input on existing edits.

Tables:

- `records`: local scope, collection, document ID, monotonic local revision,
  payload and deletion tombstone. Revisions are local CAS, never remote revisions.
- `entries`: ordered occurrence UUIDs and complete raw row payloads, normalized
  so a 10,000-entry playlist is not one CursorWindow-sized JSON value.
- `partitions`: immutable canonical HTTPS origin/deployment/account/generation
  tuples. No provider/session token or active-account switch field.
- `outbox` / `outbox_entries`: append-only immutable operation UUIDs, document
  revisions, payload/deletion snapshot and ordered occurrence snapshots. Local
  operation order is independent from history timestamps and remote cursors.
- `sources` / `source_chunks`: SHA-256-addressed raw legacy snapshots in 64 KiB
  chunks, verified after insertion before completion. Retained indefinitely.
- `recovery`: source/digest/reason for malformed, uncertain, oversized, unsupported
  or newly restored inputs. `sourceBytes` reconstructs the exact retained bytes.
- `meta`: migration completion, immutable installation identity and original
  legacy recent-play scoring seed/time, partitioned listening cursors and frozen
  qualification retry journal. No provider credentials.

A local edit, its occurrence rows, revision and corresponding account outbox
snapshot commit together. Failure at edit/outbox/before-commit rolls everything
back. No outbox acknowledgement, dispatcher, automatic coalescing, transfer,
rebase, eviction or remote cursor exists in this phase. Empty/deleted records
are explicit tombstones rather than dropped pending operations.

Playlist edits accept occurrence IDs, not track IDs or positions as identity.
Reordering retains IDs; remove-one/add preserves identical sibling occurrences.
Stale revision edits fail rather than overwrite a concurrent edit. Library
facades retain existing matching occurrence IDs when replacing ordinary row
lists; explicit duplicate-entry edits use the occurrence API. Opaque provider
identifiers (including colons and imported YouTube IDs) are not canonicalized or
mapped. Unknown root/artist-extension JSON and exact numeric lexical tokens are
preserved by storage APIs. Unsupported single metadata values above 512 KiB are
retained in migration recovery rather than truncated; this per-value Android
CursorWindow safety bound is distinct from collection size and needs review for
future large-record adapters. New oversized edits fail atomically.

The shared exact JSON parser now scans numbers linearly. Android ICU's regex
matcher copied the entire large input for each number, making large migration
quadratic. The scanner preserves the original JSON grammar/raw tokens; all
accepted authentication/int64 tests remain required. No auth policy changed.

## Migration, recovery and restored copies

The first open performs one transaction: archive raw library string preferences,
original XML when present, and every old playlist artifact; import supported
unowned records; preserve uncertain input in recovery; write the completion
marker; commit. Installation UUID comes from the independent Phase A installation
file, not a new login/device/session. Source reads fail initialization on I/O
failure. Storage errors are not downgraded to malformed-input recovery.

Checkpoint injection covers source-archived, document-imported, before-marker,
before-commit and after-commit. Before commit, a restart rolls back assignments
and retries from untouched originals; there was no remotely eligible assignment
to duplicate. After commit, persisted IDs/marker are authoritative. Reopening does
not regenerate IDs. Completion never purges source snapshots or originals.

After completion, changed/restored source variants are archived and shown in
recovery, never reapplied over edited/deleted data. Reintroducing an already known
source digest does not resurrect it. Copies carrying valid explicit occurrence
IDs retain them when first imported into a new unowned store; copies without
identity receive local migration assignments once, not track/time hashes.

Restoring only legacy history into a different/new database cannot establish
remote deduplication or historical installation provenance. Such events remain
unowned `legacy-review`, and account adoption is blocked pending identity/import
review in the later provider/history stage. This deliberately does not invent
uploadable duplicate IDs. A complete consistent DB restore must preserve the DB
and its assigned IDs plus the independent installation file; raw live copying of
SQLite/WAL is not a supported backup procedure. No restore UI or automatic
bootstrap from personal server exports is introduced.
An installation UUID mismatch stops initialization and preserves the database
for explicit recovery; it does not rewrite event provenance or reassign pending
operations. Restoring the matching identity makes the original data readable
again. A partial restore is not silently treated as a new uploadable installation.

## Ownership and offline pending data

All pre-existing music and ordinary current local workflows stay `unowned`.
Logging in never claims that data. `LibraryStore(context, scope)` and
`SavedPlaylists(context, scope)` are immutable explicitly scoped facades; scope
registration validates the full independent partition tuple. The app does not
wire a remote account selector/activation to them in this phase.

Copy-on-review adoption requires a literal confirmation, current source revision,
registered destination and absent target. It preserves the original unowned
record and IDs, and creates the destination copy plus immutable pending edit in
one transaction. No owned-to-owned transfer/rebase API exists. Changed review
revisions and conflicting destinations require a fresh review. Queue and recent
state remain local-only and cannot be adopted or enter account outbox.

The Library screen exposes **Local data review**, including retained history,
playlist counts and recovery reasons. Raw evidence remains available through
local recovery APIs/original sources. Account ownership selection is not silently
inferred from provider authentication or a future server login.

Outbox records are **local intent snapshots, not accepted HTTP wire mutations**.
They contain native/provider-qualified IDs and opaque metadata without guessing
mapping/qualification transport. Phase C/D must independently validate resource
schemas, sensitive metadata quarantine, provider mapping, CAS and generation
reconciliation before any network submission. There is no dispatcher here.
Account/origin/deployment/generation changes create different partitions, leaving
old pending IDs frozen and untouched. Phase A logout/Keystore recovery accesses
only server credentials; it cannot erase or reassign these tables.

## Listening qualification and identity

PlaybackService now records the qualified immutable event through the database
before reporting persistence success. The tracker retains exactly the same
elapsed-time accounting and threshold: observed positive D uses
min(30,000,max(1,000,floor(D/2))); unknown/nonpositive D requires 30,000 ms. Paused,
buffering and seek time earn no extra credit; per-tick credit remains at most
5,000 ms. A random listening-occurrence UUID is checkpointed when the occurrence
begins. At qualification, its original at/heard/observed-duration payload is frozen,
not reconstructed from catalogue duration. A failed write retries
that exact payload/UUID; a repeated actual play gets a different UUID even if
track/time/metadata are identical. Persisted retry is idempotent, divergent data
under an existing ID conflicts. Event, account pending operation and payload
snapshot are atomic. Local queue-context fingerprints (ordered media IDs and
index) are resume fences, never event identities. Cursors are retained per
context so queue/checkpoint ordering cannot reassign an old play to a new slot.
An actual repeat resets to a new random UUID; a qualified resumed occurrence
checks the durable history/quarantine state and cannot qualify again. Observed
credit is checkpointed at five-second intervals; downtime earns no credit.
Failed qualification payloads can also be durably journaled by UUID, keeping
original time/hearing through reopen, with journal deletion and event/outbox
commit in the same transaction. Invalid/uncertain new events are retained in recovery and
not scored or queued as valid events.

Legacy `listening_history` entries are known tracker output, admitted only with
positive timestamp and heard_ms in 1,000..86,400,000, preserving the original raw
legacy payload/track. They use explicit `legacy_qualified`, null observed duration
and migration-installation identity. No Row.duration inference, timestamp rewrite,
hearing inflation or promotion of ordinary recents occurs. Their restored-copy
identity uncertainty blocks adoption. Scoring eviction at 1,000 never deletes
persistent events or pending operations. Local payload has native track metadata;
actual server MediaRef/wire qualification conversion remains Phase D.

If storage is unavailable before an event can commit, the app exposes a retry
message and keeps the frozen event in tracker memory. A process/power loss before
any durable commit cannot be claimed recoverable. Persisted events/outbox survive
process restart. This distinction is not hidden by marking a failed write saved.

## Verification and remaining gates

Synthetic fixtures are authored in LocalPersistenceTest/PhaseBRestartProbe,
LocalMetadataTest and ListeningTrackerTest. No user library or credentials are
fixtures. Contract provenance is the pinned server LISTENING_HISTORY.md (blob
be3ad46b9105116411342ed2d49ff19fed1a09e6), MEDIA_IDENTITY.md and integration handoff;
Phase A's byte-identical shared fixtures/provenance remain unchanged. Generated
legacy inputs exercise 0/499/500/501/4,000 rows, 10,000 identical playlist entries,
opaque exact numbers/Unicode, multiple playlists, immutable repeated history,
restored copies, corruption, rollback, concurrent writers and account partitions.
The tests call existing facades and UI, not just a disconnected repository.

The disposable emulator is a freshly wiped API 35 x86_64 test AVD; no existing
personal app installation, provider login or installed server is used. Synthetic
process restart evidence is separate from failure injection. Physical power-loss
and physical-device hardware-backed Keystore are still unverified. Live/provider
probes requiring real credentials remain excluded by the explicit authorization
boundary, not represented as passing offline tests.

CI compiles app/foundation instrumentation APKs and runs JVM/lint/tooling checks.
Emulator execution is local evidence unless explicitly recorded otherwise. Review
results, exact commits and final counts are posted on server issues #1/#6. Phase C,
version promotion, main merge and all live synchronization remain gated.

## Recorded local verification — 2026-12-17

| Check | Result |
| --- | --- |
| App JVM regression suite | 96 tests, zero failures/errors/skips |
| Foundation JVM regression suite | 41 tests, zero failures/errors/skips |
| Shared history qualification | All 15 pinned cases, inside one app JVM test; byte hash asserted |
| Shared authentication/int64 | All prior fixtures including 96 raw boundaries retained |
| Tooling Python suite | 5 passed |
| Main offline emulator suite | 48 passed: 15 storage acceptance, 1 large-list UI, 32 existing offline tests |
| Phase A Android storage suite | 3 passed |
| Phase B actual process-stop verification | 1 passed in a new process after intentional stop of committed/open-WAL seed process |
| Existing playback restart probe | 4 successful stage executions (seed/verify/clear/empty) |
| Total successful emulator test executions | 56; four playback stages are four invocations of one method, not four distinct methods |

The held seed process emitted `phaseB=committed`, then the held process was force-stopped
before closing its database handles. Its expected instrumentation termination is
not counted as a passing test. The subsequent verification checked 2,000 repeated
playlist occurrence IDs, 501 favourites, history duration, immutable pending
operation IDs/order, installation identity and suppression of duplicate qualification
on resume. Migration boundary injection is
simulated; this separate committed-WAL shutdown is actual emulator process stop.
Neither is a physical power-loss test.

The fresh disposable emulator's notification permission was configured for UI
execution, so system permission dialogs could not intercept test taps. The first
paging test selector was corrected to select the clickable Library navigation
instead of the non-clickable heading; the final combined suite passed. Updater
regressions used locally generated version-14 fixture APKs and a synthetic-only
alternate certificate; neither fixture APK was installed or published. Final
application build stays versionCode 13 / 0.1.0-alpha13.

Tested app APK SHA-256:
`0bd7f0f4b9fbe2be89f179ce1a92ba78575a0b39d84dfcb0dc9e5ca0a26ec172`.
Tested app instrumentation APK SHA-256:
`bbda01e26ca68e03cf42363ab281660fbbefadf9106936c0259fd104be02c438`.

The qualification fixture is byte-identical to server
`tests/fixtures/listening-qualification.json` at the pinned commit, Git blob
`2e70489b33a47805f44aa0e5ceb934e0275818a5`, SHA-256
`43a756215dbd4a351159d93e7c46e787877a5d55fa5369da89cbb1b591bd7998`.
See app test resources for its provenance. The shared helper is used by tracker
thresholds, measured persistence admission and known legacy admission. Newly
reported `legacy_qualified` events are not accepted by the measured writer.
MEDIA_IDENTITY.md reviewed blob: `3502103a07725b24747684ef95ecda4d1fab278d`.

Remaining review constraints: per-value oversized metadata stays fully retained
but quarantined rather than editable; ambiguous restored legacy history cannot
be adopted; partial DB/installation restores require explicit recovery. These
are visible constraints, not silent truncation, guessed mapping or automatic
account assignment. Hardware-backed device keys, abrupt hardware power loss,
real-user upgrade and real-provider/live-server smoke tests remain unperformed
and unauthorized. No server changes or new wire contract are proposed here.

## Independent review corrections to 58cbbe6

B1: independent library entries are preflighted individually against the temporary
512 KiB per-value bound. Unsupported/oversized occurrences retain their source
index and exact archived input; supported siblings remain active in their original
relative order, with exact metadata and stable IDs after reopen. A playlist with
an unsupported occurrence remains blocked as a whole, explicitly labelled
`Blocked playlist ... entire snapshot retained` in Local data review. It is never
presented as a shortened authoritative/playable playlist.

B2: journal, committed history and terminal quarantine are resolved as a single
immutable reservation inside the same SQLite write transaction. Pending payloads
are compared in the canonical measured-event representation (queue context is
local fencing metadata, not event identity); the original frozen journal/context
is retained. A conflicting reuse cannot score, queue, replace or delete original
evidence. Exact pending retries remain pending, exact committed/quarantined
retries are terminal/idempotent, and stale exact journal writes after a terminal
result cannot recreate pending work. Conflicting duplicate UUIDs in one pending
batch are rejected before any cursor/journal writes. Scope is part of identity.
Existing inconsistent pre-correction combinations freeze for explicit review;
this patch does not guess a winner or reconstruct evidence already lost before
these protections existed. No new table or destructive/backfill migration is
needed: the retained v1 surfaces themselves reserve the UUID.

B3: a missing completion marker is accepted only when all schema-v1 durable
surfaces are pristine: meta, partitions, records, entries, outbox, outbox_entries,
sources, source_chunks, recovery, and sqlite_sequence. Even identity-only,
retry-only, cursor-only or outbox-sequence-only remnants require recovery, before
installation assignment, source import or marker writes. Tests compare retained
table contents/counts and the independent installation file after rejection.
A missing legacy playlist directory is valid; an existing non-directory or a
failed directory listing stops initialization without treating it as empty.
The regression uses an actual unreadable synthetic directory and restores only
that fixture's permissions afterward.

Snapshot access is now `outboxEntries(scope, operationId)`, joining the immutable
entries to the parent operation on the requested partition and UUID. A known
operation UUID from another partition yields no entries; ordering is unchanged.

Playlist document ordering is separate from occurrence ordering: current document
lists use local record rowid descending. Initial migration visits primary filenames
in ascending order, so migrated documents initially appear in reverse filename
order; legacy index document order is archived but is not reproduced in the active
list. Editing a document can promote it because the current writer replaces its
record. This is an explicit local presentation policy, not a claim that legacy
index order was preserved. Track occurrence order/identity is preserved and tested.

The seven PhaseBCorrectionsTest methods cover mixed valid/oversized/valid input
through the existing facade and actual page renderer, whole-playlist blocking,
exact recovery bytes and reopen, pending-versus-valid and quarantine-versus-valid
UUID conflicts, exact retries after reopen, stale journal writes after commit,
conflicting pre-correction surfaces, 11 partial-restore variants, unreadable
sources, and wrong-scope known-operation access. Existing regression tests remain
required; final counts, exact commit and CI are reported on issues #1 and #6.
Phase C, real-user migration and all deployment/live-sync gates remain unchanged.

Correction validation: app and foundation JVM suites (96 + 41 tests), five Python
fixture tests, debug/instrumentation assembly and both lint tasks passed. The
disposable emulator passed 55 main instrumentation tests, three foundation
secure-storage tests, four playback restart stages and the Phase B post-kill
verifier (63 successful test executions). The held seed process was deliberately
force-stopped after its committed status; that termination is not counted as a
passing test. The unchanged mini-player touch test initially failed while an
unrelated SystemUI ANR owned window focus; after restoring the disposable
emulator's SystemUI, its isolated run and the complete 55-test rerun passed,
without changing app code or assertions for that failure. Physical-device key
hardware and hardware power-loss durability remain unverified.

## Adoption reservation correction after a71c775

Explicit history adoption now resolves the complete source and destination
reservation inside its existing SQLite transaction. Contradictory source history,
journal or quarantine freezes before writing. Any destination reservation,
including an exact pending, committed or quarantined payload, requires explicit
conflict review and is rejected conservatively in Phase B. Adoption never moves,
deletes or promotes pending/quarantined evidence. Ordinary confirmed copying
into pristine account partitions still preserves the original source and creates
one independent outbox operation per account. Confirmation, reviewed revision
and legacy provenance guards are unchanged.

Three new instrumentation methods exercise six destination reservation variants
(pending/quarantine/committed, exact/conflicting), contradictory source journal
and quarantine, repeated rejection across reopen, and successful confirmed
copying into two pristine accounts with a consistent retained source journal.
Rejection compares every durable table value, including archive blobs and outbox
snapshots, before and after reopening. This uses synthetic isolated storage only;
no schema, provider, playback or synchronization behavior is changed.

Validation for this correction: 25 persistence/correction instrumentation tests
and 33 remaining existing app instrumentation tests passed on the disposable
emulator (58 total). App/foundation JVM validation (96 + 41), both lint tasks,
debug and instrumentation assembly passed; unchanged foundation tasks reused
local Gradle results. All five Python fixture-tool tests passed. Physical-device
and hardware power-loss checks remain unperformed; Phase C remains gated.
