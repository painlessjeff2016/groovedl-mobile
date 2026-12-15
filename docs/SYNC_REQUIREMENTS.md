# Android synchronization requirements — contract review

Status: **planning only; full synchronization integration blocked pending shared contract agreement.**

Reviewed 2026-12-15: Android `c010628ec024dbc169a81b5965a0888d8cce9be2`; [server `5da2093`](https://github.com/painlessjeff2016/GrooveDL-Server/tree/5da209378eec7ae4c0b54effbe963d8dc1fddbf3). This document records verified current behavior and proposed Android requirements, not an implemented API or a promise that server changes are complete. Server source was read only. No playback or user-data changes accompany this review.

## Compatibility matrix

| Domain | Android today | Server today | Required Android behavior after agreement |
| --- | --- | --- | --- |
| Favourites | Separate tracks, artists and albums in LibraryStore; generic save silently takes 500 Rows per collection | User-scoped track/artist/album records, revisions, change journal and tombstones | Preserve all three kinds; paginated durable storage without 500-item truncation; provider-qualified identity; persist removals in an outbox |
| Playlists | UUID files, ordered Rows including duplicate songs; 100 playlists, 500 tracks each; 2 MiB file read budget | Whole-document CAS; up to 10,000 entries; unique occurrence IDs; 8 MiB metadata | Stable occurrence UUIDs assigned once during migration, distinct from track IDs; preserve repeats, order, names and unknown fields; retain both versions on conflict |
| History | Up to 1,000 ListenEvents; track/at/heardMs; no event UUID | No history API in reviewed source | Durable event IDs and outbox; idempotent append/pull; separate upload retention from bounded scoring cache |
| Taste | Local Daily Mix scoring from favourite tracks, artists and qualified listens; cached generated mixes | Named profile documents and independent active selection | Define how optional profiles constrain local scoring; do not equate generated taste with editable named profiles; keep offline generation working |
| Preferences | Quality in encrypted Eclipse profile; continue-playing locally; updater and playback settings separate | Flexible settings document; dashboard provider and stereo/lossless/atmos quality | Explicit portable allowlist and versioned enums; preserve unknown fields; no implicit quality translation or credential upload |
| Imported songs | Playback expects canonical Tido catalogue IDs | Separate /songs collection accepts youtube:VIDEO_ID only; metadata enrichment available | Preserve imports separately; unresolved entries remain visible but cannot enter Tido stream resolution until explicitly resolved |

The server's 500-ID local metadata lookup limit is a batch limit, not a total library limit. Android's 500-item writes are a separate client limitation. The playback checkpoint already supports 10,000 entries and must remain independent of the legacy 500-entry queue collection.

Android playlist names currently allow 500 characters; server names allow 256 UTF-8 bytes. Server entry titles allow 512 bytes and nonempty text. Existing longer names/titles must remain locally intact: agree an explicit compatibility policy rather than silently truncating them. Android currently rejects empty saved playlists; server accepts an empty tracks array. Remote empty/imported playlists require a representable model rather than parsing them through current saved-playlist validation.

## Verified server protocol

Sources: [README](https://github.com/painlessjeff2016/GrooveDL-Server/blob/5da209378eec7ae4c0b54effbe963d8dc1fddbf3/README.md), [favourites](https://github.com/painlessjeff2016/GrooveDL-Server/blob/5da209378eec7ae4c0b54effbe963d8dc1fddbf3/src/favourites.rs), [profiles](https://github.com/painlessjeff2016/GrooveDL-Server/blob/5da209378eec7ae4c0b54effbe963d8dc1fddbf3/src/profiles.rs), [library](https://github.com/painlessjeff2016/GrooveDL-Server/blob/5da209378eec7ae4c0b54effbe963d8dc1fddbf3/src/library.rs), [songs](https://github.com/painlessjeff2016/GrooveDL-Server/blob/5da209378eec7ae4c0b54effbe963d8dc1fddbf3/src/songs.rs).

Each domain has list, /changes and /sync routes. Mutation fields are key, kind, base_revision, deleted and metadata. Responses distinguish applied, unchanged and conflict with current record or null. All mutations are validated before the transaction; semantic conflicts are per-item results. Identical content is recognized before revision comparison. This supports lost-response retries but is not a general operation-ID receipt system: intervening edits can still yield conflicts.

| Resource | Push count | Change page count | Metadata bytes | Request bytes |
| --- | ---: | ---: | ---: | ---: |
| favourites | 100 | 200 | 8 KiB | 1 MiB |
| profiles | 25 | 50 | 32 KiB | 1 MiB |
| library | 10 | 2 | 8 MiB | 10 MiB |
| songs | 100 | 200 | 16 KiB | 2 MiB |

Batch by encoded bytes and count; ten maximum library records cannot fit a single request. Responses need a separately agreed byte budget: two maximum library metadata documents plus envelope exceed 16 MiB. Existing playback/provider response limits must not simply be reused for sync. SQLite stores integer revisions: retain 64-bit precision and treat cursor scopes as independent even if revision values look comparable.

Use /changes for synchronization, including initial pull from zero, because active-only list/export omits tombstones. Advance a cursor only in the same durable transaction that applies its page. Never set it to a push response revision or infer missing revisions as deletions. Pull after push to observe other edits and implicit active-profile clearing. Journals currently retain tombstones indefinitely. Whole-playlist CAS is adequate for an initial contract; automatically overwriting the losing version is not.

## Identity and playback boundary

Row.key is currently kind:id with no provider namespace. Track IDs, albumId and artist references are Tido catalogue references in current playback flows; provider identity must become explicit in a future sync adapter/model. A playlist entry ID identifies an occurrence, not a recording. Do not regenerate occurrence IDs on every save or merge duplicate tracks by ID.

ISRC, normalized title/artist hashes, YouTube IDs and Tido IDs must not be treated as interchangeable keys. Server dashboard fallback hashes are heuristic identity, not verified recording matches. YouTube title/channel or structured metadata enrichment does not establish a Tido playback reference. Preserve source IDs, provenance, mapping status and unknown metadata. Never feed imported YouTube IDs into tido://track or infer a match solely from numeric shape, name similarity or ISRC. Resolve media URLs freshly through the existing authenticated playback path; never synchronize stream URLs, authorization headers or claims about actual playing quality.

## Offline-first client requirements

1. Introduce transactional persistent entities, remote shadow revisions, per-resource cursors, tombstones and an outbox in a later approved implementation. Do not implement by periodically replacing SharedPreferences arrays from a remote snapshot.
2. Back up and migrate existing stores non-destructively and idempotently. Assign playlist occurrence IDs and retained-history event IDs once, recording migration completion atomically. Preserve originals until verified. Already-truncated historical data cannot be recovered from the remaining local arrays.
3. Keep local reads/actions and playback independent of network availability. Favourite hearts update from durable local state immediately; sync status must not gate the icon. A local edit and its queued operation must commit together.
4. On first connection, pull the remote state/tombstones into a staging/shadow model before uploading existing local content. Absence is not deletion. An overlapping tombstone and pre-sync local favourite is a reconciliation decision, not automatic resurrection or silent local erasure.
5. Preserve pending local edits while applying pulls. Acknowledge only the exact operation/local version sent: a newer offline edit must not be cleared by an older response. Retry transient failures with bounded backoff/jitter; do not blindly retry conflicts against a newly observed revision.
6. Retain conflict copies for playlist edits/reorders/removals and explicit delete-versus-edit cases. Preserve unknown fields when rebuilding flexible documents. Preference merges must distinguish field changes from whole-object replacement.
7. Partition remote state, cursors and outbox ownership by server identity, account and dataset generation. Changing server/account or logging out must not silently upload another account's content, purge local playback, or interpret an empty remote account as a delete-all instruction.
8. Handle server restore/generation change with safe re-bootstrap and reconciliation; do not discard pending work. Stop sync on revoked auth while retaining the library and playback checkpoint.

The history threshold is 30 actual playing seconds or half a shorter track (minimum one second); pause, buffering and seek jumps are excluded. Repeated listens are distinct. Never manufacture qualified history from legacy unique recents. Daily Mix caches are derived data, not user playlists; saved mixes are playlists and must survive refresh. Profile selection must not start playback or replace the queue.

## Independent authentication and settings

[Server auth](https://github.com/painlessjeff2016/GrooveDL-Server/blob/5da209378eec7ae4c0b54effbe963d8dc1fddbf3/src/auth.rs) already supplies username/password login with a separate device bearer token, hashed server-side, plus /me, device revocation and logout. Browser cookie sessions are separate. App tokens currently have no expiry assigned at creation; lifecycle policy needs explicit agreement. Rate limiting currently returns a bare 429. Do not assume a refresh-token or Google/Eclipse SSO API exists.

Android needs its own server sign-in UI, independently encrypted Keystore token storage, origin-scoped HTTP client and explicit server/account state. Never reuse Eclipse accountToken, Google sign-in, addon credentials or cookies. Never forward bearer tokens across redirects or to artwork/CDNs/GitHub/provider endpoints. Use normal TLS validation, not trust-all certificates; agree a secure self-hosted endpoint policy. The reviewed README restricts deployment to localhost/SSH pending security review; making the repository public does not make the deployed API public or authorize infrastructure changes.

Portable settings require an agreed allowlist. Provider account credentials, addon URLs, sync credentials, updater/install settings, audio routing, active stream state and the local resume checkpoint remain local. Android quality values LOW/HIGH/LOSSLESS/HIRES/MAX do not directly map to stereo/lossless/atmos. Distinguish requested intent, available capability and actual stream format; preserve unsupported preferences without breaking playback.

## Server coordination issues and integration gate

- [#1 Versioned contract and capabilities](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1)
- [#2 Provider identity and safe import resolution](https://github.com/painlessjeff2016/GrooveDL-Server/issues/2)
- [#3 Idempotent listening history](https://github.com/painlessjeff2016/GrooveDL-Server/issues/3)
- [#4 Dataset generation and restore recovery](https://github.com/painlessjeff2016/GrooveDL-Server/issues/4)
- [#5 Taste profiles and portable preference schemas](https://github.com/painlessjeff2016/GrooveDL-Server/issues/5)
- [#6 Independent authentication contract](https://github.com/painlessjeff2016/GrooveDL-Server/issues/6)

Before full integration, both implementations must agree versioned wire schemas, provider identity/mapping rules, authentication/deployment semantics, bootstrap/reset behavior, history deduplication and settings/profile scope. Agree an explicit supported subset for any deferred domain; missing capabilities must be visible rather than guessed. Record the agreed version and contract fixtures here before beginning runtime integration.

Required later verification: migration preserves 501+ favourites and 501+ playlist occurrences (including duplicates), 101+ remote playlists and 1,000+ pending history events; Unicode/oversize names remain intact; empty and unresolved imported playlists are readable; restart during a pull/outbox write loses no data; lost push responses do not duplicate events; concurrent local edits survive acknowledgement; tombstones do not resurrect; server restore and account switching cannot overwrite another dataset; unknown settings survive edits; favourite heart state remains immediate; provider playback, quality, seeking, gapless behavior, lyrics, Android Auto and paused queue restoration remain intact while offline or unauthenticated to sync.

## Review verification

Compared server README, route validators, transaction/conflict handling, auth, export, import metadata flow and migrations against Android models/storage/history/mix/playback code. Existing server tests were inspected as source, not executed. No Android build or runtime tests were needed for this documentation-only change. No server source, Android runtime source, playback state or local user data was modified.

## v0.8.4 draft review — 2026-12-15

Reviewed server [1d15605](https://github.com/painlessjeff2016/GrooveDL-Server/tree/1d15605a690172c69468887c4ec7fd42944c07ba), including AGENTS.md, the issue #1 response, shared protocol/OpenAPI/capabilities/Android/status documents, example fixture, capability route and regression test source. Ownership boundaries and the explicit draft gate are compatible with Android requirements. **This is not contract acceptance or permission to enable synchronization.**

Corrected the initial review's songs request budget above: the actual route limit is 2 MiB. The server also documents that a library push may return ten large conflict records (roughly 80 MiB before envelope/escaping); response limits remain unresolved. Existing wire semantics summarized earlier remain useful, but future integration must target an agreed version rather than this draft.

Feedback posted directly to server issues:

- [#1 review findings](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-7733453819): type the discovery response, encode resource-specific constraints, connect fixtures/schema checks to executable API tests, broaden edge-case coverage and define response budgets/error semantics.
- [#5 profile schema mismatch](https://github.com/painlessjeff2016/GrooveDL-Server/issues/5#issuecomment-7733457590): profile list items must exclude selection records; separately type the active selection and retain both kinds in the journal.
- [#6 mobile auth coverage](https://github.com/painlessjeff2016/GrooveDL-Server/issues/6#issuecomment-7733459720): document existing own-account device list/revocation endpoints and add auth lifecycle/error fixtures.

Review checks: JSON parsing and local reference resolution succeeded. Ajv 2020 accepted all five supplied fixture payloads. It also accepted six deliberately invalid/incomplete discovery/request payloads (empty capabilities, missing live favourite title, invalid song identity, incomplete playlist, wrong preferences key, deleted selection) and a profile-list selection item, confirming schemas are less restrictive than the implementation. These were JSON Schema checks, not a full OpenAPI semantic validation or live API tests. Rust tests/build were not executed. No server deployment or Android runtime was contacted or changed; all six server issues remain open and live synchronization remains gated.
