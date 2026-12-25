# Phase F — manual favourites product candidate

Authorized handoff: [issue #1](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-8018606212).
Branch `feature/0.9.0-phase-f-product-integration`, from accepted Android
`0b0969385ac6dbb386ef5a78325a44f53aa70ba9`. Server remains exactly
`24ba7894049c2684775121bd0989be40372f3b49`, 0.8.9-alpha.6 / 0.4.5-draft.

## Actual product composition

Settings → Synchronization opens `ServerSyncUi` in MainActivity. The library has
an Account favourites entry, separate from the original device favourites.
`GrooveApplication.synchronization` is lazy: startup, provider login, navigation,
playback and lifecycle callbacks do not instantiate it unless the user opened
synchronization. Construction performs no network operation. Connection is an
independent HTTPS discovery → reviewed deployment → explicit server login. The
password is not saved in view state or settings; only accepted A's independent
Keystore-backed vault persists its issued server credential. Provider auth is
untouched. Startup remains frozen, and fresh explicit login is available.

Opt-in defaults off and is partition-specific. A login performs no adoption,
resource bootstrap, upload or projection. Changing opt-in, stop, disconnect and
leaving the foreground invalidate the manual operation epoch. Queued UI actions,
confirmation dialogs and previews carry that epoch; an old queued action cannot
start after Stop. Ownership reviews also capture the exact partition, source,
destination, consent checkpoint and occurrences, including an empty destination.
Discovery continuations are request/dialog/epoch fenced. Disconnect immediately stops resource work and blocks new UI work while its
offline A logout job runs. Completion is reported only after A confirms durable
disable; failures retain a visible recovery action. An already in-flight
authentication request may complete after a panel closes, but no resource work
follows automatically. Disconnect uses A's
durable disable and preserves B/C records and remote state; retry local disconnect
is available even without active identity. Retained accounts are visible read-only.

The production factory **always calls the unchanged unconditional public
`manager.resourceAccess()` gate**. Normal APKs offer honest unavailable status,
identity/consent/local inventory/recovery UI but cannot obtain live resource
access. There is no debug preference, alternate endpoint, reflection, trust
injection or readiness bypass in app/main. `liveSynchronizationAllowed` and
server `mobile_sync_ready` stay false. The injected ResourceAccess dependency is
supplied only by instrumentation through accepted E's internal seam. It does not
create an alternate release credential-to-access factory.

## Storage, ownership and projection

B remains the only local music database. Product consent, reconciled baseline and
confirmation checkpoints live in B's existing meta namespace, atomically chunked
at 64 KiB with a checksum, avoiding CursorWindow and 500-record limits. A 32 MiB
checkpoint safety budget rejects the whole operation without truncation. Source
and preview reads have the same aggregate byte safety budget; C evidence is
hashed incrementally and retained-wire parsing is budgeted before materializing
unbounded snapshots. Oversized or corrupt data stays retained and blocked; no
implicit compaction or record eviction occurs. Missing headers, orphaned chunks,
incorrect checksums and contradictory chunk sets cannot be treated as empty
state. Very large retained histories require a separately reviewed archive or
paging workflow; this is an explicit pilot limitation, not a storage record cap. Original
migration sources, entries, immutable outbox snapshots and history reservations
are not removed. No parallel music/sync database was introduced.

Whole-source adoption and individual copying require the exact source snapshot,
destination partition, consent and explicit confirmation. Copy is local only;
normal release readiness currently blocks admission before adoption. Original
unowned data stays intact. Individual copies refuse an existing identity/occurrence
and require structured provider identity. Account edits create the existing B
outbox snapshots. Removal is a revision-CAS B edit rather than a read/toggle race.

C's actual ResourceEngine owns journal/cursor/CAS/batching/retry/uncertainty. Its
accepted bootstrap prerequisite reads all **four C journals**; only favourites
can be dispatched or materialized by this product component. Mapping, history,
playlists, profile, portable quality and provider playback dispatch stay disabled.
No timer, Worker, service or automatic resume is installed. A user action is
single-flight, with 64-page and at most 16-batch step budgets. Preparation is
limited to the selected step (at most 1,600 favourites); the UI explicitly shows
next-step versus total counts and marks remaining entries for later manual
review. Whole collections are never silently truncated. Tests reduce the
constructor budget to one batch to verify multiple reviewed steps; no user
preference or readiness override controls it. Reaching a budget retains
pending work and requires another review; no collection cap or truncated import.

A fresh preview binds the operation epoch, partition, exact B record/occurrences/checkpoint, C
partition version and digest, current remote records, exact retained wire intents
and operation UUID. UI shows exact aggregate counts, paginated key/value/revision
review, removals, unsupported/duplicate/quarantine/conflict states and separate
projection/upload/recovery confirmation. Old previews are rejected after edits.
The complete reviewed operation plan is durable before preparation; per-item UUIDv4
intents are retained before C enqueue. No raw opaque metadata is rendered/logged.

B source owner → C writer → credential backing revision → manager state remains
the commit order. A B owner wrapper surrounds each C claim/ack/pull transaction;
source/consent changes while a request is in flight reject the acknowledgement.
Network calls occur after releasing B/C leases. Stop fences before a new exchange
and after an in-flight response, leaving its actual outcome uncertain, never
claiming cancellation undid a commit. Resumption is explicit, same-partition,
exact-payload and bounded; backoff/conflict is not reported as success. Auth401,
origin/account change and reset use the accepted A/C freeze behavior.

Projection is a separate fresh confirmation after push/journal refresh. It CASes
B and validates C under the vault fence, applies only reviewed eligible entries,
and writes rows plus baseline atomically without creating a local outbox echo.
Projection uses existing occurrence IDs/order and preserves local duration,
artwork, album/artist references and opaque metadata when changing understood
remote fields. Unchanged rows do not gain a revision or lose their current B
source operation. Other local data/metadata is retained. There is no deletion by absence. A removal needs a remote tombstone or
an explicit owned edit against the reviewed baseline. Concurrent changes are
blocked; partial projection does not advance a blocked key's base. Explicit
per-key keep-local prepares a newly reviewed CAS/reconciliation, not a blind
retry. Use-server explicitly replaces/removes a supported account value; uncertain
or unresolved requests must be recovered first. Unsupported generation recovery
is visibly blocked pending complete six-journal/operator review, not auto-promoted.

## Conservative identity/metadata convention

TidoApi's typed catalogue boundary adds `groovedl_media_v1` with the complete
MediaRef tuple to new track/artist/album rows, preserving all original opaque
metadata. This does not change IDs, playback or provider requests. Legacy bare
IDs, unmarked imports and duplicate identities remain local and blocked; no
provider guessing, title matching or YouTube→Tido rewriting occurs. A user can
explicitly copy a provider-qualified catalogue favourite instead, including
selected artist/album source collections. The marker is a structured identity
claim, not a provider signature, entitlement or availability proof. Imported
claims still need affirmative per-destination/per-key review. The original
legacy occurrence is retained.

For first-party favourites the generic contract's open metadata extension is:

```json
{"title":"Example","groovedl_mobile":{"version":1,"media":{"provider":"tido","kind":"track","id":"radio:Case:opaque"},"artist":"Example artist","album":"Example album"}}
```

Its key is `tido:<kind>:<opaque id>`, validated against the explicit tuple and
contract key limit. This is an app convention, not a change to server runtime or
schema. Remote records with another convention/version/unknown fields are
retained and blocked, never silently converted. Wire metadata is deliberately
minimal: artwork URLs, provider/stream settings and arbitrary local opaque fields
are not copied. Originals stay in B/outbox. Projection preserves existing local
opaque/artwork data and original occurrence IDs; a new remote row contains only
the understood supported fields. Reserved local metadata blocks admission.
Independent review must approve this convention before a coordinated activation.

## Reproduction and evidence

When F is requested, the runner provisions **separate E and F server pairs**:
E uses localhost TLS18443/18444 → Rust18871/18872, F uses TLS18445/18446 →
Rust18873/18874. All four runtimes have separate synthetic DB/deployment roots;
the same ephemeral trusted CA still validates localhost normally. Test commands
and process-boundary assertions are explicitly pair-scoped. This prevents E's
intentional quota/int64 exhaustion from poisoning an unrelated F account setup;
no quota is cleared, bypassed or weakened. Default E-only operation still uses
the original pair.

Use the accepted E runner with `--phase-f --pilot-smoke --rust-tests --schema-tests --regressions`
in addition to its documented explicit disposable SDK/JDK/source/AVD arguments.
`--phase-f-only` skips E methods for development iteration and is **not** full
acceptance evidence. `--phase-f-method` explicitly filters a single UI method
for development; the receipt labels these runs as development-only. Actual product tests use the same Settings UI component,
real Android storage/manager/dispatcher and actual pinned HTTPS Rust runtime;
provider catalogues and all accounts/data are synthetic. Screenshot capture is
of synthetic account favourites only. Exact-head results, failures/flakes,
endpoint/status inventory, APK/tool hashes and cleanup are submitted on #1;
CI build/JVM/lint/tooling/compilation is separate from local native execution.

Earlier development attempts: two lint analyses encountered Kotlin FIR internal
ClassCastException while source files were being edited during analysis; a
subsequent clean sequential run is required, with no suppression of lint. The
first Phase-F-only fixture run failed before any product method because its
optional counter assumed preceding E methods; initialization was corrected and
private fixture cleanup succeeded. The first actual seven-method run had five
failures: repeated send/resume needed the accepted C journal refresh after every
acknowledgement; UI lookup needed Android capitalization/hint-property handling;
and the test fault remained armed during its own rollback verification. These
were corrected without weakening production guards. A targeted UI run then
reached sign-in but failed its hint lookup; it now waits for explicit hint nodes.
Another nine-method development run passed eight methods, including the large
collection, but hit a null accessibility window in a fixed-delay screenshot/UI
assertion. It now waits for the expected window state without weakening checks.
A subsequent development run passed all ten product methods and the real
process verifier, with 579 socket responses schema-validated; final byte-budget
and bounded-step assertions are included in the exact-head acceptance run.
The first combined candidate run at bf25347 passed E8, then F correctly received
429 when registering on E's deliberately exhausted secondary server. The fix
is suite isolation into separate disposable pairs, not resetting quotas, waiting
out assertions, mocking a success or modifying accepted handlers.
No failed or filtered attempt is full acceptance evidence.

The separate `pilot` build has its own application ID and label, manual-only
updates and unchanged live resource gate. CI compiles/artifacts this candidate
separately. It cannot upgrade or read the personal package; nothing is installed
on physical hardware in F.

See [physical-device pilot plan](PHASE_F_PILOT.md). This is a product-integration
candidate, not release/production acceptance or authorization to install on an
existing phone, migrate a real library, deploy, expose a server or enable sync.

## UI evidence and activation disposition

![Synthetic account favourites](evidence/phase-f-favourites.png)

Unedited synthetic UI capture from development run `phase-e-g0i0rlw7`. It shows
the actual Settings component and actual account-owned library projection; no
real account, artwork, credentials or provider data. It is illustrative UI
evidence, not a claim that this development screenshot is the final-head run.
Final-head instrumentation drives discovery/login/opt-in/adoption/preview/upload/
projection and actual429 cooldown UI, plus cold pilot launches and native probes.

[Separate activation proposal](PHASE_F_ACTIVATION_PROPOSAL.md) is submitted for
review only. No proposed capability or resource-access factory is implemented.

## F1/F2 correction — explicit decisions and B-owned lineage

Each confirmed key-level decision first commits an immutable B outbox child with
collection `reconciliation`, current native occurrence snapshot, source revision,
parent owned edit (nullable when there has never been an owned local edit), exact
review/key/choice and a SHA-256 reference to chunked original evidence. The B
archive retains the partition, original local record, consent/baseline, all reviewed
C wire/base/local/server evidence and C digest. Existing B edits and source files
are never rewritten. The child is not a music edit or an automatically dispatched
collection. Its identity is generated once and indexed by scoped review/choice/key;
repeating an interrupted preparation uses that exact child. B commits before C,
under the original B → C → vault/state order. Failure can leave an auditable B
child awaiting review, never a C intent without its durable B source. No network
runs under these leases. Evidence budget failures retain everything and block.

Keep-local uses the child's stable UUID as both C operation and canonical
`source_operation`; `source/<child>/<key>` therefore points to that exact C wire.
The child links to the original owned edit instead of colliding with the original
edit's existing source mapping. A B owner validates the child, its evidence hash,
parent, current occurrences and consent through C preparation/reconciliation.
Original conflicting wires remain unchanged except their accepted `resolved_by`
link. C's existing wire/base/retry/ack machinery remains unchanged.

Use-server is deliberately a **non-mutating local decision**, not a replacement
server write. Under the reviewed B child lease and C/vault/state fence it retains
the exact conflicted wire, adds `resolved_by=<B child UUID>` and a separate
`phase-f/accepted-server/<child>` record containing exact key, server record and
review. In this case `resolved_by` identifies that B decision, not a newly queued
wire; the companion decision record makes the distinction explicit. No source
mapping or fake wire is invented for a decision that does not upload anything.
Only an eligible, explicitly confirmed current server value/tombstone is then
projected with the unchanged transactional B projection/baseline mechanism and
no echo outbox. Other unresolved keys remain blocked; their baseline is not
advanced. Pending/sending/stopped requests cannot be discarded this way and their
UI does not offer a doomed resolution action. Quarantine/unknown rows stay blocked.

These two databases do not pretend to share one distributed transaction. A crash
after B child creation leaves a retained unprepared decision; a crash after C's
accept-server decision but before B projection leaves the original B value and
archived decision. Neither automatically resumes. A fresh explicit review can
complete the current server projection, retaining previous decisions; stale
confirmations are rejected. Concurrent changes to B, C, account, generation,
consent or operation epoch reject the transition/projection rather than overwrite
new evidence. All physical/deployment/readiness gates remain unchanged.

Correction development checks: the first build caught an inaccessible internal
partition serializer; explicit public partition fields fixed compilation without
changing the shared API. The first targeted conflict test correctly failed
because the synthetic proxy's pre-request `hold` option did not forward a request
at all; it was not an application conflict. A dedicated Python regression now
proves hold-before-forward and exactly one forwarding after release. The actual
two-client conflict/deletion/child-lineage/replay method subsequently passed
(70.175 seconds, development-filtered run only). Final exact-commit full-suite
results are submitted separately on issue #1; partial development runs are not
acceptance evidence.

The final decision CAS also compares the reviewed wire/remote values with native
C originals (not just the version/hash). Accept-server archives the native wire
inside that transaction. A caller-altered preview cannot substitute evidence or
turn a conflict into an apparent acknowledgement; the new actual-conflict test
asserts rejection before any B child is committed.
