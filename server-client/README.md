# GrooveDL Server client — isolated 0.9.0 development

Phase A introduced this module without an application dependency. Phase B uses
its local-only exact JSON and independent installation identity primitives; see
[the Phase B storage report](../docs/LOCAL_PERSISTENCE_PHASE_B.md). It has no server
Application hook, WorkManager job, authentication UI, playback adapter or live resource synchronization.
`ServerSessionManager.liveSynchronizationAllowed` is unconditionally false.

Phase C adds isolated typed resource adapters, durable chunked storage, wire intent,
conflict evidence and explicit generation staging. The production resource access
factory remains closed; tests inject synthetic access. See [the Phase C architecture
and acceptance evidence](../docs/RESOURCE_TRANSPORT_PHASE_C.md).

See [the architecture and review handoff](../docs/SERVER_FOUNDATION_PHASE_A.md).

All APIs are blocking and must be called on a background executor. An eventual UI
must obtain explicit origin/deployment approval and explicit activation on every
process start. Constructing a manager never decrypts or transmits a credential.
Exceptions contain static diagnostics; callers must not log raw transport bodies,
input fields or credential storage. A failed durable disable is reported as
`STORAGE_BLOCKED`, and requires successful `recoverStorage()` followed by a fresh
explicit login. `LogoutOutcome` distinguishes local completion from uncertain
remote revocation. It is associated with the initiating epoch, not a newer login.

Platform storage tests must run in a disposable emulator/test UID. They are not a
reason to install a test build over an existing music installation.
