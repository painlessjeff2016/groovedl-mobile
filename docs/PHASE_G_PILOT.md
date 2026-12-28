# Phase G: isolated staging and physical synthetic preparation

> Pending source amendment: [credential-free TLS bootstrap](PHASE_G_TLS_BOOTSTRAP.md)
> separates installation/probe from the later pilot. Schema-2 plans and the old
> full-runner install command are not executable under the proposed new tooling.
> No source amendment or physical action is self-approved by this document.

Status: **NO-GO for physical installation and real data** until independent review,
a confirmed private endpoint with normal platform trust, and an explicit owner
plan approval. Normal staging on the adopted pin must pass before physical planning. Emulator/browser results are not physical acceptance.

The [scope amendment candidate](PHASE_G_SCOPE_AMENDMENTS.md) adds explicit
main-session separate-package and exact-node routing guards, pending independent
acceptance. Plan schema 2 requires a fresh exact-plan review; historical evidence
below is not retroactively relabelled as amendment acceptance.

Scope follows server issue #1 comment 8067646159. Android base is accepted F
`1b582ad6eff45bf225bc30da16dad768b5fd8652`; server source is now pinned to
`fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb` (0.8.9-alpha.6,
0.4.5-draft), accepted for isolated adoption in [review 8092299981](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-8092299981).
Original G preparation and historical A–F fixture/capture provenance remain
at `24ba7894049c2684775121bd0989be40372f3b49`; do not retroactively relabel
those captures. The active E/F/G runtime regression harness, G build manifest,
G staging and gated physical plan now use the newly accepted exact SHA.
No installed-host access, production data, release, version promotion,
main merge or public exposure is included.

## Isolation and artifacts

The new `physicalPilot` variant is `org.groovedl.android.physicalpilot`, visibly
labeled **GrooveDL SYNTHETIC PILOT · GATED**. Its matching instrumentation package
is `.physicalpilot.test`. These differ from normal and prior `.pilot` packages.
`-PgroovedlTestBuildType=physicalPilot` selects only the physical test sources;
normal E/F emulator controllers must fail the post-build DEX audit if included.
The test APK is not a distribution artifact. Neither distribution variant exposes
resource access: `mobile_sync_ready=false`, `liveSynchronizationAllowed=false`
and public `resourceAccess()` still throws. No scheduled/startup dispatch exists.

Only physical instrumentation composes the accepted isolated access seam. It
uses Android's default CA roots and hostname verification, canonical HTTPS,
explicit private RFC1918/ULA or receipt-bound exact Tailscale node DNS answers,
no proxy/redirects/cookies/authenticator/retry,
accepted one-exchange request bodies, bounded requests and a foreground window.
It admits two named synthetic favourite keys, at most two reviewed accounts and
exact dataset identity. Only login, identity/capability discovery, C's four
read-only prerequisite feeds, and favourites sync are allowed. Favourite writes
are limited to two changes per request and twenty attempted changes per window.
No mapping/history/library/profile writes or provider calls are allowed. The
physical target blocks provider HTTP before I/O and automatic updates. Normal
provider authentication/playback behavior is unchanged.

`tools/phase_g/audit_artifacts.py` verifies SHA-256, package/version, signer,
cleartext/backup manifest policy, instrumentation target, conspicuous label and
absence of E/F fixture controllers in physical APK DEX. Target APK additionally
must not contain physical instrumentation classes. Inspect the source transport
and default network security policy as well; string scanning alone is not a
proof of network behavior.

Build with the existing Java 21/Android SDK environment:

```sh
./gradlew -PgroovedlTestBuildType=physicalPilot :app:assemblePhysicalPilot :app:assemblePhysicalPilotAndroidTest :app:lintPhysicalPilot --offline --no-daemon
python3 tools/phase_g/build_baseline.py --sdk "$ANDROID_HOME" --jdk "$JAVA_HOME"
python3 tools/phase_g/audit_artifacts.py --build-tools "$ANDROID_HOME/build-tools/36.0.0" --baseline .local-build/phase-g-baseline-artifacts/app-physical-baseline.apk --target app/build/outputs/apk/physicalPilot/app-physicalPilot.apk --test app/build/outputs/apk/androidTest/physicalPilot/app-physicalPilot-androidTest.apk --out .local-build/phase-g-artifact-audit.json
```

