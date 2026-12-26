# Phase G physical pilot — preparation only, NO-GO

This checklist does not authorize deployment, installation, a hardware test, or
synchronization. Complete the separate independent reviews of the normal staging
run and the complete native receipt first. Keep all plan/approval booleans false;
never substitute a CI ephemeral signer or a personal installation.

## 1. Operator choices (private, not committed)

- [ ] Dedicated spare Android device or dedicated secondary Android user; confirm
  no personal GrooveDL package or provider credentials in the target and no
  conflicting pilot package in other users. Record exact serial, Android user,
  device fingerprint hash and OS/security patch locally.
- [ ] Pick a new, absolute CachyOS staging workspace, storage/config/backup
  directories and unique Compose project/network/volume. Do not reuse installed
  GrooveDL, its port or database, or existing reverse-proxy configuration.
- [ ] Select a private-only HTTPS origin with ordinary Android platform certificate
  and hostname validation (a separately reviewed Tailscale HTTPS endpoint may be
  suitable if private routing, DNS and trust are verified). No public tunnel,
  trust-all, injected system CA, ADB reverse, or production credentials.
- [ ] Confirm the rollback operator and review the rendered isolated Compose
  configuration, firewall/interface, collision inventory, immutable image,
  separate configuration/backup and deployment/generation IDs. Run installed-host
  header/cache probes before any approved hardware use.

## 2. Bind exact artifacts and proof

- [ ] Build the accepted F storage baseline plus G target/test APKs with the same
  retained local signer; independently audit hashes, signer, package names,
  unchanged version 13, isolation overlay and target/test roles. CI inspection
  pairs are ephemeral and are not approved for physical installation.
- [ ] Privately populate `tools/phase_g/templates/plan.json` only after the
  independent native/staging receipts pass. Bind the approved source SHA,
  immutable server pin, endpoint image and identity, receipt digest, device
  selection and two synthetic favourite keys/accounts; do not commit the plan.
- [ ] Review the exact plan digest and a time-bounded action allowlist with the
  owner; create matching private approval only after independent plan/runner
  review and explicit owner GO. No credentials in command arguments or receipts.

## 3. Execute only after separate GO

Use the guarded physical runner and procedure in [Phase G](PHASE_G_PILOT.md).
First run a non-mutating offline plan verification. Validate actual hardware
identity, trust, installed package and signer on every approved action.
Test same-signer seed/upgrade/reopen, manual opt-in scope and stop/retry behavior,
recovery retain-only and secure hardware storage. Keep reboot, lock/key
invalidation and any abrupt-loss exercise separately reviewed and safe; never
interrupt a personal device or claim emulator proof as hardware evidence.

A failed check means stop the isolated pilot, revoke its synthetic session and
retain intact evidence; do not clear, uninstall, downgrade, roll back generation,
or modify the production host. No real music library, background/live sync,
release, public exposure or main merge is authorized by this checklist.

## 4. Real-data gate (separate design/review)

Before real data activation, explicitly design and prove legacy occurrence
evidence recovery, multi-generation ancestry, over-budget audit handling and
normal user-facing recovery. Preserve immutable old partitions and evidence,
require explicit review and never infer replay approval. Do not claim completion
from retain-only synthetic recovery or successful physical smoke tests.
