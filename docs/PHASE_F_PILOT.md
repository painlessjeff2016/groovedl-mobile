# First-device pilot — preparation and go/no-go

**Not executed.** F prepares a candidate; independent acceptance and separate
owner authorization are required before an operator rehearsal or physical-device
synthetic pilot. Existing server and personal Android installation are untouched.
Live readiness remains false in both client and pinned server.

## Artifact and installation record

Record exact accepted Android SHA and CI, pinned server SHA/contract, APK SHA256,
package ID/version, signer certificate SHA256 and Android device/OS/security patch.
Keep the accepted previous APK and original source backups privately. No release,
tag, main merge or version promotion is implied by a successful build.

The `pilot` build type produces `app-pilot.apk`, package
`org.groovedl.android.pilot`, labelled **GrooveDL Pilot · sync gated**, using the
retained local debug signer when available. Its version code/name stay unchanged;
this is a separate candidate, not release promotion. Updates are manual in this
package; production update behavior is unchanged. The physical-device-targeted
instrumentation/controller adaptation still needs a separately approved
rehearsal; the current automated destructive runner accepts only its reserved
disposable emulator, not an arbitrary phone serial. Normal release trust and the
unconditional resource gate remain intact. The isolated runner (with `--phase-f --pilot-smoke`) cold-launches it
twice in a fresh emulator and checks no fixture traffic. It is not installed on
a physical phone in F. CI pilot artifacts use an ephemeral key and are inspection
artifacts, not an upgrade over a locally signed candidate.

Use a separately isolated pilot package/profile or disposable physical device,
never install a test APK over Jeff's personal app. Verify the installed package
and signer before every install/upgrade. Never uninstall or clear the personal
package as a shortcut. The isolated pilot APK retains the unconditional
resource gate; instrumented synthetic access is separate and must not be shipped
as a release bypass. Installing/running instrumentation on real hardware needs
its own explicit scope and isolated data context.

A future install/upgrade rehearsal first uses synthetic local originals,
occurrence IDs, queues, 500+ favourites, large playlists, history reservations and
uncertain outbox operations. Capture counts/checksums before and after; reopen
without credentials/network, then upgrade using the same signer. Keep originals
until verified. Downgrading a database is not a rollback plan; preserve compatible
app+data snapshots or restore to a separately authorized isolated installation.

## Jeff's CachyOS server — separately authorized operator work

- Identify actual Compose project/service, image SHA, volume and dataset file;
  compare to pin, inspect bind/listener/proxy routes and ensure there is no public
  tunnel or accidental published listener. Do not assume current installed version
  matches the integration fixture. No remote access or changes occurred in F.
- Prefer a separate private staging instance with generated synthetic accounts,
  independent DB/deployment identity, private backup directory and no personal
  credentials/library. Record normalized HTTPS origin/deployment/generation.
- Use a legitimate hostname-valid certificate trusted normally by Android.
  Private reachability may use private DNS/routing; it does not justify cleartext,
  trust-all, a release test CA or provider-token reuse. Proxy configuration must
  preserve Content-Type, duplicate-header rejection, no-store, Retry-After and
  account/dataset assertions. Audit logging so no bearer/password/query secrets
  or raw sensitive responses enter access logs, analytics or crash reports.
- Run real two-user/two-tab browser login/logout/export/account-switch and
  quarantine/privacy smoke checks separately; the reference JS tests are not a
  browser demonstration. Test session revocation/expiry/cookie isolation.
- Review the **pinned** scripts/backup.sh online SQLite backup procedure against
  actual Compose paths. Preserve deployment identity/config/image separately;
  verify integrity, foreign keys and migration checksums on the private snapshot.
  Do not blindly execute examples against the installed server.
- On an isolated copy, stop writers and rehearse restore using the reviewed
  scripts/restore.sh procedure: preserve a safety copy and rotate the external
  generation before replacing the database. Verify old revisions cannot authorize
  old-client work, and account/session rollback caveats are understood. Never
  restore the old generation file with the database snapshot.
- Define rollback owner, stop command appropriate to the actual Compose service,
  verified backup location and private recovery procedure before any rollout.
  Never delete volumes or relax isolation to recover. Keep test accounts separate.

## Jeff's Android device — synthetic pilot only after approval

- Choose an isolated package/profile/device and verify it contains no personal
  app/provider/server credentials or music. Keep normal release resource access
  gated; any physical instrumentation scope must be explicitly reviewed first.
- Test actual hardware Keystore security level, screen-lock/key invalidation,
  credential-file durability, failed writes, process kill, force-stop, reboot and
  uninstall behavior in the isolated package. Emulator Keystore and injected
  SQLite exceptions do not prove hardware-key or physical power-loss behavior.
- Open Settings → Synchronization. Confirm exact HTTPS origin, deployment,
  account and generation, explicit activation and opt-in off by default. Login,
  navigation, cold launch and relaunch must not trigger resource dispatch.
- With a separately approved synthetic test composition, review source/destination
  inventory and individually confirm ownership, upload, download and removals.
  Only favourites; no history/mapping/playlist/profile/quality/background dispatch.
- Exercise independent account switch, revoked/expired token, network loss after
  commit, cooldown, stop, process death, concurrent local edit, conflict, marker
  and generation restore. Originals and immutable outbox IDs must survive;
  nothing silently merges, disappears, changes owner or reissues.
- Verify local playback/queue/provider auth/Daily Mix remain available with sync
  off, disconnected or blocked. No provider account is required for synthetic
  sync testing; real provider/playback requests are a different authorization.
- Collect redacted UI screenshots, exact counts, physical results and limitations.
  Never share tokens, passwords, raw private metadata or backup files in issues.

## Activation proposal and later resource order

F cannot authorize real live requests: client public access and server readiness
both remain false. The [separate activation proposal](PHASE_F_ACTIVATION_PROPOSAL.md) must be
accepted and separately authorized; it specifies a narrow
manual-favourites capability, any accepted four-C-feed bootstrap prerequisite,
allowed endpoint/deployment/account/artifact population, security/rollback review,
consent UX and independent tests before either readiness boundary changes.
Do not enable by preference, debug switch, hidden endpoint or reflection.

Recommended later review order is favourites synthetic physical pilot → bounded
real single-account manual pilot → playlists (ordered occurrence/conflict UX) →
immutable history (qualification/privacy) → taste/preferences (reconciliation) →
explicit mapping (catalogue verification), each separately authorized. No scheduler
or automatic portable quality resolution follows from those steps.

## Decision record

GO requires independent acceptance of the exact candidate, verified artifacts,
private endpoint identity and normal TLS, browser/privacy evidence, verified
backup/restore/rollback, synthetic installed-user upgrade rehearsal, physical
storage/key/power-loss evidence with precise limitations, and an explicitly
bounded device/account/time/operation plan. Record operator and rollback owner.
Any unchecked item is **NO-GO for real data or live activation**. Stop retains
unknown outcomes; it never means an in-flight server commit was undone.
