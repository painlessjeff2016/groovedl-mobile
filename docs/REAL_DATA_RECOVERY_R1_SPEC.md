# R1 typed inventory and safe audit export — draft specification

Status: proposal for independent scope/contract review, not accepted runtime.
Parent scope: [real-data recovery plan](REAL_DATA_RECOVERY_PLAN.md). Server pin
remains `fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb`. No server API or database
migration is proposed. No production database, installed application, provider
credential or personal music record may be read to prepare or test this draft.

R1 inventories retained evidence and exports a safe audit projection. It cannot
recover/import music, promote a generation, copy old operations, modify consent,
activate dispatch, clear storage, rotate credentials or migrate an installation.
The existing retention/legacy/20 MiB guards remain in force. R2–R4, real-data
approval, physical approval and live-sync approval remain separate gates.

## Proposed contracts

Names below describe proposed types, not implemented classes or accepted schemas.

| Type | Required meaning |
| --- | --- |
| InventoryContext | Exact origin, local owner/account partition, deployment, generation, auth attempt/epoch, B source version, C/D resource version, archive format and immutable source digest. |
| SourceDescriptor | Owning subsystem, record kind, immutable private source reference, original byte length/digest, version, parent/occurrence/ownership proof references. Never infer owner from current login. |
| InventoryEntry | Source descriptor, one primary classification, complete reason-code set, proof coverage and safe projection descriptor. Raw bytes remain private and unchanged. |
| InventoryResult | Bound context, deterministic ordered entries, typed counts, source coverage, completeness flag, blockers and inventory digest. Incomplete is not empty or successful. |
| AuditExportIntent | Explicit user choice, immutable InventoryContext/digest and destination grant, operation ID, format version and cancellation state. No authentication token is captured. |

Read B archives/occurrences/history reservations/outbox/source chunks through
their owning snapshot API and C/D transport/projections/cursors/wire outcomes/
quarantine/resolution evidence through their owning resource snapshot API.
`LocalMusicDatabase.kt`, `IsolatedHistorySource.kt`, `GenerationRecovery.kt` and
the resource storage contracts remain the authorities for leases/admission.
Implementation must first map each descriptor to a real accepted read API and
document its version token/lock lifetime; it must not invent direct SQLite reads
or a fictitious transaction spanning the two databases.

## Classification and coverage

| Primary classification | Rule |
| --- | --- |
| foreign | Owner/origin/deployment scope contradicts the requested context. Show aggregate reason only; exclude payload and identifiers from this account's view/export. |
| corrupt | Required evidence is malformed, ambiguous, digest-mismatched or has conflicting identity/parent/occurrence proof. Do not repair it. |
| missing | A required referenced source or proof is absent. Preserve the referring record. |
| quarantined | Accepted resource rules quarantine this item or a dependent field; no automatic promotion. |
| legacy-unproven | Available legacy bytes do not establish every required ownership/occurrence/parent fact, including archive v1 without v2 proof. |
| proven | All required facts are verified within the exact context and source versions; this permits inventory only. |

Evaluate in the listed order for the primary label; retain all applicable reason
codes privately so classification never erases a second defect. Unknown archive
formats are `corrupt/unsupported-format`, not best-effort decoded. Unknown JSON
fields remain in immutable original bytes and receive an explicit export omission
reason. A source read error or budget exhaustion sets `complete=false` and blocks
completed export; never report a truncated inventory as complete. R1 must not
raise the current size limit or add a new record-count limit.

Order by stable source/record/occurrence keys from accepted storage contracts,
without deduplicating equal tracks, playlist entries, history or child operations.
Record identity is not a display title or provider ID. Preserve all original
operation IDs and evidence locally. Parse numbers with exact integer/JSON support;
never round int64 values through floating point. Opaque JSON is not normalized
back into the original archive, and v1 is never rewritten or relabelled v2.

## Snapshot, freshness and cancellation

1. Capture identity/auth epoch and acquire existing scoped source evidence leases
   in the accepted order. Snapshot both subsystem version tokens and hashes.
2. Enumerate only that immutable evidence view within current budgets. If one
   subsystem cannot provide a stable view, return blocked/incomplete.
