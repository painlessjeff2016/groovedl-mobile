# Phase E — isolated Android ↔ pinned Rust integration

> Historical E acceptance evidence below is pinned to 24ba789. Subsequent
> Phase G isolated adoption uses fe5ed58 for new E/F/G regression runs;
> old captures and source-fixture provenance are not relabeled. See
> [Phase G](PHASE_G_PILOT.md).

Branch: `feature/0.9.0-phase-e-integration`.
Accepted Android parent: `b5606090fdf2b3a183e2fefe655deb04f98cdf41`.
[Authorized handoff](https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-7994107854).
Server source remains pinned at `24ba7894049c2684775121bd0989be40372f3b49`,
0.8.9-alpha.6 / contract 0.4.5-draft. No server source or contract modifications.

## Topology and reproduction

`tools/phase_e_integration.py` creates a new private fixture directory, exports the
exact clean Git source, copies the recorded dependency lock and builds offline.
Two pinned Rust processes bind **127.0.0.1** only. Two loopback HTTPS proxies use
an ephemeral dedicated CA/hostname-validated leaf. Emulator reverse ports route
`https://localhost:18443` and `:18444` to those test listeners. The controller
refuses an existing reserved emulator and starts a new `phase_e_integration` AVD
with separate fresh userdata; it never discovers/connects an installed server.
The proxy requires a generated private nonce for explicit fixture controls.

```sh
python3 tools/phase_e_integration.py \
  --server-source .local-build/phase-d-server \
  --sdk .local-build/sdk --jdk .local-build/jdk \
  --avdmanager .local-build/sdk-tools/cmdline-tools/bin/avdmanager \
  --serial emulator-5582 --avd phase_e_integration --confirm-fixture-only \
  --rust-tests --schema-tests --regressions
```

The source checkout must be clean and at the exact pin. Provision the SDK/JDK,
Rust/cargo cache and API35 default x86_64 image beforehand. All paths are explicit
local fixtures. `--skip-build` reuses already compiled APKs; Rust is always pinned
and built. `--regressions` additionally executes the existing A–D native suites
and process probes. CI's normal workflow compiles the test APK and runs JVM/
Python/lint; it does not claim an emulator or Rust-runtime integration execution.

Test CA/SSL injection and captured-access composition exist **only in Android
instrumentation source**. They use the actual HttpsServerTransport/OkHttp,
ServerSessionManager, Android Keystore, private atomic credential files, native
SQLite, typed engines and B/draft owner adapters. Reflection reaches the existing
internal test seam; it does not enable the public live factory. Release runtime
contains no CA, fixture controls, scheduler or integration entrypoint.

Provider catalogue callbacks are synthetic. No provider login, media download or
real audio is requested. Protocol-malformed packets and boundary failures are
explicit test inputs; delayed/dropped/503/redirect responses are proxy faults and
must be reported separately from actual Rust status results. No trust-all,
cleartext exception, cookie jar or credential replay is added.

## Android-only corrections discovered during E

HttpsServerTransport's query allowlist previously permitted only the four C
journals. The accepted mapping/history engines issue cursor queries too. E adds
only `/api/v1/media/mappings/changes?after=N` and
`/api/v1/history/changes?after=N` with the same canonical nonnegative syntax.
Unpinned/duplicate/additional/encoded query parameters still reject before I/O.
Actual TLS non-replay regression covers both new paths, and actual six-journal
runtime tests exercise them. Public resource access and live-sync flags remain
unchanged. No shared-contract exception was introduced.

A real second database restore rolled back a newly issued staging device. The
server correctly returned 401 before generation validation. GenerationRecovery
now marks that exact stage aborted for current authentication failure as well as
reset/stale-session failure. Aborting is bound to the stage UUID observed before
I/O; late failures cannot abort a replacement or a promoted stage. JVM races
cover both cases; the real restore scenario requires fresh explicit login and
promotion from the original frozen evidence after a fresh six-journal bootstrap.

## Evidence categories and cleanup