The baseline builder exports F and applies an explicit isolation-only overlay
(package/label/provider prohibition/manual updates), whose hash and filenames
are recorded. **It is not an unmodified accepted-F binary.** B migrations,
storage and F sync implementation remain F source. Use retained `.signing` key
for the same-signer local upgrade pair. Never copy private signing material into
GitHub. CI builds with its ephemeral inspection signer: those artifacts are not
approved upgrades to an already installed retained-key package. Version stays 13.
No downgrade/uninstall/clear operation is provided.

## Product generation recovery

Scoped D evidence now includes F consent/baseline/checkpoint, owned favourites,
all B decision children and parent/source occurrence snapshots, hashed immutable
archives, C source links, accepted-server and resolution records and retained
wire/partial-commit state. Missing, ambiguous, corrupt, foreign, over-budget or
stale evidence fails closed. New decision archives include version 2 raw entry
and parent occurrence proof. Existing archives are never rewritten to invent
that proof: legacy archives lacking it remain frozen and require explicit audit.

`RecoveryReview.productEvidenceKeys` is an exact selection set;
`approveRetainingProduct` requires every reviewed key, affirmative confirmation,
and unchanged native B/C/D versions/evidence through the final fenced commit.
This is **retain-only recovery**, not cross-generation data adoption. Original
outbox IDs, source archives, occurrences and old consent remain in the frozen old
partition; the fresh B partition stays empty/default-off. No replay/rebase,
network dispatch or consent transfer occurs. Existing generic approve rejects
product evidence. Actual restore/two-client, reopen, corruption/legacy proof,
concurrent checkpoint and final storage-wait regressions exercise this boundary.

There is no new normal-app recovery UX and no automatic migration of legacy
archives. Large evidence still fails at the existing 20 MiB bound, without
eviction. These remain explicit **real-data NO-GO** limits. A subsequent generation containing a prior product-retention marker is blocked
in both begin/review until multi-generation ancestry inventory is separately
implemented and reviewed; the original marker/evidence is retained.

## Local Docker and browser rehearsal

`tools/phase_g/prepare_image.py` exports only the exact pinned server. The build
overlay uses accepted Cargo.lock and immutable Rust/Debian base digests from
`dependencies.json`; it changes no server runtime source. Build/runtime provenance
must include overlay/lock, image/config digest and actual Docker version.

```sh
git -C .local-build/phase-d-server checkout --detach fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb
python3 tools/phase_g/prepare_image.py --server-source .local-build/phase-d-server
# Replace /printed/new/context ONLY with the new context printed above.
docker build --progress=plain --iidfile .local-build/phase-g-image.id --label org.groovedl.phase=g --label org.groovedl.server.commit=fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb -t groovedl-phase-g-local:fe5ed58 /printed/new/context
# Retain the immutable image ID privately; never use an installed service name.
python3 tools/phase_g/staging.py --server-source .local-build/phase-d-server --image-id-file .local-build/phase-g-image.id --certutil .local-build/phase-g-nss/extracted/usr/bin/certutil --playwright-root .local-build/phase-g-browser --confirm-local-synthetic
```

The harness refuses remote Docker contexts. It creates a unique labeled project,
internal bridge, volume, database, config/backup directory and deployment UUID.
No backend port is published; only the host-local verified HTTPS proxy serves
this browser rehearsal. Volume/image/network ownership is rechecked before
commands and cleanup. Cleanup removes only this owned transient project.
Private credentials, CA keys, profiles, DBs and raw captures are deleted; sanitized
receipts retain hashes/counts. Only synthetic accounts are created.

Actual Firefox profiles use normal certificate verification. A one-day fixture
CA is imported only into those disposable NSS profiles and Node's explicit
local request context. No user/system/device CA store changes, TLS-ignore flags
or Android test CA are used. Negative trust/hostname probes must pass. This
**does not establish normally trusted physical TLS**; that remains BLOCKED.
Browser dependency is Playwright 1.66.1 with committed lock. Install its browser
and workspace-local NSS tooling separately; no global package/trust changes.

