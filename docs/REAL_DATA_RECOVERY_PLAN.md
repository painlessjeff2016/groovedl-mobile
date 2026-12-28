# Real-data recovery implementation plan (proposal; not a runtime change)

Status: awaiting independent scope/contract acceptance. Server stays pinned to
fe5ed58 (0.4.5-draft). No existing installation or production data is an input to
this work. This plan does not authorize live synchronization, cross-generation
replay, deployment or a personal-data migration. The main-session physical pilot
is synthetic-only and requires its own exact device/endpoint/artifact approval.

## Existing boundaries to preserve

- B owns transactional music records, ordered duplicate occurrences, immutable
  history reservations, outbox IDs, archive source chunks and explicit ownership
  in `LocalMusicDatabase.kt`. Do not derive ownership from the signed-in account.
- C/D owns transport records, remote projections, cursors, wire/partial outcomes,
  quarantine and resolution state through `SQLiteResourceStorage` and the
  accepted session/resource commit fences. Provider authentication is separate.
- `IsolatedHistorySource.kt` supplies scoped native B evidence through
  `withGenerationSources`. `GenerationRecovery.kt` combines evidence leases,
  exact partition/version checks and final resource transaction admission.
- Accepted F/G recovery retains original old-generation evidence and consent
  frozen. Fresh B remains empty and dispatch off. `product-retention-review`
  currently blocks a subsequent generation; archive version 1 lacks the version
  2 occurrence proof. Existing 20 MiB review guards fail closed. Preserve these
  guards until their replacements have independently passed acceptance.
- Preserve exact JSON numbers/opaque metadata, stable IDs, duplicate ordering,
  immutable source hashes and reserved-key quarantine. Never raise the wire
  budget, reintroduce the 500-record limit, evict evidence, guess provenance,
  copy consent or automatically resend old writes to make recovery appear to work.

## Proposed implementation order and review gates

Each milestone needs its own reviewed specification, focused feature branch,
synthetic failure/concurrency tests and exact-commit CI. Do not combine all four
into an unreviewable storage rewrite. No milestone changes the public/live gate.

### R1 — typed inventory and legacy audit, with safe export

Detailed proposal: [R1 inventory and safe audit export specification](REAL_DATA_RECOVERY_R1_SPEC.md).
It remains a draft requiring independent scope/contract acceptance before runtime work.

Add a read-only, account/origin/deployment/generation-scoped inventory model over
B source archives and C/D resource evidence. Classify each item as proven,
legacy-unproven, missing, corrupt, quarantined or foreign; retain unknown fields
and original bytes/hash, and report reasons without exposing raw payloads.

Version 1 archives must not be rewritten as version 2. Provide explicit audit and
safe export for unproven records; require independently verifiable occurrence,
parent and ownership evidence before offering any later copy action. If proof
cannot be established, retaining frozen evidence is the supported result. A
new copy must receive new operation/occurrence IDs and explicit ownership, never
masquerade as an old acknowledged event; that copy path is outside this plan's
initial retain-only scope and needs separate acceptance.

Export a versioned local recovery bundle through an app-private staging file and
an explicit owner-chosen destination. Include partition identity, typed record
counts, original archive hash, safe projection hash, omitted/quarantined field
counts, and format/schema versions. Provider/server credentials, raw HTTP,
stream URLs and sensitive metadata never enter the bundle. Immutable originals
remain local/private; safe projections are labelled as projections, not falsely
claimed to reproduce original bytes. Resume/cancel/write failure leaves originals
and any previous completed export intact. Do not attach raw bundles to GitHub.

Acceptance: ordered duplicates, stable playlist/history/outbox IDs, Unicode,
lossless int64/opaque JSON, archive versions 1/2, missing/foreign/tampered evidence,
quarantine on current/history/conflict surfaces, offline/restart, stale identity
and delayed same-account export. Compare before/after source/journal/reservation
hashes. No local or remote mutation during inventory/export.

### R2 — complete multi-generation retained ancestry

Specify a versioned local retention manifest linking exact account/deployment
partitions and immutable prior review/source hashes. Inventory all reachable
ancestors, including reservations, B decision child/parent occurrences, C source
links, D mappings/history/portable drafts, wire acknowledgements/partial outcomes
and old consent. Reject cycles, missing parents, cross-account/deployment links,
ambiguous sources, duplicate identities and unsupported manifest versions.

A new generation is a new branch of retained evidence, not permission to adopt
an ancestor. Old partitions and manifests remain frozen and immutable. Review
must enumerate every selected evidence key; final promotion rechecks the exact
ancestry and B/C/D versions under the established lease/commit lock order. Fresh
B stays empty/default-off, all ancestor intents retain their IDs and remain
non-dispatchable. Never delete an ancestor after promotion.

