package dev.aurapilot.link

import java.io.IOException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject

enum class LinkState { OFF, CONNECTING, ONLINE, WAITING, ASLEEP, NOT_PAIRED }

/** Where the pairing is kept; saving must be durable before it returns. */
interface PairingStore {
    fun credentials(): Credentials?
    fun save(credentials: Credentials?)
    fun sdkToken(): String?
}

/** Keeps one session alive between [start] and [stop]. */
class LinkRunner(
    private val store: PairingStore,
    private val api: MuseApi,
    private val register: (Credentials) -> JSONObject,
    private val run: (String, JSONObject) -> JSONObject,
    private val onState: (LinkState) -> Unit,
    private val refreshRetryMs: Long = 300_000,
    private val log: (String) -> Unit = {},
    private val worn: () -> Boolean = { true },
) {
    private inner class Job {
        @Volatile var stopped = false
        @Volatile var session: LinkSession? = null
        @Volatile var node: String? = null
        val wake = Semaphore(0)
        fun report(state: LinkState) { if (!stopped) onState(state) }
    }
    @Volatile private var job: Job? = null
    private var nextWake = 0L
    /** The server does not let this device wake the Muse, so the user has to, with the Muse app. */
    @Volatile var wakeRefused = false
        private set

    /** The connection and this device's id on it, while there is one. */
    internal fun current(): Pair<LinkSession, String>? = job?.let { job -> job.session?.let { s -> job.node?.let { s to it } } }

    @Synchronized fun start() {
        if (job != null) return
        val job = Job().also { this.job = it }
        thread(name = "muse-link", isDaemon = true) {
            try { loop(job) } finally { synchronized(this) { if (this.job === job) this.job = null } }
        }
    }

    /** The glasses are back on: try now instead of after the long wait. */
    fun nudge() { job?.let { if (it.session == null) it.wake.release() } }

    /** Commands already waiting never start. */
    @Synchronized fun stop() {
        job?.run { stopped = true; session?.close(); wake.release() }
        job = null
        onState(LinkState.OFF)
    }

    private fun loop(job: Job) {
        var failures = 0
        var asleep = false
        while (!job.stopped) {
            if (!asleep) job.report(LinkState.CONNECTING) // a sleeping Muse is retried quietly
            val started = System.nanoTime()
            val outcome = try { once(job) } catch (e: Exception) { log("connection failed: $e"); Outcome.CLOSED }
            if (job.stopped) return
            if (outcome == Outcome.UNPAIRED) {
                synchronized(refreshing) { if (store.credentials()?.nodeId == job.node) store.save(null) }
                return job.report(LinkState.NOT_PAIRED)
            }
            asleep = outcome == Outcome.UNREACHABLE
            job.report(if (asleep) LinkState.ASLEEP else LinkState.WAITING)
            val healthy = System.nanoTime() - started > 30_000_000_000L
            failures = if (healthy) 0 else minOf(failures + 1, 6)
            val base = if (outcome == Outcome.AUTH_REJECTED || outcome == Outcome.FORBIDDEN) 15_000L else 1_000L
            // Only the phone's Muse app can wake a sleeping Muse, so notice soon after the user opened it.
            job.wake.tryAcquire(minOf(maxOf(base, 1_000L shl failures), if (asleep) 15_000L else 60_000L).let { if (worn()) it else maxOf(it, 600_000L) }, TimeUnit.MILLISECONDS)
            job.wake.drainPermits()
        }
    }

    private fun once(job: Job): Outcome {
        var credentials = store.credentials() ?: return Outcome.UNPAIRED
        job.node = credentials.nodeId
        if (System.currentTimeMillis() - credentials.savedAtMs > REFRESH_AGE_MS) {
            credentials = refresh(job, credentials) ?: return Outcome.UNPAIRED
        }
        var (vms, status) = api.vms(credentials.accessToken)
        if (status == 401) {
            credentials = refresh(job, credentials) ?: return Outcome.UNPAIRED
            vms = api.vms(credentials.accessToken).first
        }
        val vm = MuseApi.choose(vms, credentials.preferredVm) ?: return Outcome.FORBIDDEN.also { log("no Muse to connect to: HTTP $status, ${vms.size} listed") }
        val session = LinkSession(api.client, api.socketRequest(vm), register(credentials), run) { wakeRefused = false; job.report(LinkState.ONLINE) }
        job.session = session.start()
        if (job.stopped) session.close()
        val outcome = session.outcome.get()
        log("connection ended: $outcome ${session.reason}")
        job.session = null
        if (outcome == Outcome.UNREACHABLE && !job.stopped && System.nanoTime() >= nextWake) {
            nextWake = System.nanoTime() + 30_000_000_000L
            val answer = askToWake(job, credentials, vm.id)
            wakeRefused = answer in 400..499
            if (wakeRefused) nextWake += 570_000_000_000L
        }
        return outcome
    }

    /** A refusal may only mean that the access token expired: the machine list judges it, as in Meta's own gadgets. */
    private fun askToWake(job: Job, credentials: Credentials, vm: String, renew: Boolean = false): Int {
        val first = api.wake(credentials.accessToken, vm)
        log("asked the Muse to wake: HTTP $first ${if (first in 200..299) "" else api.refusal}")
        if (first != 401 && first != 403) return first
        val judged = api.vms(credentials.accessToken).second
        log("the access token on its own: HTTP $judged")
        if (judged != 401 && !renew) return first
        val fresh = refresh(job, credentials) ?: return first
        return api.wake(fresh.accessToken, vm).also { log("asked again with a new token: HTTP $it ${if (it in 200..299) "" else api.refusal}") }
    }

    /** Asks now, even when the Muse is awake: the server then answers 200 to a device that may wake it. */
    fun tryWake(): Int {
        val job = job ?: return -1
        val credentials = store.credentials() ?: return -1
        val vm = MuseApi.choose(api.vms(credentials.accessToken).first, credentials.preferredVm) ?: return -1
        return askToWake(job, credentials, vm.id, renew = true)
    }

    /**
     * Null when the Muse refused the pair for good. The server accepts a refresh token once more after an answer was
     * lost, never twice, so the attempt is recorded first and an unanswered one waits before it is repeated. A
     * pairing made meanwhile is never overwritten.
     */
    private fun refresh(job: Job, old: Credentials): Credentials? {
        if (old.refreshPending && job.wake.tryAcquire(refreshRetryMs, TimeUnit.MILLISECONDS)) throw IOException("stopped")
        synchronized(refreshing) {
            if (job.stopped || store.credentials() != old) throw IOException("the pairing changed")
            val pending = old.copy(refreshPending = true)
            store.save(pending)
            val (new, status) = api.refresh(old, store.sdkToken(), System.currentTimeMillis())
            if (store.credentials() != pending) throw IOException("the pairing changed")
            if (new != null) return new.also(store::save)
            if (status == 401) return null
            if (status < 500 || status == 503) store.save(old.copy(refreshPending = false)) // the token was not used
            throw IOException("refresh failed: HTTP $status")
        }
    }
    private val refreshing = Any()

    companion object {
        private const val REFRESH_AGE_MS = 3 * 3600 * 1000L
    }
}