The rehearsal also proves invalid backup input leaves its writer stopped and data/identity unchanged; only the owned disposable project is explicitly restarted afterward. A valid old-generation mutation is rejected without changing favourite rows/journal counts.

Actual UI covers users/tabs, secure HttpOnly SameSite cookie, quarantine/sanitize,
same-account export v2 and drafts, shared-cookie account changes, held HTTP
responses, cookie/bearer ambiguity, revoke/expiry, rate-limit Retry-After,
backup/restore freeze and export of edits made after freezing. Actual response
bodies use the accepted lossless status-specific schema validator; browser-only
routes absent from OpenAPI are separately exercised and not called schema-covered.
Header policy is audited separately, never injected/repaired by the proxy.

Historical finding: the prior pin lacked `Cache-Control: no-store` on
`/api/v1/dataset/recovery` (issue #4 comment 8071755769). The adopted
server correction is narrow. The normal staging harness now requires exactly
one backend no-store value on every API response, including the recovery
200/401/409/405/500 status matrix, HEAD, conditional validators and synthetic
storage failure/restoration. Empty HEAD/error bodies are checked separately.
Any header-policy failure blocks the rehearsal; no response is repaired.
Firefox uses a loopback CONNECT-only allowlist (no Playwright routing, which
would disable caching). Two requests to a nonce-gated synthetic cacheable
control must hit its fixture server once; two default-cache recovery requests
must reach the actual backend twice. After shared-cookie account switch, the
old account assertion must reach the backend and return fresh 409/empty. The
normal receipt must contain all 14 HTTPS probes and 12 browser cases, with
zero external browser requests/page errors. The new fixture CA extensions
retain normal verification and confined NSS trust.

A new normal-staging run is required; the older candidate-only receipt and
previous G preparation results do not count as accepted-pin staging evidence.

Online backup uses the unchanged pinned script, verifies SQLite integrity/FK and
migration checksums, and separately saves config/image/deployment identity.
Unchanged restore stops writers, validates input/migration history, retains a
safety database, rotates external generation before replacing the database, and
restarts. Verifier excludes WAL/SHM sidecars from safety-database checks.
Never restore the old external generation file. Browser old-generation reads
freeze; native regression covers old operation retention/no replay. DB snapshots
can resurrect sessions revoked after backup: the browser rehearsal explicitly
observes and revokes a synthetic resurrected app session again. Recovery must
revoke/reissue sessions and re-establish account/device admission; a database
restore is not a security revocation history backup.

For a future private CachyOS staging host: owner must first confirm a NEW absolute
workspace/config/backup path, unique Compose project/network/volume, private
bind/interface/firewall route, hostname/certificate already trusted by Android,
immutable image, dataset identity and responsible rollback operator. Review the
rendered Compose plan and collision inventory before any host commands. No
script here connects over SSH or reuses installed service/reverse-proxy/tunnel
configuration. No approved remote host plan exists yet.

## Guarded physical operator sequence — not authorized to execute yet

Copy templates into a new private directory (mode 700), files mode 600. Leave
all GO fields false until independent acceptance and owner confirmation. Bind
plan to exact source SHA, artifacts/signers, device fingerprint hash, explicit
serial and foreground Android user, endpoint image/deployment/generation and
operator receipt hash. Only a dedicated secondary user or spare device with no
personal credentials is admissible. Cross-user installs are rejected because
an APK replacement can affect all users. No automatic device selection.

Use Zsh on the Debian desktop, after filling private paths:

```sh
python3 tools/phase_g/physical_runner.py plan --offline --plan /private/path/plan.json --adb "$ANDROID_HOME/platform-tools/adb" --build-tools "$ANDROID_HOME/build-tools/36.0.0"
# After independent artifact/runner review AND explicit owner plan/endpoint GO:
# Repeat command for each action, with --approval /private/path/approval.json
# and --confirm-plan-sha THE_EXACT_REVIEWED_PLAN_SHA256. Never substitute a personal package.
# Actions: install-baseline, seed, stop, upgrade, verify-upgrade, run,
# interactive, stop, collect. run/interactive also require --credentials PRIVATE_JSON.
# collect requires a new --evidence-out file in the plan's private directory.
```

Every mutation rechecks source/artifact/installed pair, selected device/user,
other-user isolation and endpoint identity. Stop works offline but still verifies
identity/artifacts. `run` is the bounded automated two-key UI smoke; `interactive`
opens the actual UI for an operator-authored matrix within the reviewed deadline.
Window completion does not assert matrix PASS. Configuration is transferred via
stdin into the isolated package only, never instrumentation command arguments.
Collection reads one fixed sanitized evidence file; no vault/DB/config pull.
Hardware evidence observes the existing package key without creating/deleting or
invalidating a key. Do not publish raw serials/addresses/credentials/screenshots.

The old destructive emulator runner still rejects anything except its fresh
reserved AVD. Its G extension rehearses the same-signer offline seed/upgrade and
reopen in that AVD, including the physical transfer syntax. It does not authorize
physical install or demonstrate hardware Keystore behavior.

On mismatch/leak/unexpected dispatch/write/data loss/invalid backup: STOP. Use
verified `stop` against the isolated target, revoke its synthetic session with the
staging operator, retain private evidence and leave old DB/archives intact. Do
not clear/uninstall/downgrade or roll back generation. App rollback means a
reviewed same-signer forward-fix APK under a new plan; there is no unsafe blanket
rollback command. Server rollback means stop ONLY the separately confirmed
staging project and inspect retained backup/config before a reviewed restore.
No installed-server action is implied. No power interruption or device-wide
protection changes are required.

## Physical matrix (all initially NOT RUN)

Record exact source/APK/hash/signer, redacted OS/security patch/device hash,
expected/observed result and private receipt hashes per case. Emulator fault
injection, force-stop, orderly reboot and actual power loss are separate evidence.

| Case | Expected | Current status |
|---|---|---|
| Device/profile/package/signer and normal trusted private TLS | Exact approved plan; no personal credentials | BLOCKED: no device/endpoint GO |
| 501 favourites, 1001 repeated playlist occurrences, history reservation | Stable checksums/IDs/order before/after same-signer upgrade | NOT RUN on hardware |
| Oversized checkpoint, uncertain wire, quarantined record | Retained unchanged offline/reopen | NOT RUN on hardware |
| Hardware Keystore security level | Observe actual KeyInfo, never infer from emulator | NOT RUN |
| Screen lock/key invalidation/failed durable writes | Freeze/retain; no unsafe automatic activation | NOT RUN; safe separate plan required |
| Force-stop/reboot/offline reopen | No startup/scheduled dispatch, stable local state | NOT RUN on hardware |
| Abrupt power loss | No claim without safe disposable hardware | NOT RUN; no risky interruption planned |
| A/B discovery/activation/default-off consent/ownership/preview | Only explicitly reviewed partition/key dispatch | NOT RUN |
| Upload/download/delete/no echo | Two approved favourites only; originals untouched | NOT RUN |
| Stale preview/concurrent edit/Stop after remote commit | Reject stale; durable uncertain evidence retained | NOT RUN |
| Lost response/exact retry/401/429/revoke | Exact idempotency, freeze/backoff, no password replay | NOT RUN |
| Keep-local/Use-server/tombstone/restart/account switch | B-owned child/parent occurrence lineage, original evidence | NOT RUN |
| Generation restore/partial commit/review | Freeze old partition; explicit retain-only review; no replay | NOT RUN |
| Unrelated playback/provider/local records and resources | No provider calls; no non-favourite mutation | NOT RUN on hardware |

## Subsequent capability proposal — not implemented

Agree a mutually versioned narrow manual-favourites capability rather than
turning on global readiness. Require default-off deployment/account/device
admission, exact identity+session+consent binding, typed route/resource allowlist,
foreground/request/change/byte limits and stop/rollback. Disclose the four accepted
C read-only prerequisite feeds or separately review a narrower bootstrap contract.
Negative route, account, generation, background and unrelated-write tests are
mandatory. No capability wire extension is invented or activated in G. A real
single-account pilot needs a separate handoff and completed prerequisites.