Any new B table/index or database version needs a documented transactional,
non-destructive migration and old-reader refusal behavior. Prefer an additive
versioned manifest using the accepted storage interfaces where sufficient; do
not assume that a generic opaque record bypasses schema/version review.

Acceptance: three or more sequential restore/rotation cycles, reused revision
numbers, restart at each durable boundary, duplicate/history reservations,
legacy-unproven ancestors, cycle/missing/corrupt links, concurrent native edits,
account/logout transitions and final-storage-wait races. Rejection changes no
journal, consent, archive or pending wire; successful retain-only promotion
never creates a network mutation or fresh B record.

### R3 — bounded large-evidence snapshots and streaming audit/export

Replace monolithic local review materialization with a versioned immutable
snapshot manifest plus bounded chunks. Propose explicit independent limits for
chunk size, depth, record size, staging disk usage and total retained evidence;
these are not new record-count caps. Keep the server's 20 MiB response budget
unchanged. Do not split a protected wire request to bypass its semantics.

Create the snapshot under a consistent B/C/D version/identity binding, retain
chunk lengths/hashes and stable record/occurrence ordering, then stream the
immutable snapshot for UI/export. A partially created snapshot is not a review.
A completed snapshot is not final commit authorization: recheck source versions,
account/auth epoch, dataset and evidence digest under accepted leases before
any promotion. Do not hold an unfenced multi-page live database view or a
long-running UI-thread lock. Specify lock order and crash-recovery journal
before implementation; B and resource SQLite files are not one atomic database.

On interruption, low space, malformed chunk, unsupported format or cancellation,
retain originals and freeze promotion. Cleanup may remove only this operation's
uncommitted temporary chunks after proving they are not referenced by any
accepted manifest. No removal of archived evidence, reservations or older
completed exports. A safe bounded export may succeed even when interactive
review is too large; that must not imply recovery acceptance.

Acceptance: evidence exceeding 20 MiB, large single records/duplicate playlists,
chunk reorder/truncation/tamper, cancellation, restart, simulated write/fsync/rename
failure and low space, concurrent edits and account/dataset changes. Demonstrate
bounded memory and complete byte/hash coverage. Keep exact numeric equality and
all accepted freshness/rollback regressions.

### R4 — normal recovery UI with explicit retain-only decisions

Show the frozen identity, cause and inventory coverage, unsupported legacy or
ancestry reasons, and what remains local. Offer safe same-account export and
Disconnect and retain data first. Only a fully proven, current review may offer
explicit retain-only promotion; the UI must state that fresh consent is off and
old pending writes will not be replayed. Do not show unsupported Keep local,
merge or import actions as working recovery features.

Bind screen actions and asynchronous export completions to immutable account,
dataset, auth-attempt/epoch, review digest and version context. An account switch
must not disclose another account's drafts or discard newer evidence. Handle
rotation/background/offline/restart without automatic activation. Do not make
Android accessibility labels or screenshots contain tokens/raw private records.

Acceptance: actual UI tests for stale previews, account switches during delayed
exports, cancellation, offline and process restart, final-commit races, unknown
metadata/quarantine and large inventories. Confirm fresh consent stays off and
normal playback/provider login/Daily Mix/local ownership behavior is unchanged.

## Server/shared-contract questions to settle before runtime work

1. Local recovery-bundle format/version and safe projection semantics are distinct
   from accepted server personal export v2; do not reuse its name or claim server
   import support. Any server API/export schema extension requires server-owner
   review and new shared fixtures first. No server change is currently assumed.
2. Specify legacy proof sources and what can never be proven. No auto-conversion
   of historical event qualification provenance or imported provider IDs.
3. Accept retention ancestry and paged snapshot formats, complete source inventory,
   exact JSON hashing/ordering and failure/locking rules before relaxing guards.
4. Define safe device validation: do not remove the main phone's screen lock,
   destructively invalidate shared keys or induce abrupt power loss. Report
   unperformed cases NOT_RUN rather than inferring them from emulator evidence.

## Release and real-data GO requirements

Independent acceptance of R1–R4 and shared-contract decisions, complete synthetic
regressions/CI, reviewed safe hardware export/restart/storage recovery checks,
and an owner-approved backup/rollback plan for the existing installation are
required before any real-data migration. Verify backup readability and signer /
package upgrade compatibility without clearing, uninstalling or downgrading.
Do not read production data merely to design the migration. Physical synthetic
pilot acceptance alone is not real-data or live synchronization acceptance.
