package org.groovedl.server

class ExplicitActivationRequired : Exception("Explicit server activation is required.")
class StaleSession : Exception("Server session changed; result ignored.")
class DatasetChanged : Exception("Server identity changed; explicit reconciliation is required.")
class CooldownRequired(val remainingMillis: Long) : Exception("Server authentication cooldown is active.")
enum class AuthPhase { FROZEN, AUTHENTICATED, STORAGE_BLOCKED, SIGNED_OUT }
data class AuthState(val phase: AuthPhase, val epoch: Long, val identity: ServerIdentity?)
data class LogoutOutcome(val epoch: Long, val localComplete: Boolean, val remoteRevocationConfirmed: Boolean)
fun interface MonotonicClock { fun millis(): Long }

/**
 * Blocking background-thread API. No Application hook, scheduler, provider reference or resource sync.
 * Public activation methods represent explicit user actions; creation/startup never sends a request.
 */
class ServerSessionManager(
    private val vault: CredentialVault,
    private val transport: ServerTransport,
    private val clock: MonotonicClock = MonotonicClock { (System.nanoTime() - processStart).coerceAtLeast(0) / 1_000_000 },
    private val jitter: () -> Long = { kotlin.random.Random.nextLong(1, 11) }
) {
    companion object { private val processStart = System.nanoTime() }
    private val stateLock = Any()
    private val storageLock = Any()
    private var epoch = 0L
    private var phase = AuthPhase.FROZEN
    private var active: ServerCredential? = null
    private var diskRevision = 0L
    private data class CachedCooldown(val revision: Long, val operation: String?, val seconds: Long, val deadline: Long)
    private val deadlines = mutableMapOf<ServerOrigin, CachedCooldown>()
    private var pendingCooldown: Pair<ServerOrigin, Long>? = null
    private val ownedOperations = mutableMapOf<String, Long>()
    private fun operation(n: Long): String = java.util.UUID.randomUUID().toString().also { synchronized(stateLock) { ownedOperations[it] = n } }
    private fun owned(id: String?) = synchronized(stateLock) { id != null && id in ownedOperations }
    // This foundation cannot enable resource synchronization, even if a future server reports ready.
    val liveSynchronizationAllowed: Boolean get() = false
    val state: AuthState get() = synchronized(stateLock) { AuthState(phase, epoch, active?.identity) }
    init {
        try { diskRevision = vault.header().revision }
        catch (_: StorageFailure) { phase = AuthPhase.STORAGE_BLOCKED }
    }
    private data class Ticket(val epoch: Long, val origin: ServerOrigin, val deployment: String, val revision: Long)
    private fun api(origin: ServerOrigin) = ServerApi(origin, transport)
    fun discover(origin: ServerOrigin): Discovery = api(origin).discover()
    private fun current(n: Long) = synchronized(stateLock) { epoch == n }
    private fun checkEpoch(n: Long) { if (!current(n)) throw StaleSession() }
    private fun revision(t: Ticket): Long {
        checkEpoch(t.epoch)
        val header = vault.header()
        val earlierOwnWrite = synchronized(stateLock) { header.lastOperation?.let { ownedOperations[it] }?.let { it < t.epoch } == true }
        if (header.revision != t.revision && !earlierOwnWrite) throw StaleSession()
        checkEpoch(t.epoch)
        return header.revision
    }
    private fun check(t: Ticket) { revision(t) }
    private fun prepare(origin: ServerOrigin, deployment: String, explicit: Boolean): Ticket {
        if (!explicit) throw ExplicitActivationRequired()
        uuid4(deployment)
        val n = synchronized(stateLock) {
            if (phase == AuthPhase.STORAGE_BLOCKED) throw StorageFailure()
            epoch++; active = null; phase = AuthPhase.FROZEN; epoch
        }
        try {
            return synchronized(storageLock) {
                checkEpoch(n)
                var header = vault.header(); checkEpoch(n)
                val seconds = header.cooldowns[origin]
                if (seconds != null) {
                    val now = clock.millis().also { require(it >= 0) }
                    val cached = deadlines[origin]
                    val deadline = if (cached?.revision == header.revision && cached.operation == header.lastOperation && cached.seconds == seconds)
                        cached.deadline else RetryAfter.deadline(now, seconds).also {
                            deadlines[origin] = CachedCooldown(header.revision, header.lastOperation, seconds, it)
                        }
                    if (now < deadline) throw CooldownRequired(deadline - now)
                    if (!vault.cooldown(header.revision, origin, 0, operation(n))) throw StaleSession()
                    header = vault.header(); checkEpoch(n)
                    deadlines.remove(origin)
                }
                synchronized(stateLock) { checkEpoch(n); diskRevision = header.revision }
                Ticket(n, origin, deployment, header.revision)
            }
        } catch (e: Exception) { failed(n, e); throw e }
    }
    private fun discovery(t: Ticket): Discovery {
        check(t); val a = api(t.origin)
        val dataset = a.dataset(); check(t)
        if (dataset.deployment != t.deployment) throw DatasetChanged()
        val capabilities = a.capabilities(); check(t)
        return Discovery(t.origin, dataset, capabilities)
    }
    fun login(origin: ServerOrigin, approvedDeployment: String, explicitActivation: Boolean, input: LoginInput): ServerIdentity {
        val t = prepare(origin, approvedDeployment, explicitActivation)
        try {
            // Validate locally before passwords are sent; there is no automatic retry.
            input.json()
            val d = discovery(t)
            val a = api(origin); val issued = a.login(input); check(t)
            val me = a.me(issued.token); check(t)
            if (me.user != issued.user || me.device != issued.device) throw ProtocolFailure()
            val finalDataset = a.dataset(); check(t)
            if (finalDataset != d.dataset) throw DatasetChanged()
            return commit(t, ServerCredential(ServerIdentity(PartitionKey(origin, d.dataset.deployment, me.user, d.dataset.generation), me.device), issued.token))
        } catch (e: Exception) { handle(t, e); throw e }
    }
    fun activateStored(origin: ServerOrigin, approvedDeployment: String, explicitActivation: Boolean): ServerIdentity {
        val t = prepare(origin, approvedDeployment, explicitActivation)
        try {
            val stored = vault.credential() ?: throw ExplicitActivationRequired(); check(t)
            if (stored.identity.partition.origin != origin || stored.identity.partition.deployment != approvedDeployment) throw DatasetChanged()
            val d = discovery(t)
            if (d.dataset.generation != stored.identity.partition.generation) throw DatasetChanged()
            val me = api(origin).me(stored.token); check(t)
            if (me.user != stored.identity.partition.account || me.device != stored.identity.device) throw ProtocolFailure()
            val last = api(origin).dataset(); check(t)
            if (last != d.dataset) throw DatasetChanged()
            return commit(t, stored)
        } catch (e: Exception) { handle(t, e); throw e }
    }
    private fun commit(t: Ticket, credential: ServerCredential): ServerIdentity = synchronized(storageLock) {
        val before = revision(t)
        if (!vault.save(before, credential, operation(t.epoch))) throw StaleSession()
        val revision = before + 1
        val accepted = synchronized(stateLock) {
            if (epoch != t.epoch) false else {
                diskRevision = revision; active = credential; phase = AuthPhase.AUTHENTICATED
                true
            }
        }
        if (!accepted) {
            // Serialized CAS cleanup cannot erase a newer manager's credential.
            vault.save(revision, null, operation(t.epoch))
            throw StaleSession()
        }
        credential.identity
    }
    private fun failed(n: Long, e: Exception) = synchronized(stateLock) {
        if (epoch == n) {
            active = null
            phase = if (e is StorageFailure) AuthPhase.STORAGE_BLOCKED else AuthPhase.FROZEN
        }
    }
    private fun handle(t: Ticket, e: Exception) {
        if (!current(t.epoch)) return
        if (e is ServerFailure && e.status == 401) {
            val invalidated = synchronized(stateLock) {
                if (epoch != t.epoch) return
                epoch++; active = null; phase = AuthPhase.FROZEN; epoch
            }
            disable(invalidated, t.revision)
        } else if (e is ServerFailure && e.status == 429) {
            try {
                synchronized(storageLock) {
                    val before = revision(t)
                    val seconds = RetryAfter.add(e.retrySeconds ?: 300, jitter().also { require(it in 1..10) })
                    val op = operation(t.epoch)
                    if (!vault.cooldown(before, t.origin, seconds, op)) throw StaleSession()
                    synchronized(stateLock) {
                        checkEpoch(t.epoch); diskRevision = before + 1
                        deadlines[t.origin] = CachedCooldown(before + 1, op, seconds, RetryAfter.deadline(clock.millis(), seconds))
                    }
                }
            } catch (storage: Exception) {
                synchronized(stateLock) { if (epoch == t.epoch) pendingCooldown = t.origin to RetryAfter.add(e.retrySeconds ?: 300, 10) }
                failed(t.epoch, StorageFailure()); return
            }
            failed(t.epoch, e)
        } else failed(t.epoch, e)
    }
    private fun disable(n: Long, expected: Long): Boolean = synchronized(storageLock) {
        if (!current(n)) return@synchronized false
        try {
            val saved = vault.save(expected, null, operation(n))
            var h = vault.header()
            if (!saved && h.enabled) {
                if (!owned(h.lastOperation) || !current(n) || !vault.save(h.revision, null, operation(n))) throw StaleSession()
                h = vault.header()
            }
            synchronized(stateLock) {
                checkEpoch(n); active = null; diskRevision = h.revision; phase = AuthPhase.SIGNED_OUT
            }
            true
        } catch (_: Exception) {
            synchronized(stateLock) { if (epoch == n) { active = null; phase = AuthPhase.STORAGE_BLOCKED } }
            false
        }
    }
    fun logout(revokeOnline: Boolean): LogoutOutcome {
        val captured: Triple<Long, Long, ServerCredential?> = synchronized(stateLock) {
            val old = active; epoch++; active = null; phase = AuthPhase.FROZEN
            Triple(epoch, diskRevision, old)
        }
        val complete = disable(captured.first, captured.second)
        var confirmed = false
        if (complete && revokeOnline && captured.third != null) {
            val c = captured.third!!
            try { api(c.identity.partition.origin).logout(c.token); confirmed = true }
            catch (e: ServerFailure) { confirmed = e.status == 401 }
            catch (_: Exception) { /* No usable deferred bearer and no mutation of a newer session. */ }
        }
        return LogoutOutcome(captured.first, complete, confirmed)
    }
    fun recoverStorage(): Boolean {
        val n = synchronized(stateLock) {
            if (phase != AuthPhase.STORAGE_BLOCKED) return false
            epoch++; active = null; phase = AuthPhase.FROZEN; epoch
        }
        return synchronized(storageLock) {
            try {
                checkEpoch(n)
                var header = vault.header()
                // Check ownership before writing a cooldown operation ID onto the record.
                val expected = synchronized(stateLock) { diskRevision }
                if (header.enabled && header.revision != expected && !owned(header.lastOperation)) throw StaleSession()
                val cooldown = synchronized(stateLock) { pendingCooldown }
                if (cooldown != null) {
                    if (!vault.cooldown(header.revision, cooldown.first, cooldown.second, operation(n))) throw StaleSession()
                    header = vault.header()
                }
                // An already enabled record changed by another manager is not ours to erase.
                if (header.enabled && header.revision != expected && !owned(header.lastOperation)) throw StaleSession()
                if (!vault.save(header.revision, null, operation(n))) throw StaleSession()
                val after = vault.header(); checkEpoch(n)
                synchronized(stateLock) {
                    checkEpoch(n); diskRevision = after.revision; pendingCooldown = null; phase = AuthPhase.SIGNED_OUT
                }
                true
            } catch (_: Exception) { failed(n, StorageFailure()); false }
        }
    }
    private fun <T> authenticated(action: (ServerApi, BearerToken) -> T): T {
        val pair = synchronized(stateLock) {
            if (phase != AuthPhase.AUTHENTICATED) throw ExplicitActivationRequired()
            val c = active ?: throw ExplicitActivationRequired()
            Ticket(epoch, c.identity.partition.origin, c.identity.partition.deployment, diskRevision) to c
        }
        val (t, c) = pair
        try {
            check(t)
            val a = api(t.origin)
            val dataset = a.dataset(); check(t)
            if (dataset != DatasetIdentity(c.identity.partition.deployment, c.identity.partition.generation)) throw DatasetChanged()
            val result = action(a, c.token); check(t)
            val after = a.dataset(); check(t)
            if (after != dataset) throw DatasetChanged()
            return result
        } catch (e: Exception) { handle(t, e); throw e }
    }
    /** Production resource networking remains unconditionally closed in this milestone. */
    fun resourceAccess(): ResourceAccess = throw LiveSynchronizationDisabled()
    /** Module-internal seam for synthetic contract tests; no app/release caller or scheduler. */
    internal fun isolatedResourceAccess(): ResourceAccess {
        val captured = synchronized(stateLock) {
            if(phase!=AuthPhase.AUTHENTICATED)throw ExplicitActivationRequired()
            val c=active?:throw ExplicitActivationRequired()
            Ticket(epoch,c.identity.partition.origin,c.identity.partition.deployment,diskRevision) to c
        }
        val (t,c)=captured
        return object:ResourceAccess {
            override val partition=c.identity.partition
            override fun check() { check(t);synchronized(stateLock){if(phase!=AuthPhase.AUTHENTICATED||active!==c)throw StaleSession()} }
            override fun commit(block:()->Unit) = commit({},block)
            override fun commit(afterWait:()->Unit, block:()->Unit) {
                check();afterWait() // Caller holds the local owner lease through block; no manager/vault lock during reads.
                vault.withRevision(t.revision) {
                    synchronized(stateLock) {
                        checkEpoch(t.epoch)
                        if(phase!=AuthPhase.AUTHENTICATED||active!==c)throw StaleSession()
                        block() // Shared backing-file revision lock covers the actual native commit.
                    }
                }
            }
            override fun freeze() { synchronized(stateLock){if(epoch==t.epoch){epoch++;active=null;phase=AuthPhase.FROZEN}} }
            override fun rateLimited(seconds:Long) {
                check();val failure=ServerFailure(429,"rate_limited",seconds)
                handle(t,failure);throw failure
            }
            override fun exchangeD(route:PhaseDRoute,after:Long?,body:ByteArray?):ServerResponse {
                need((route.method=="POST")== (body!=null));need(body==null||body.size<=route.limit)
                need((route in setOf(PhaseDRoute.MAPPING_CHANGES,PhaseDRoute.HISTORY_CHANGES))==(after!=null))
                if(after!=null)need(after>=0)
                return request(route.path+(after?.let{"?after=$it"}?:""),route.method,body,route.accountAssertion)
            }
            override fun exchange(resource:Resource,path:String,method:String,body:ByteArray?):ServerResponse = request(path,method,body,false)
            private fun request(path:String,method:String,body:ByteArray?,assertAccount:Boolean):ServerResponse {
                check()
                try {
                    val headers=mapOf("Accept" to "application/json","Authorization" to "Bearer "+c.token.value,
                        "X-GrooveDL-Deployment" to partition.deployment,"X-GrooveDL-Generation" to partition.generation)+
                        (if(body!=null)mapOf("Content-Type" to "application/json")else emptyMap())+
                        (if(assertAccount)mapOf("X-GrooveDL-Account" to partition.account)else emptyMap())
                    val result=transport.execute(ServerRequest(partition.origin,method,path,headers,body,20971520))
                    // A 401 must reach the epoch freeze before ANY durable read/lock wait.
                    if(result.status==401){checkEpoch(t.epoch);handle(t,ServerFailure(401,"unauthorized"));throw ServerFailure(401,"unauthorized")}
                    check();return result
                }catch(e:Exception){if(e is ServerFailure&&e.status==401)throw e;checkEpoch(t.epoch);throw e}
            }
        }
    }
    fun verifySession(): Me = authenticated { a, token ->
        a.me(token).also {
            val expected = state.identity ?: throw StaleSession()
            if (it.user != expected.partition.account || it.device != expected.device) throw ProtocolFailure()
        }
    }
    fun devices(): List<ServerDevice> = authenticated { a, token -> a.devices(token) }
    fun revokeDevice(id: String) = authenticated { a, token -> a.revoke(token, id) }
    fun revokeOtherDevices(): Long = authenticated { a, token -> a.revokeOthers(token) }
    fun clearInactiveDevices(): Long = authenticated { a, token -> a.clearInactive(token) }
}
