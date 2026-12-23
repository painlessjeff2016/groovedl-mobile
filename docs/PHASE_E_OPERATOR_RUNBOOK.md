# GrooveDL 0.9.0 operator readiness — plan only

This is a checklist for a separately authorized operator review. Nothing here
executes deployment, enables a dispatcher, changes readiness, merges main or
migrates an installed user's data. Phase E uses disposable synthetic fixtures.
Acceptance of E does not satisfy these remaining gates.

## Product activation prerequisites

- [ ] Independently accept the exact Phase E Android commit and pinned contract.
- [ ] Review remaining catalogue/quality limitations: bounded fresh search is not
  exhaustive availability/entitlement; provider adapter lacks safe automatic
  portable-quality resolution and typed format-only retries.
- [ ] Separately authorize and review production opt-in UI, scheduling/dispatcher,
  account/dataset conflict/recovery presentation and progress/error handling.
  Public resource access, server mobile readiness and background synchronization
  remain disabled until that work has explicit approval.
- [ ] Show the exact server origin, deployment, account and generation before any
  ownership/import decision. Startup needs explicit activation. Never bind local
  unowned data to whichever account happened to sign in.
- [ ] Preserve original sources, immutable reservations/outbox IDs and playlists'
  occurrence IDs/order/duplicates. Present ambiguous history, quarantine and
  conflicting restores as retained evidence, with no automatic repair/reissue.

## Real-browser multi-user smoke (not performed by Android E)

- [ ] Separate users/tabs/devices; login, logout, register/invite and expiry.
- [ ] Cross-tab cookie switching and delayed JSON/login/logout continuations.
- [ ] Same-account recovery/export of edits made before/after freezing; old/new
  drafts remain correctly partitioned; stale account export/discard is rejected.
- [ ] Quarantine projection on current/history/conflict/export surfaces; ordinary
  overwrite/delete blocked; eligible explicit sanitization with revision guards.
- [ ] No credential/endpoint/raw sensitive value appears in recovery UI or logs.

## Backup, restore and rollback rehearsal

- [ ] Take an online SQLite backup using the supported pinned procedure; verify
  integrity, foreign keys, migration checksums and independent secure retention.
- [ ] Preserve deployment identity separately; never roll an identity file back
  with a database. Stop writers, preserve the current DB, rotate generation
  durably before replacement, and verify identity/health before reconnecting.
- [ ] Rehearse restore on an isolated copy. Confirm reused numeric revisions
  cannot bypass generation fencing and all six journals bootstrap from zero.
- [ ] Compare old/new remote/pending/deletion/ownership/draft evidence; explicitly
  review and promote an unchanged digest. Keep all old work frozen/recoverable.
- [ ] Document account/session revocation rollback caveats. A restored snapshot
  may restore formerly revoked sessions; review credentials separately.
- [ ] Rollback includes local app data, original migration sources and database
  schema compatibility; never delete volumes or originals as recovery shortcuts.

## HTTPS, proxy and privacy audit

- [ ] Production hostname/certificate chain, renewal and TLS routing; no test CA,
  trust-all, cleartext exception or credential redirect in the installed client.
- [ ] Independent server/provider credential stores and origins, no cookies on
  mobile bearer transport, no forwarded stream/provider credentials.
- [ ] Correct no-store, dataset/account assertions, Cache-Control, Retry-After,
  Content-Type and request/response bounds through the actual production proxy.
- [ ] Redacted proxy/application/crash/analytics logs, private backups and key
  material; no raw rejected bodies, tokens or sensitive metadata in diagnostics.
- [ ] Bind/network/tunnel exposure reviewed and explicitly authorized separately.

## Physical device, storage and migration plan

- [ ] Test on a separately approved real Android device; verify actual Keystore
  security level/key loss/lock behavior. Emulator Keystore is not hardware proof.
- [ ] Repeat native process-death/force-stop/resume at each durable boundary,
  independent writers, account changes and backup/generation restoration.
- [ ] Rehearse actual storage failure and physical power loss with recoverable
  synthetic data. Injected exceptions and emulator termination are different.
- [ ] Back up original installed-user sources before an explicitly approved local
  upgrade; verify stable installation/event/occurrence identities, ordering,
  duplicates, 500+ collections, large playlists and no truncation/adoption.
- [ ] Start with a bounded explicitly reviewed opt-in population; preserve local
  playback/offline library on server failure/logout; provide stop/rollback paths.

## Explicit go/no-go record

Record exact Android/server commits, deployment identity, operator, approved
scope, evidence links, backup identifiers, limitations and rollback owner.
Unchecked prerequisites mean **no-go**. No issue closure, release promotion,
readiness change or live synchronization follows automatically from this file.
