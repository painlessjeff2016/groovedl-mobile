# Coordinated manual-favourites activation — proposal only

F implements none of the switches described here. Both existing readiness gates
remain false, the public resource factory still throws, server stays pinned and
no deployment, physical install, real credentials/data or live operation follows.
Independent F acceptance is a prerequisite, not activation authorization.

## Proposed next review sequence

1. Accept exact F source/CI/evidence and metadata convention on issues #1/#2/#6.
2. Separately authorize a private staging/operator rehearsal and an isolated
   physical **synthetic** pilot, with exact package/signers/device/account/endpoint,
   normal HTTPS, browser/security checks, backup/restore/rollback and hardware
   limitations documented. Use an explicitly reviewed instrumentation composition;
   do not make that test seam available through release settings.
3. Review a mutually versioned, contract-compatible manual-favourites capability
   before production resource access changes. Only after that review and separate
   owner approval should client/server implementation and new pinned fixtures be
   proposed. No unilateral Boolean flip or local preference is sufficient.
4. Review a bounded real single-device/account pilot separately, with explicit
   stop criteria, privacy/rollback owner and no background/scheduled operations.

## Candidate contract shape to discuss

An additive capability such as `features.manual_favourites_pilot` would default
false and need a shared schema/version/fixture update. This is a suggestion for
server review, not an accepted field and not sent by F. General
`mobile_sync_ready` and generic live access should not imply unrelated resource
readiness. Existing authentication/session/installation/dataset identities and
secure HTTPS policy remain unchanged; no provider credential or new token
workaround is proposed.

A future narrow typed foreground access boundary would require, at minimum:

- Accepted capability/contract and exact current origin/deployment/account/
  generation/session/credential revision, explicit activation and partition opt-in.
- Explicit approved manual operation/source/preview digest; bounded preparation,
  batch/page/byte budgets and owner/epoch fences through native commit.
- Favourites list/changes/sync only for mutation/projection. Existing C admission
  additionally reads profiles/library/songs journals; either explicitly retain
  and disclose those **read-only** bootstrap prerequisites with consent, or agree
  a separately tested typed resource-specific admission contract. Never forge
  bootstrap completion or silently suppress the accepted guards.
- No mapping/history/profile/playlist/quality write route, export/sanitize action,
  arbitrary HTTP method/path, redirect, background worker or startup dispatcher.
- Own-account authorization on both sides and a reviewed bounded pilot admission
  policy (deployment/device/account scope). If server session scopes or new
  structured denial errors are needed, they require their own wire-schema/HTTP
  fixtures and independent review rather than inventing an endpoint in Android.
- Correct 401/429/reset/storage/uncertainty recovery, local data retention, exact
  CAS/idempotency, explicit conflict/deletion review, stop/rollback controls and
  real proxy/browser/physical evidence. No success claim before durable confirmation.

The future public API shape and relationship between a narrow capability and
existing global readiness must be agreed together. F deliberately provides no
alternate release path while they are unresolved. Server runtime is not modified
by this document. The physical pilot package is a safe installation boundary,
not a network authorization grant.

## Remaining interoperability and product limits

First-party metadata uses the documented `groovedl_mobile` v1 extension and
structured MediaRef with exact `tido:<kind>:<opaque id>` key. Other conventions,
legacy unqualified IDs, duplicates, quarantine and unsupported versions remain
visible and blocked. They must not be inferred or rewritten to make a pilot look
successful. The server's generic open metadata contract need not change for this
extension, but independent cross-client agreement is required before real use.

Generation reset freezes product work. Existing complete D recovery cannot be
presented as a full product recovery until F's own consent/baseline/operation
checkpoint evidence is included in the operator/UX review. F offers retained
scoped inventory and explicitly blocked recovery, never an incomplete promotion.
Very large retained audit history is byte-budget blocked without eviction;
reviewed archive/paging and full recovery UX are later activation prerequisites
where those limits apply. Tido by-ID/typed format retry and automatic portable
quality remain unsupported; provider playback is unchanged.

Submit decisions on #1/#2/#6 and issue an explicit next-stage handoff. Keep all
issues open and main/release/readiness/deployment boundaries unchanged meanwhile.

Phase G adds scoped retain-only F evidence review and an isolated physical test
composition; see [PHASE_G_PILOT.md](PHASE_G_PILOT.md). It does not add normal-app
recovery UX, retrofit legacy occurrence proofs, enable readiness or authorize
real data/physical installation. The remaining activation boundaries above stand.