3. Before showing/exporting a result, recheck identity, auth epoch, both versions,
   archive digests and quarantine revisions under the owning admission APIs.
   Do not hold UI-thread locks or perform filesystem I/O while holding DB locks.
4. A changed account, logout, dataset, source version or restarted process makes
   the intent stale. Cancel pending work and require a new review; do not silently
   rebind even when the user signs back into the same account.
5. Inventory/export must never mark records reviewed, acknowledged, consumed,
   dispatched or promoted. Cleanup may remove only this operation's uncommitted
   temporary files; originals, reservations and completed exports remain intact.

## Proposed audit bundle v1

This is a local audit format, distinct from server personal export v2 and from a
restorable backup. Initial projection is metadata-minimized: format version,
random export ID, source format versions, typed counts, byte lengths/digests,
coverage flags, stable reason codes and bundle-local opaque entry/parent labels.
The private inventory retains exact identities; the shared projection contains a
digest of its context, not raw account names, origin, device IDs or local paths.
Include original archive digest and safe projection digest separately. A digest
is an integrity check, not proof of provenance or permission to import.

No track title/artist, account/provider identifiers, arbitrary metadata value,
stream URL, token, password, cookie, raw HTTP, vault, database page or raw archive
enters v1. Unknown/unsafe fields contribute typed omission/quarantine counts only.
Labels preserve duplicate/parent structure within this export without exposing
stable private record IDs. The original local bytes stay available to a later,
separately approved recovery path. Do not claim this audit projection can restore
the original data. Any richer user-data export requires separate schema review.

Write the candidate only to a mode-0600 app-private staging file; serialize with
an explicitly versioned deterministic UTF-8/number/order convention and compute
length/digest after flush/fsync. Recheck freshness before handing bytes to the
owner-selected document destination. Do not request broad filesystem access.

Android document providers do not guarantee atomic replace, fsync or rollback.
Use a newly created destination, never overwrite an existing completed export.
On cancellation, provider/write/close/readback error or account change, keep all
originals and prior exports. Best-effort delete only the newly created partial
document when its ownership is proved; otherwise report PARTIAL_DESTINATION and
its owner-visible location, never COMPLETED. A stale export already delivered
cannot be recalled; suppress its UI attachment in the new account and record the
outcome privately. Do not promise that cancellation undoes external writes.

Completion requires verified staged length/digest, successful destination close
and readback length/digest where the provider supports it, plus the final context
check. If readback cannot be established, use WRITTEN_UNVERIFIED instead of
verified completion. Retain no destination credentials in audit state.

## Synthetic acceptance matrix

| Area | Required evidence |
| --- | --- |
| Coverage | Every B/C/D evidence kind; empty, v1/v2, unsupported, missing, corrupt, foreign, quarantined and mixed reasons. Complete counts reconcile without dropping duplicates. |
| Identity | Same account/different origin or generation, account/logout/epoch change, delayed same-account completion, stale B or resource version, source hash drift. No cross-account disclosure. |
| Fidelity | Ordered duplicates, child/parent lineage, stable history/outbox reservations, Unicode, int64 extremes, opaque/unknown JSON. Original bytes/hashes and ownership remain unchanged. |
| Side effects | Compare domain source/journal/reservation/consent/transport hashes before and after success/failure. Zero server requests, outbox dispatch, fresh B records, schema updates or promotions. Only explicit temporary/export files may change. |
| Destination | Cancel/restart, low disk, partial write, close/fsync/readback failure, tampered candidate, unsupported provider semantics and existing destination. Prior completed exports remain intact. |
| Budget | Existing 20 MiB rejection remains fail-closed; no cap bypass, evidence eviction or proof invented to complete export. Large streaming support waits for R3. |

## Decisions still requiring independent acceptance

Approve the metadata-only bundle scope, exact source-API coverage/lease mapping,
classification precedence/reason code vocabulary, serialization/digest fixtures,
UI outcome names and document-provider failure semantics before runtime work.
Any new storage table/version, richer payload, durable export journal or recovery
action must be specified separately. This draft does not accept itself or relax
any existing gate. Test only synthetic fixtures until real-data authorization.