The private receipt records source SHA, dependency-lock SHA, Rust toolchain,
binary SHA, Android head/dirty-state, category counts and endpoint/method/status
inventory. Actual Rust responses and injected proxy outcomes are separate.
Held seeds are deliberately terminated and are never passing verifications.
Successful reopened probes compare native immutable state with actual server
state via a second persisted client. Emulator Keystore/process stops/injected
SQLite failures are not hardware-key or physical power-loss evidence.

All fixture services/emulator are stopped; generated passwords/tokens, private
keys, DB/WAL/backups and emulator userdata are removed. Retained receipts contain
no raw request/response bodies or credentials. Exact final results, failures and
cleanup receipts will be recorded after validation. The independent review owns
acceptance; no self-acceptance or deployment follows from a green test run.

The separate [operator runbook](PHASE_E_OPERATOR_RUNBOOK.md) is an unexecuted
checklist. Production UI/dispatcher activation, physical-device/power-loss/user
migration, browser/operator and deployment/live-sync gates remain separate.

## Coverage map and result accounting

| Native group | Actual-runtime checks |
| --- | --- |
| E01 | Authentication, independent stores/origins, opaque identity, MAX expiry, TLS, nonredirect/replay, delayed auth epochs |
| E02 | Explicit B adoption, 530 valid favourites plus retained oversized data, 10,000 stable duplicate occurrences, playlist CAS, isolation |
| E03 | Shared-base CAS, reviewed reconciliation, lost-response replay, intervening edit, 20 MiB response budget rollback and split |
| E04 | Mapping review/set/lookup/unmap, history v2/legacy/v1, immutable replay/conflict, unknown deletion and scrubbed journal |
| E05 | Profiles/selection, deletion conflicts, opaque data, conversion, quality intent, eight quarantine kinds, sanitize/export/account fences |
| E06 | All 20 guarded routes, identity/credential ambiguity, actual 400/401/409/413/415/422/429, MAX cursor and overflow |
| E07 | Actual restart, backup and two restores, reused revision numbers, failed staging, explicit fresh recovery and unchanged evidence |
| E08 | Actual server commit across vault disable and injected native SQLite ack failure, exact uncertain replay |

Seven additional fresh-process verifiers cover before-local-commit, local-commit,
wire-claim, server-commit-before-ack, ack-before-pull, pending-state and immutable
history reservation boundaries. The runner records the actual server current
record at each held seed before killing the app. No seed is a passing test.

The full expected native count is **121**: eight E groups + seven E process
verifiers + 78 existing app methods + 18 existing foundation/storage methods +
ten existing process/playback verifiers. Thirteen held seeds (seven E, six prior)
are separate. These are method executions, not a count of every assertion or
HTTP fixture combination. JVM, Python, Rust, schema commands and actual network
responses have separate totals. No Docker build or real-browser execution is
claimed by this runner.

The per-run receipt inventories every actual method/path/status count separately
from injected proxy responses (including host preflight). Additional network
validation checks those real response bodies against pinned OpenAPI and raw-token
int64 bounds, plus required no-store/dataset header uniqueness. Raw captures are
private, hashed then deleted; no captured bearer or body is published.

Development runs exposed and corrected runner-only issues: old AVD tooling wrote
a relative SDK image path; fixture refresh incorrectly used bootstrap as polling;
a proxy field typo blocked discovery; strict host TLS required proper CA key
usage; quarantine ordinary deletion was correctly rejected by the pinned server
with HTTP 400 rather than the test's assumed conflict. No server code or contract
was changed. The subsequent run passed E8 + seven process verifiers but failed
one of 78 old app tests at a physical mini-player coordinate tap. The fresh AVD
now explicitly stays awake/unlocked and grants the disposable app notification
permission so a fresh-install prompt cannot intercept coordinate taps; this is fixture setup,
not a product/test assertion change. Final exact-head results and any remaining
failures are reported on the linked handoff issue, not inferred from these
development runs. Every completed development fixture reported private cleanup.

The runner records Android commit and dirty state: acceptance evidence must use a
clean source commit and matching compiled APK hashes. Provisioned local tools:
JDK/SDK paths above, API35 default x86_64 emulator image, pinned dependency lock
files in tools/phase_e; tool versions/hashes are included in receipts where
applicable. Gradle compilation, JVM tests, lint and release build can be repeated
using the project's normal tasks; test trust is confined to androidTest.
