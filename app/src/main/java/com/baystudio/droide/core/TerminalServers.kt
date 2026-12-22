package com.baystudio.droide.core

import android.content.Context
import com.baystudio.droide.core.storage.StorageLaunchPurpose
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One foreground command per Ubuntu tab. Its process, pipes and forwarding job have the same
 * lifetime, independent of the composition. No process/port lookup or human PTY input.
 */
internal class TerminalServers(
    private val parent: CoroutineScope,
    val wifi: ServerWifi,
    private val hold: (ready: () -> Unit, stop: () -> Unit) -> AutoCloseable?,
    private val spawn: suspend (CoroutineScope, Request, String) -> HostedStdioProcess,
) {
    class Request(val command: String, val port: Int, val https: Boolean = false) {
        init {
            require(port in 1024..65535)
            require(command.isNotBlank() && command.length <= 2048 && command.none { it.isISOControl() })
        }
    }

    enum class Phase { IDLE, STARTING, ACTIVE, STOPPING, EXITED }
    enum class Issue { SERVICE, START, PORT, ADDRESS_IN_USE, NOT_LISTENING, WIFI, FORWARD, CLEANUP }
    data class State(
        val phase: Phase = Phase.IDLE,
        val target: InetSocketAddress? = null,
        val https: Boolean = false,
        val ready: Boolean = false,
        val sharing: WifiLan? = null,
        val changing: Boolean = false,
        val exit: Int? = null,
        val issue: Issue? = null,
        // A new run on the same tab and port must never inherit a previous agent request.
        val runId: String? = null,
        val port: Int? = null,
    ) {
        val busy get() = phase != Phase.IDLE && phase != Phase.EXITED
        val localUrl get() = target?.let { TerminalPorts.Hint(it.port, https).url(it.hostString) }
        val lanUrl get() = sharing?.let { TerminalPorts.Hint(requireNotNull(target).port, https).url(it.host) }
    }

    private val status = MutableStateFlow(State())
    val state = status.asStateFlow()
    private val log = StringBuilder()
    private var worker: Job? = null
    private var finished: Job? = null
    private var relay: Job? = null
    private var process: HostedStdioProcess? = null
    private var owner: CoroutineScope? = null
    private var closed = false
    private var last: Request? = null

    fun logs(): String = Ansi.strip(synchronized(log) { log.toString() })
    private fun append(value: String) = synchronized(log) {
        log.append(value.takeLast(LOG_SIZE))
        if (log.length > LOG_SIZE) log.delete(0, log.length - LOG_SIZE)
    }

    /** Command text stays inside the permission review. It is never part of the status payload. */
    @Synchronized fun reviewedRequest(runId: String): Request? =
        last?.takeIf { !closed && status.value.runId == runId }

    @Synchronized fun start(request: Request): Boolean {
        if (closed || !parent.isActive || worker != null || status.value.issue == Issue.CLEANUP) return false
        synchronized(log) { log.clear() }
        last = request
        status.value = State(phase = Phase.STARTING, runId = java.util.UUID.randomUUID().toString(),
            port = request.port, https = request.https)
        val job = parent.launch(Dispatchers.IO, start = CoroutineStart.LAZY) { runServer(request) }
        val done = Job()
        worker = job
        finished = done
        job.invokeOnCompletion {
            synchronized(this) {
                worker = null
                status.value = status.value.copy(phase = Phase.EXITED, target = null,
                    ready = false, sharing = null, changing = false)
            }
            done.complete()
        }
        job.start()
        return true
    }

    /** Runs to completion once requested. The caller's panel may close while the old process is stopping. */
    suspend fun restart() {
        val request = synchronized(this) { last } ?: return
        withContext(NonCancellable) {
            stop()?.join()
            synchronized(this@TerminalServers) { if (last === request) start(request) }
        }
    }

    /** The returned job completes after the final state is published, so another start can follow it. */
    @Synchronized fun stop(): Job? {
        val job = worker ?: return null
        status.value = status.value.copy(phase = Phase.STOPPING, sharing = null)
        job.cancel()
        return finished
    }

    @Synchronized fun close(): Job? {
        closed = true
        last = null
        return stop()
    }

    @Synchronized private fun issue(problem: Issue) {
        status.value = status.value.copy(issue = problem)
    }

    private suspend fun runServer(request: Request) {
        val job = currentCoroutineContext().job
        val acquired = CompletableDeferred<Unit>()
        val lease = try {
            hold({ acquired.complete(Unit) }, { job.cancel() })
        } catch (_: SecurityException) { null }
        try {
            if (lease == null || withTimeoutOrNull(5000) { acquired.await() } == null) {
                issue(Issue.SERVICE)
                return
            }
            // Keep managed listeners distinct from app-internal 127.0.0.1 OAuth/debug sockets.
            // A fresh alias on every launch also prevents old tunnels following a restart.
            val bytes = ByteArray(4).also { SecureRandom().nextBytes(it) }
            bytes[0] = 127
            bytes[1] = ((bytes[1].toInt() and 127) + 1).toByte()
            // The JDK rejects 127.x.x.255 as a broadcast address.
            bytes[3] = ((bytes[3].toInt() and 127) + 1).toByte()
            val address = InetAddress.getByAddress(bytes)
            val target = InetSocketAddress(address, request.port)
            // A bound, non-listening socket on another loopback alias prevents the usual
            // accidental 0.0.0.0 bind on this port. Never occupy the app's 127.0.0.1.
            bytes[1] = 254.toByte()
            Socket(Proxy.NO_PROXY).use { guard ->
                try {
                    guard.reuseAddress = false
                    guard.bind(InetSocketAddress(InetAddress.getByAddress(bytes), request.port))
                    ServerSocket().use { it.bind(target) }
                } catch (_: java.net.BindException) {
                    issue(Issue.PORT)
                    return
                }
                currentCoroutineContext().ensureActive()
                supervise(request, target)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (status.value.issue != Issue.CLEANUP) issue(Issue.START)
            append(failure.message.orEmpty())
        } finally {
            if (lease != null) runCatching { lease.close() }.onFailure {
                if (status.value.issue != Issue.CLEANUP) issue(Issue.SERVICE)
            }
        }
    }

    /** A command that opened another address than its own HOST. The log tells a refused bind apart. */
    private fun unopened() = if (TerminalPorts.addressInUse(logs())) Issue.ADDRESS_IN_USE else Issue.NOT_LISTENING

    private suspend fun supervise(request: Request, target: InetSocketAddress) = coroutineScope {
        // Cancelling the worker must not kill the process before it was asked to finish.
        val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val child = try {
            spawn(lifetime, request, requireNotNull(target.address.hostAddress))
        } catch (failure: Throwable) {
            lifetime.cancel()
            throw failure
        }
        try {
            ensureActive()
            synchronized(this@TerminalServers) {
                ensureActive()
                process = child
                owner = this
                status.value = status.value.copy(phase = Phase.ACTIVE, target = target)
            }
            // Leave stdin open. esbuild and Tailwind watchers exit on EOF. child.close() closes it.
            val readers = listOf(child.stdout, child.stderr).map { stream -> launch { drain(stream) } }
            val startup = launch {
                for (pause in listOf(100L, 200L, 400L, 800L, 1500L, 3000L, 5000L)) {
                    delay(pause)
                    if (checkTarget(target, child)) return@launch
                }
                synchronized(this@TerminalServers) {
                    if (!status.value.ready && status.value.issue == null) issue(unopened())
                }
            }
            val code = child.awaitExit()
            startup.cancel()
            synchronized(this@TerminalServers) {
                relay?.cancel()
                status.value = status.value.copy(exit = code, sharing = null, phase = Phase.STOPPING)
            }
            withTimeoutOrNull(500) { readers.joinAll() }
            synchronized(this@TerminalServers) {
                if (code != 0 && !status.value.ready && unopened() == Issue.ADDRESS_IN_USE) issue(Issue.ADDRESS_IN_USE)
            }
        } finally {
            synchronized(this@TerminalServers) {
                process = null
                owner = null
                relay?.cancel()
            }
            withContext(NonCancellable) {
                // Ctrl+C first, so a server can save its data. close() ends whatever is left.
                runCatching {
                    if (child.isAlive && child.interrupt()) withTimeoutOrNull(STOP_GRACE_MS) { child.awaitExit() }
                }
                try {
                    child.close()
                    child.awaitExit()
                    check(!child.isAlive)
                } catch (_: Exception) { issue(Issue.CLEANUP) }
                finally { lifetime.cancel() }
            }
        }
    }

    private fun drain(stream: InputStream) {
        val buffer = CharArray(2048)
        try {
            stream.reader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    append(String(buffer, 0, n))
                }
            }
        } catch (_: java.io.IOException) { /* Process stop closes both pipes. */ }
    }

    private fun checkTarget(target: InetSocketAddress, child: HostedStdioProcess): Boolean {
        val ready = child.isAlive && TerminalPorts.check(target.address, target.port) == TerminalPorts.Probe.OPEN
        synchronized(this) {
            if (child === process && status.value.phase == Phase.ACTIVE) {
                status.value = status.value.copy(ready = ready, issue = if (ready) null else status.value.issue)
            }
        }
        return ready
    }

    suspend fun recheck(expectedRun: String? = null) = withContext(Dispatchers.IO) {
        val (target, child) = synchronized(this@TerminalServers) {
            if (expectedRun != null) check(status.value.runId == expectedRun) { "Server changed" }
            (status.value.target ?: return@withContext) to (process ?: return@withContext)
        }
        if (!checkTarget(target, child)) synchronized(this@TerminalServers) {
            if (process === child && !status.value.ready) {
                relay?.cancel()
                issue(unopened())
            }
        }
    }

    /** Confirmation is tied to the exact process target and network shown in the dialog. */
    @Synchronized fun share(expected: InetSocketAddress, network: WifiLan): Boolean {
        val scope = owner ?: return false
        val child = process ?: return false
        val current = status.value
        if (closed || relay != null || current.phase != Phase.ACTIVE || current.target != expected || !current.ready) return false
        status.value = current.copy(changing = true, issue = null)
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                if (!checkTarget(expected, child)) {
                    issue(Issue.NOT_LISTENING)
                    return@launch
                }
                LanForwarder.forward(wifi, network, expected, { child.isAlive }) {
                    synchronized(this@TerminalServers) {
                        ensureActive()
                        status.value = status.value.copy(sharing = network, changing = false)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: WifiChanged) { issue(Issue.WIFI) }
            catch (_: java.net.ConnectException) {
                synchronized(this@TerminalServers) {
                    status.value = status.value.copy(ready = false, issue = Issue.NOT_LISTENING)
                }
            }
            catch (_: Exception) { issue(Issue.FORWARD) }
        }
        relay = job
        job.invokeOnCompletion {
            synchronized(this) {
                relay = null
                status.value = status.value.copy(sharing = null, changing = false)
            }
        }
        job.start()
        return true
    }

    @Synchronized fun unshare() {
        relay?.let {
            status.value = status.value.copy(changing = true)
            it.cancel()
        }
    }

    companion object {
        private const val LOG_SIZE = 8192
        internal const val STOP_GRACE_MS = 5000L

        /** Python holds back print() output when stdout is not a terminal, so the server log would stay empty. */
        internal fun environment(host: String, port: Int) =
            mapOf("HOST" to host, "PORT" to port.toString(), "PYTHONUNBUFFERED" to "1")

        /** Same shared storage access and folder export behavior as a command typed in this tab. */
        internal fun processHost(workspace: File, scope: CoroutineScope) =
            LocalLinuxProcessHost(workspace, scope, storagePurpose = StorageLaunchPurpose.USER_TERMINAL)

        fun create(context: Context, workspace: File, scope: CoroutineScope, checkRoot: () -> Unit): TerminalServers {
            val app = context.applicationContext
            return TerminalServers(scope, AndroidServerWifi(app), { ready, stop ->
                DevelopmentForegroundService.startServer(app, ready, stop)?.let { token ->
                    AutoCloseable { DevelopmentForegroundService.finish(app, token) }
                }
            }) { lifetime, request, host ->
                checkRoot()
                val runtime = processHost(workspace, lifetime)
                checkRoot()
                runtime.start(
                    listOf("/bin/bash", "-c", request.command),
                    environment(host, request.port),
                )
            }
        }
    }
}
