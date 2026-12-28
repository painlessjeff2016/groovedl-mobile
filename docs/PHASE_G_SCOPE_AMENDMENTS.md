# Phase G scope amendment candidate

> Pending source amendment: [credential-free TLS bootstrap](PHASE_G_TLS_BOOTSTRAP.md)
> separates installation/probe from the later pilot. Schema-2 plans and the old
> full-runner install command are not executable under the proposed new tooling.
> No source amendment or physical action is self-approved by this document.

Status: proposed implementation awaiting independent scope/source acceptance.
Base Android cb14ca1; server fe5ed58 / 0.4.5-draft unchanged. No installation,
production data access, live synchronization, release or main merge authorized.

## Main-session separate-package mode

Plan schema 2 adds explicit `device.isolation=main-session-separate-package`,
user 0 only. It is not a relabelled spare device. Require `device.normal_app`
with exact package `org.groovedl.android`, APK SHA-256, signer SHA-256, positive
integer version and user-0 app UID (10000–19999). The runner checks these against
the installed code/UID before every mutation. It reads only package metadata and
APK code, never normal-app private files, credentials or music data. Unknown or
changed code/UID, a pilot sharing that UID, a different foreground user or a pilot
package in another Android user blocks the action. Existing spare/dedicated-user
modes remain explicit; supplying normal_app under those modes is rejected.

Correction following [independent review 8129939834](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-8129939834):
retain the selected user's exact installed pilot/test package set and require the
UID listing to cover exactly that set. Missing UID is permitted only for a
positively absent package. Reject bare/malformed/duplicate rows, contradictory
absence, wrong-user/system/isolated/SDK-sandbox UIDs, inconsistent prefix queries
and normal/pilot/test pair collisions. Application appIds use Android's
[documented bounds](https://developer.android.com/reference/android/os/Process#LAST_APPLICATION_UID).
Checks apply before and after successful mutations; post-check failure reports
unknown/partial execution and blocks further commands. No exemption for partial
baseline/test installation or upgrade. The AVD records six positive inventories
(before install, after baseline, after test, before/after upgrade, after reopen),
requires stable IDs and all three distinct UIDs, and the receipt verifier checks
that evidence without inflating native-method counts.


Baseline/target remain `org.groovedl.android.physicalpilot`; instrumentation
remains `.physicalpilot.test`. APK audit rejects sharedUserId, incorrect provider
authorities or instrumentation target, and E/F/coexistence controllers in physical
APKs. Provider HTTP and updater prohibitions, normal Android trust and public
resource/live gates are unchanged. Normal production app sources are unchanged.

The disposable AVD test seeds synthetic B library/duplicate playlist/history /
outbox, provider and server credentials, key decrypt proof, resource records and
saved playback queue/position in the normal package. It verifies preservation
after side-by-side pilot installation and upgrade/reopen (including generation
of the same credential-key alias under the distinct pilot UID), plus unchanged normal
APK path/UID. The fixture seed is excluded from successful-verifier counts. This
proves persisted playback state, not uninterrupted audible playback, and never
uses personal app data. Physical lock/Keystore/reboot/abrupt power-loss results
remain NOT_RUN; no destructive personal-phone test is introduced.

## Exact Tailscale node routing

Each schema-2 endpoint declares routing explicitly:

```json
{"mode":"tailscale-node","addresses":["100.64.12.34","fd7a:115c:a1e0::1234"]}
```

Addresses above are synthetic fixture examples, not an operator configuration.
Require an exact canonical HTTPS `node.tailnet.ts.net` origin; sorted canonical
numeric addresses, one or two, at most one per family. Pins must be within
Tailscale IPv4 100.64/10 or IPv6 fd7a:115c:a1e0::/48, but membership in those ranges
alone never permits a connection. Every DNS answer must be a member of the exact
reviewed pin set; nonempty subsets allow normal IPv4-only/IPv6-only resolution.
Reject other nodes, other CGNAT/ULA, mixed/public/loopback, scopes, mapped/ambiguous
literals, host/port drift, malformed/extra fields or noncanonical pin spelling.

Bind `endpoint.operator_receipt_path` (absolute private regular file) and its raw
SHA-256 to the plan. Read bytes once through a no-follow file descriptor and hash
those exact parsed bytes. Receipt server/origin/image/dataset/node addresses,
normal host TLS result and false live gate must match. Recheck before every step
and every host endpoint exchange; receipt/route/identity changes require a new
plan hash/review/owner approval. Receipt is operator evidence, not a cryptographic
attestation of a server. Independent host/provenance review remains necessary.

For existing private LAN routing use exactly `{"mode":"rfc1918-ula"}`. It does
not admit Tailscale IPv4 and cannot contain address overrides.

The same mode/addresses are required in the private instrumentation configuration
and must equal the reviewed plan before transfer. Instrumentation uses default
Android roots/hostname verification, no proxy/cookies/authenticator/redirect /
automatic retries, no idle connection reuse, and validates DNS before every
exchange and at every new connection. No device hosts/DNS/CA configuration,
Tailscale ACL, public tunnel or production client policy is modified.

Python and JVM consume the same routing fixtures. Actual synthetic TLS tests
exercise exact socket destination selection, drift before a subsequent request,
untrusted CA and hostname mismatch. Test-only certificate trust and loopback
bridges never enter the physical transport or distribution APK.

## Exact plan remains a separate acceptance gate

Old plan schema 1 is refused by the candidate; do not silently upgrade or reuse
an old approval. Templates keep unknown identities and approval flags false.
Before installing anything: independently accept this scope/source candidate,
select the actual device/user/fingerprint and normal-app identity, rebuild/audit
the retained-signer artifacts at the accepted source, inspect current private
endpoint/image/dataset/receipt and Android TLS reachability, review the exact
plan hash, then obtain explicit bounded owner action approval. The runner still
rejects emulators; only the separate reserved-AVD harness installs synthetic
coexistence fixtures. No physical installation was performed for this proposal.

[Real-data recovery plan](REAL_DATA_RECOVERY_PLAN.md) is a separate proposal;
none of its runtime milestones are implemented by this patch.
