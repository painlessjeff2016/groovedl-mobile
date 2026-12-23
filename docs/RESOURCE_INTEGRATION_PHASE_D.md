# GrooveDL 0.9.0 Phase D — isolated identity, history and portable taste

Branch: `feature/0.9.0-phase-d-resource-integration`.
Exact parent: `74c9fba3067b445f0c3852b1149ffca9a4e29f46` (accepted C).
Handoff: [server #1 comment 7863917554](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-7863917554).
Server pin remains `24ba7894049c2684775121bd0989be40372f3b49`,
0.8.9-alpha.6 / contract `0.4.5-draft`. Runtime amendments take precedence over
historical proposal text. No server source, schemas or deployment is changed.

## Gates and audited paths

`ServerSessionManager.resourceAccess()` still throws unconditionally;
`liveSynchronizationAllowed` remains false and the pinned capability fixture has
`mobile_sync_ready:false`. There is no dispatcher, worker, application startup
hook, settings navigation activation, release flag or automatic sync. New routes
are a closed enum available only through the existing internal captured-access
seam or an injected synthetic access. E remains separately gated.

Changed existing production paths:

- `ServerSessionManager`: same captured A context, request/401 handling and
  vault/epoch fencing; closed mapping/history/sanitize/export routes add the exact
  account assertion only for sanitize/export. No browser cookies, redirects,
  password replay, provider token or dynamic destination is introduced.
- `Capabilities`: retain the three exact D extension blocks for strict pinned
  validation; the four C resource budgets are unchanged.
- C response validation is extracted into a common guarded codec without
  loosening headers, decoded limits, static errors or reset behavior.
- C intent/mutation/retained-state codecs support explicit `convert_legacy:true`.
  Ordinary authoring still cannot convert versions. Conversion validates the
  pinned preservation rules against the frozen base. `prepare` can require an
  exact observed base inside the writer transaction; D editors always use it.
  Repeated local reconciliation of the same already-resolved operation is
  idempotent only for that exact new operation and immutable intent.
- `SQLiteResourceStorage`: the original database path/schema/FULL/WAL behavior is
  unchanged. A private factory reuses chunked storage for a separate
  `portable-drafts-v1.sqlite` owner database, with separate path locks.
- B adds explicit history-ownership reservation/read-lease methods and an
  account-scoped portable-draft scan. Migration, tables, original records,
  occurrence order, duplicates, qualified-resume fencing and outbox are retained.
- `SessionStore`: the encrypted `sealed` profile format, key alias, quality enum
  and normal network choices remain unchanged. A shared per-storage owner and a
  separate nonsecret file fence serialize account writers and catalogue leases.
  The file contains only an opaque epoch, ciphertext digest and pending marker.
  It never contains the provider profile, token, endpoint or server credential.

New app components are explicitly isolated: catalogue bridge, mapping review
panel, history review bridge, future-only mix cache and quality-capability
inspection. They are not referenced by Application, MainActivity, PlaybackService,
DailyMixRepository, updater or provider stream resolution. Normal playback,
queue, library and existing Daily Mix execution remain on their existing paths.

## D1 mapping and candidate review

`MediaRef` preserves the provider/kind/id tuple, case and internal colons.
YouTube track IDs have 11 ASCII characters; Tido IDs use the pinned conservative
opaque grammar up to 240 characters. No bare-ID inference, URL ID, native-key
rewrite, record merging or occurrence deduplication occurs. Existing Tido API
request-boundary percent encoding is retained. Songs remain YouTube-only.

Mapping current records, independent cursor/serial/bootstrap/refresh state,
immutable pending request, attempts/timing and conflict archives live under
`phase-d/mapping/` in the partitioned C database. Lookup is a diagnostic, ordered
maximum-200 unique-reference request, not bootstrap. Journal pages commit with
the cursor and preserve revision gaps. Prepare/claim require current C and D
readiness. Claims/outcomes invalidate outstanding page tickets. Push revisions
never become cursors. Unmapping is a retained tombstone. Multiple sources may
point to the same target. Pending conflict/lost-response state is retained;
there is no silent rebase. Recovery is explicit, byte-stable and bounded by
attempt/backoff/cooldown policy. A new confirmed assertion archives a reviewed
terminal pending operation instead of overwriting uncertain work.

`MappingCandidateWorkflow` uses the injected catalogue only after user action.
It permits two maximum-300-character discovery queries and reserves a third
for fresh exact-target verification. There is no pagination, automatic matching
or bulk action. Exact tuples deduplicate search hits; alternate releases remain
separate. Credible full title/artist agreement ranks suggestions, album/duration
are soft clues, and version/clean/explicit differences are shown. Channel names
and placeholder titles are not credible artist identity. Scores are not shown
as confidence percentages and never confirm a recording.

The isolated panel shows original/candidate IDs, provenance, recording details,
observed mapping and retained conflict target. Clicking candidate text does not
confirm or play. Only a separate Use this recording / Remove mapping action can
prepare an assertion. Fresh verification must return the exact target and same
reviewed recording details. Cancelled/out-of-order/provider/server/mapping
changes invalidate results or final delivery. Confirmation/publication hold
provider and workflow owners through the C transaction and vault fence.

The actual `TidoApi` has search/children but no verified typed by-ID track lookup,
so the adapter uses a fresh bounded search, not a guessed endpoint. Search is not
an exhaustive catalogue claim or stream entitlement check. Epoch includes the
local instance and durable provider-account epoch; process restart or provider
account change requires fresh review of retained work.

`FutureOccurrenceResolver` returns an immutable future policy result only after
explicit mapping and catalogue checks. It preserves source/occurrence and binds
target/revision/provider epoch. It cannot open a stream, change current audio or
mutate a queue. Removed/unavailable/unresolved mappings have no source-ID or
stream-URL fallback.

## D2 immutable history

Typed v2 events preserve event and installation UUIDs, actual Tido track,
qualification UTC time, original heard time, positive observed duration or
explicit null and measured/legacy provenance. The tracker and B event writer
are not replaced. No recents-to-events, derived UUIDs, catalogue-duration
substitution, inferred credits or timestamp repair is introduced. Retained v1
wire events parse/replay without a provenance field; new enqueue accepts v2 only.

The B bridge requires explicit identity/ownership review and the exact current
revision. It reserves partition + exact wire payload durably in B *before*
entering C. A crash in between leaves a recoverable reservation. A subsequent B
writer lease validates that reservation and original record through C enqueue.
An event cannot be silently assigned to another account/generation or given a
new UUID. Proven retained legacy qualification uses null duration and its
original inputs; unsupported/ambiguous sources remain recoverable in B. No B
outbox row or original unowned record is deleted or automatically adopted.

`phase-d/history/` has an independent durable baseline, journal cursor, pending
append/delete, deletion reservation and conflict evidence. Pages and cursor
commit atomically; scrubbed earlier journal tombstones and later tombstones
cannot resurrect a contribution. Appends/deletes are at most 100 and appends
at most 256 KiB. Whole response validation precedes acknowledgement. Invalid
clock events remain retained and do not block valid work. Unknown deletion is
an explicit reservation; cache eviction never calls deletion. Conflicts stop
without changing UUID/payload; uncertainty requires explicit recovery and bounded
retry timing. No active export is used as bootstrap.

`HistoryCatalogueCache` is a separate typed local-only enrichment namespace.
Unhydrated events stay durable. `HistoryTaste` deduplicates contributions by
event UUID, not row count, and exposes at most a 1000-event scoring view without
retention loss. Same-looking genuine occurrences remain distinct. Deletion
removes future contributions. `IsolatedFutureMixes` owns a separate future-only
cache: relevant history, selection/profile and supplied local-input changes
invalidate that cache, not saved mixes, favourites, playlists or current playback.

## D3 portable profiles/preferences and privacy

V1 authoring is allowlisted and byte/rule/duplicate validated. Exact Tido artist
IDs and explicitly normalized genre labels affect future recommendations only.
All credited artist IDs are evaluated; exclusion wins, otherwise maximum ordinal
inclusion. Names never establish identity. Unsupported rules are ignored for
evaluation but retained unchanged with order/multiplicity; unsupported versions
and quarantine remain read-only. Missing/null active selection gives baseline
behavior. Clearing selection preserves unrelated metadata.

The durable portable-draft owner retains reviewed base/local fields, operation
UUID and revision. Replacements archive prior drafts. A reviewed reconciliation
creates a new child using a parent revision CAS; parent lineage is checked while
leased. Confirmation binds the displayed draft revision. Original base/local
and remote evidence remain available; no partial merge is written on overlap.
Explicitly edited top-level fields are atomic, including arrays/nested values;
missing differs from null and exact mathematical numbers use C's lossless
structural comparison. Disjoint safe changes require a new reviewed intent;
remote deletion/marker/unsupported version/overlap stops. Ordinary overwrite or
deletion of markers is forbidden. Explicit supported-profile deletion still uses
C CAS and the server's journaled implicit selection clear.

Legacy conversion preserves original fields/unknown values and unresolved labels,
adds no artist identities or legacy quality aliases, and sets only the pinned
conversion flag on the exact observed revision. Malformed/unrepresentable legacy
containers remain read-only; no shortened repair is invented.

Portable preferences never write encrypted `Profile.quality`. Quality planning
implements the exact pinned LOW/HIGH/LOSSLESS/HIRES candidate policy, intersects
advertised and supplied local capabilities, and limits format-only retries to
three distinct requests. Auth/network/entitlement/encryption/unknown failures
stop. Automatic/missing/unknown/immersive use the supported local request with
unsupported indication when appropriate; MAX is never a portable intent alias.
Actual format remains `QualityReport`.

**Actual adapter limitation:** current Tido stream resolution uses the stored
local quality and unclassified UserError failures. It has neither a per-call
portable-quality override nor a typed format-only retry signal. Therefore the
D adapter reports automatic portable resolution unsupported and only inspects
a plan; it does not guess errors or change production playback. The pure injected
retry policy is fully testable; any future provider adapter/activation needs
separate review. No Atmos/HiRes/lossless guarantee follows from a request label.

Sanitize reviews are eligible own current profile/preferences markers only,
nonce/revision bound and literally confirmed. A durable sending claim prevents
automatic replay on lost response. C refresh tickets are invalidated before and
after send; refresh + a new review are required after uncertainty/conflict.
Acknowledgement is not physical erasure or proof of old-backup/WAL cleanup.

Personal export validates the pinned active-only v2 projection, retains marker
positions and never bootstraps/imports from it. The full current account/dataset
is asserted, decoded bytes and structures are bounded, and own retained C drafts,
archives and supplied local draft-owner scope are scanned. Raw quarantine values
or sensitive draft paths are not emitted. Delivery holds local owners plus the
captured vault/state fence; account/draft changes cannot cross delivery. No local
provider profile, endpoint, stream, queue, device, updater or computed scores
are part of any wire authoring/export payload. Reserved-key scanning does not
claim to detect arbitrary secrets hidden in otherwise permitted string values.

## Ownership order, failure behavior and tests

Owner order: provider owner/file + workflow owner, B writer, or portable-draft
writer **before** C writer **before** server credential file/revision **before**
manager state. No provider/network operation occurs under these leases. Final
callbacks only read the already-held owner; they never reacquire a non-reentrant
vault. Independent writers/handles/processes are excluded by native SQLite/file
locks through commit. Same-thread reentrant writes fail closed.

Provider writes retain their encrypted format but stamp a durable pending marker
before SharedPreferences commit and complete the ciphertext digest afterwards.
A pending/mismatched stamp blocks D instead of trusting cached foreign-process
credentials. Normal provider reads do not add per-audio-request fence I/O.
Explicit provider clear can recover an incomplete stamp; no deferred token,
automatic provider login or server-credential change is used for recovery.

Pinned fixtures and blob hashes are in `contract/phase-d/PROVENANCE.json` plus
the accepted A/C provenance files. D directly exercises media identities,
15 qualification cases, 7 lossless int64 cases, 9 merge cases, 7 quality filters,
8 retry traces, 4 identity-rule cases and 30 reserved keys through production
helpers. The unmodified pinned Rust suite passed 45 tests; its 622 synthetic HTTP
captures were filtered to all 360 D-route captures. Capture provenance records
source/output hashes, guarded count and the untracked local dependency-lock hash (the build artifact was moved outside the read-only server checkout after testing).
Captured requests are not included: request binding is independently tested with
synthetic injected requests. Historical capture headers absent from old helpers
are synthesized only for codec tests and are not claimed as real guarded headers.

Local validation receipts are recorded below; exact-commit CI is reported on the review issues after push.
The Android HTTP captures are fixtures, not a live Android-to-server E test.
Physical-device key hardware, physical power loss, installed-user migration,
real-provider availability and E end-to-end acceptance remain outstanding.

## Reproducible synthetic validation

With a local JDK/SDK, run the normal workflow's app/foundation test/build/lint tasks
and `python3 -m unittest discover -s tools/tests -v`. Use only a disposable AVD.
Run existing app/storage regressions plus PhaseDSourceTest, ProviderFenceTest,
PhaseDUiTest and PhaseDStorageTest. The PhaseDRestartProbe requires explicit
phaseD seed/verify arguments; seeds wait after durable markers and must be
force-stopped by the controller, never counted as passing tests. Verification
uses the same fixture without clearing data. There are two new boundaries:
B ownership reservation before C enqueue; and C history sending + mapping/draft
retention. Existing B/C/playback process probes remain unchanged and separate.

No main merge, release/version promotion, operator deployment, public exposure,
real credentials/server/provider access or issue closure is authorized by this
candidate. Independent D acceptance is required before E.


## Validation receipt — Phase D candidate

Local final validation used JDK 21 and the disposable API 35 AVD
`phase_a_review` (`emulator-5580`, QEMU confirmed), with synthetic fixture data.
No existing personal installation or production service was used.

- JVM: **237 passed** (96 app, 141 foundation), zero failures/errors/skips in
  the final complete run. App/foundation build, lint and instrumentation APK
  compilation passed in the same run (`BUILD SUCCESSFUL`, 2m25s).
- Python tooling: **5 passed**; process-controller syntax checked.
- Native regular suites: **71 app + 15 foundation/storage passed**.
  Storage includes actual native SQLite transactions and Android Keystore.
- Restart controller: **8 successful verifications** (two D boundaries, existing
  B/C recovery and four existing playback stages), **4 held seeds deliberately
  terminated and excluded**. Total successful native executions: **94**.
- Pinned unmodified Rust: **45 passed**; **360 D-route response captures** from
  622 total captures exercised by Android production codecs. This is fixture
  validation, not Phase E end-to-end synchronization.

Reproduce forced-stop probes after installing the app and both instrumentation
APKs on an explicitly disposable AVD:

```sh
python3 tools/phase_d_process_probes.py \
  --adb .local-build/sdk/platform-tools/adb \
  --serial emulator-5580 --avd phase_a_review --confirm-fixture-only
```

Local receipts (ignored build output):
`phase-d-verified-validation.log`, `phase-d-python-tests.log`,
`phase-d-rust-tests.log` under `.local-build/`; app/storage logs
`phase-d-app-tests.txt`, `phase-d-final-storage-tests.txt` and process receipts
`phase-d-process-g7db0h47/` under `.local-build/phase-a-disposable/`.

One preceding full validation attempt failed in the unchanged
`FollowUpTest.actual503ZeroFollowUpNeverRetransmitsCredentialsOrMutations`:
its synthetic TLS server received `SocketException: Connection reset` while
reading the request, before the transmission-count assertion. The following
complete run passed, including that test. No replay protection, assertion or
timeout was changed; the cause of the reset is not established.

SHA-256 of the locally tested APKs (local signing, not release artifacts):

| APK | SHA-256 |
| --- | --- |
| App debug | `8c32ea94a4c11d967f0ee6719cd7000c47b0852bee75230393b3a4ccec9eec0b` |
| App instrumentation | `f5171d87584fcd0a989f097ba9e2dd797f05b4ce6680517715753dc02ab23e38` |
| Foundation instrumentation | `0009d7439745a6bd28c2ab68102c25b464f9fcae005ac32164de263d7c2475f3` |

CI compiles instrumentation but does not execute an emulator. Exact-commit CI
and independent review status belong to the submission on server issues #1–#6;
these local results do not self-accept Phase D or authorize Phase E.

Diff whitespace review: one trailing space is retained verbatim in pinned
`contract/phase-d/MEDIA_IDENTITY.md:13` to preserve its verified source blob/hash;
no authored production/test/tooling whitespace errors were reported.

## D1–D5 independent-review corrections

Review: [server #1 comment 7972052214](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-7972052214).
The corrections extend the existing D branch; parent is the reviewed `7a7a8e5`.
Pin, live-sync gates and production playback remain unchanged.

### D1 — restarted pending assertions

A new catalogue instance still invalidates old search/confirmation and cannot
reuse an old provider epoch. A fresh explicit `archivePending` review binds the
current server partition/account, provider epoch, source and exact pending
ID/state/bytes. It stops dispatch and archives the original ready/sending row
under a separate immutable abandonment receipt. The original request, base,
provider epoch, attempts, outcome and uncertainty survive. It does not replay
old credentials or claim that an uncertain remote request was cancelled.

Both states require a journal refresh after archival and then a new bounded
search, exact-target verification and explicit confirmation. Only that new
review may produce a new intent/base. An already in-flight request may still
have committed; a later conflict remains explicit. Same-epoch exact-byte retry
remains separate and cannot bypass catalogue ownership. The isolated panel adds
an explicit archive action with the unknown-outcome limitation.

Actual-provider-adapter restart probes now use the real `SessionStore` and
`IsolatedTidoCatalogue`, with only catalogue I/O injected synthetically. Ready
and sending fixtures are force-stopped with WAL open; a new process/adapter must
archive, refresh and re-review successfully. Stale provider-account reviews
reject, and the exact original archived row is checked after restart. No real
provider or server request is involved.

### D2 — all immutable B reservations

History source preparation and the held B source lease both resolve the existing
record, pending journal, immutable outbox and quarantine reservations. Unowned
sources additionally reject every existing destination reservation (even an
exact payload) in the reviewed target partition. Contradictory or ambiguous
restored surfaces fail before ownership/C enqueue. Legitimate same-owner exact
records/reservations can resume after a crash. The global D ownership marker is
an additional constraint, never a substitute for B's existing resolver.

No source row, original journal/outbox or quarantine is repaired/deleted. The
lease repeats the complete checks and excludes independent B writers through
C commit. Known-qualified legacy migration is distinguished by the retained
migration origin and original legacy payload; explicit review does not fabricate
those fields for an ambiguous restore. Legacy duration stays null.

### D3 — delete remains delete

Deletion drafts cannot enter ordinary field conflict reconciliation. A separate
`reviewDeletionConflict` requires affirmative confirmation of a newer eligible
live v1 profile and creates a new deletion child bound to that observed revision.
Parent revision CAS and C's exact current-base check remain mandatory. Stale,
tombstone, quarantine and unsupported-version cases reject. Original deletion,
remote conflict and child lineage remain retained after native reopen. Preparing
a deletion does not locally clear active selection; only the server's journaled
result can supply that change.

### D4 — complete generation review

Full pinned D-capable recovery now requires explicit `GenerationLocalEvidence`.
It cannot fall back to the C-only constructor. A genuinely C-only capability
subset still supports the accepted C recovery and rejects any retained D names.
The existing C-only regression cases explicitly declare that test-only subset;
shared pinned fixtures and their hashes are unchanged. New tests exercise the
complete pinned contract instead.

`LocalGenerationSources` holds one B writer snapshot across exact old/fresh
scopes, unowned history ownership reservations and relevant immutable B outbox
occurrence snapshots. `SQLiteGenerationEvidence` adds both generations' current
and archived portable drafts under the separate draft writer owner. The order
is B owner -> draft owner -> C old/fresh writer -> vault -> manager state. No old
credential is reactivated to read old drafts. These owners stay held through
actual commit/rollback; read callbacks cannot reacquire the vault.

Begin rejects pre-populated fresh D namespaces and fresh local ownership/draft
evidence before creating a stage. Promotion requires completed four C journals
AND both independent D mapping/history journals. D pagination remains bounded
per invocation and continues explicitly. Recovery projects/digests old/new D
remotes, pending/conflicts/archives, deletion reservations and ancillary D state,
plus the leased local evidence. Retained identities/pending state/privacy are
validated before display; unknown or malformed D namespaces fail closed.
Review evidence and D state are bounded to 20 MiB; over-budget reviews stop with
original data retained. This is a review bound, not a storage-retention cap.

Old D work stays frozen and byte-preserved: no automatic reissue, adoption,
reassignment, cursor conversion or copied pending work in the new generation.
Any changed old/new partition or local evidence invalidates the exact stage
review/digest; a new explicit review is required. Native reopen and independent
local-owner contention tests complement existing accepted C vault fences.

### D5 — complete retained occurrence scan

B draft scans now stream the full relevant account outbox record AND normalized
`outbox_entries` payloads in immutable occurrence order. Cleaning a current row
does not erase its older immutable draft from the scan. Queue/recents remain
local, and unrelated scopes are excluded. B bounds the scan incrementally and
fails closed before building unbounded retained data.

Export requires `CompositeAccountDraftEvidence`: both B and the portable-draft
owner are mandatory, including when empty. It leases B -> portable drafts -> C
through final vault checks and synchronous delivery. No caller can accidentally
supply the B-only adapter to the export API. Nested reserved members in entries
block delivery without displaying values or paths. Tests cover library/playlist
entries, historical snapshots, clean and foreign scopes, portable owner edits
and B edits during the unchanged backing-file-lock wait.

### Correction validation receipt

- **243 JVM passed**: 96 app + 147 foundation, zero failures/errors/skips.
  Six new JVM correction methods cover both pending states, stale account/state,
  full-contract recovery admission, D pagination/evidence/digest validation and
  local-owner serialization. Existing shared fixtures and 360 captured response
  codec tests remain in that suite.
- **5 Python tests passed**, controller syntax checked.
- Complete app/foundation test/build/lint/instrumentation compilation passed:
  `.local-build/phase-d-corrections-reviewed-build.log` (1m36s).
  Final added native assertions compiled/linted successfully in
  `.local-build/phase-d-corrections-native-final-build.log` (41s).
- Disposable API35 QEMU `phase_a_review`: **78 app + 18 foundation/storage passed**.
  The ten new native methods cover source/destination reservation matrices,
  post-reservation contradiction and exact crash resume, actual legacy migration
  versus missing provenance, occurrence archives/scope isolation, both writer
  owners across final file-fence waits, deletion conflict/reopen and D-aware
  generation recovery/admission/reopen.
- Controller: **10 successful fresh-process/playback verifications**;
  **6 held seeds deliberately stopped and excluded**. Includes both new real
  adapter ready/sending recovery probes, the previous D boundaries and accepted
  B/C/playback probes. Total successful native executions: **106**.
- Logs: `.local-build/phase-a-disposable/phase-d-corrections-app.txt`,
  `phase-d-corrections-storage.txt`, `phase-d-process-vnqhz7tw/`;
  Python: `.local-build/phase-d-corrections-python.log`.

Validation attempts: an initial restricted-environment invocation could not start
Gradle's local lock networking. After running with the required local networking,
an intermediate C fault-injection regression detected extra begin-time evidence
reads. C-only staging retains its accepted begin behavior; D staging explicitly
leases/validates its fresh external evidence. The original fault assertion and
all final C freshness/401/vault regressions pass. No final native/JVM test failure,
assertion weakening, timeout increase or durability reduction is claimed/hidden.
No new Rust execution is claimed: pinned Rust/capture provenance above is retained,
and its response fixtures run again through the final Android codecs.

Locally tested APK SHA-256 (synthetic debug signing, not release artifacts):

| APK | SHA-256 |
| --- | --- |
| App debug | `c16621d64722ae84e74cc49117b50d9cc71d1924b02ecbe0193440ebd52e7b1b` |
| App instrumentation | `719d1c6715b9d3edbe697970e1fe4c110fd9dd96717e38cf33878f5a7199a59c` |
| Foundation instrumentation | `ae7abaf808cc718c851696ef0bb658ada0acf102a639021e6dbbbbcf73001cac` |

Auth/session manager gates, pinned fixtures, provider authentication, playback,
production Daily Mix and server runtime were not changed. No live synchronization,
Phase E, actual user data, deployment, public exposure, merge, release or issue
closure. Physical-device/power-loss/real-migration evidence remains outstanding.
Exact-commit CI and acceptance-review links are posted after push; no self-acceptance.
