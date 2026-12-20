package com.baystudio.droide.core

import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class OpenRouterLoginTest {
    private class Fixture {
        var pending = ""
        val exchanges = AtomicInteger()
        val commits = AtomicInteger()
        var lastVerifier = ""
        var beforeCommit: suspend () -> Unit = {}
        val login = OpenRouterLogin(
            Mutex(), { pending }, { pending = it; true },
            exchange = { code, verifier ->
                assertEquals("one-use-code", code)
                lastVerifier = verifier
                exchanges.incrementAndGet()
                beforeCommit()
                "simulated-key"
            },
            commit = { key, guard ->
                assertEquals("simulated-key", key)
                assertTrue(guard())
                commits.incrementAndGet()
                ProviderConnectionBackend.Connected(
                    ProviderConnectionBackend.Snapshot(OpenRouterFree.ID, ProviderConnectionBackend.Status.CONNECTED),
                    listOf(OpenRouterFree.AUTO),
                )
            },
        )
    }

    private fun send(port: Int, target: String, host: String = "localhost:$port"): String =
        Socket("127.0.0.1", port).use {
            it.soTimeout = 4000
            it.getOutputStream().write("GET $target HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            it.getInputStream().bufferedReader().readText()
        }

    @Test fun browserRoundTripIsBoundToTheEncryptedAttemptAndDoesNotEchoTheCode() = runBlocking {
        val fixture = Fixture()
        val ready = CompletableDeferred<OpenRouterLogin.Prompt>()
        val result = async { fixture.login.signIn(OpenRouterLogin.Mode.BROWSER) { ready.complete(it) } }
        val prompt = withTimeout(5000) { ready.await() }
        val url = requireNotNull(prompt.url).toHttpUrl()
        assertEquals("https", url.scheme)
        assertEquals("openrouter.ai", url.host)
        assertEquals("/auth", url.encodedPath)
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        val callback = requireNotNull(url.queryParameter("callback_url")).toHttpUrl()
        assertEquals("localhost", callback.host)
        val state = url.queryParameter("state")
        val target = callback.encodedPath + "?state=$state&code=one-use-code"
        assertTrue(send(callback.port, target, "example.org").contains("404 Not Found"))
        assertTrue(send(callback.port, target + "&code=another").contains("404 Not Found"))
        assertTrue(send(callback.port, target.replace("state=$state", "state=other")).contains("404 Not Found"))
        val response = send(callback.port, target)
        assertTrue(response.contains("200 OK"))
        assertFalse(response.contains("one-use-code"))
        assertTrue(response.contains("Cache-Control: no-store"))
        assertTrue(OpenRouterLoopback.claimReturn("com.baystudio.droide.oauth://openrouter/return?ticket=$state"))
        assertFalse(OpenRouterLoopback.claimReturn("com.baystudio.droide.oauth://openrouter/return?ticket=$state"))
        assertNotNull(withTimeout(5000) { result.await() })
        assertEquals("", fixture.pending)
        assertEquals(1, fixture.commits.get())
        val derived = MessageDigest.getInstance("SHA-256").digest(fixture.lastVerifier.toByteArray())
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(derived), url.queryParameter("code_challenge"))
        assertFalse(prompt.url.orEmpty().contains(fixture.lastVerifier))
        assertNull(fixture.login.signIn(OpenRouterLogin.Mode.RESUME) { fail("Replayed") })
        assertTrue(runCatching { Socket("127.0.0.1", callback.port).close() }.isFailure)
    }

    @Test fun invalidOrAmbiguousCallbacksNeverWin() {
        val session = OpenRouterLogin.Attempt.create(10121)
        val path = session.path
        val target = "$path?state=${session.state}&code=one-use-code"
        assertEquals("one-use-code", session.callbackCode(target))
        listOf("$path?code=x", "$path?state=${session.state}&code=", "$target&state=two", "$target&error=no",
            "$target#fragment", "http://localhost:10121$target", "$target%0A", "/../$target",
            "$target&%63ode=y", "$target" + "a".repeat(4096), "/other?error=no"
        ).forEach { assertNull(session.callbackCode(it)) }
        assertThrows(OpenRouterLogin.Denied::class.java) { session.callbackCode("$path?error=access_denied") }
    }

    @Test fun onlyTheCurrentManualAttemptCanRedeemItsCode() = runBlocking {
        val fixture = Fixture()
        val first = CompletableDeferred<OpenRouterLogin.Prompt>()
        val stale = async {
            runSuspendCatching { fixture.login.signIn(OpenRouterLogin.Mode.CODE) { first.complete(it) } }
        }
        val prompt = withTimeout(5000) { first.await() }
        assertNull(requireNotNull(prompt.url).toHttpUrl().queryParameter("callback_url"))
        fixture.login.signIn(OpenRouterLogin.Mode.CODE) {
            assertNotEquals(prompt.id, it.id)
            fixture.login.cancel(prompt.id)
            assertTrue(prompt.submit("one-use-code"))
            assertTrue(stale.await().exceptionOrNull() is OpenRouterLogin.Expired)
            assertTrue(it.submit("one-use-code"))
            assertFalse(it.submit("one-use-code"))
        }
        assertEquals(1, fixture.exchanges.get())
        assertEquals(1, fixture.commits.get())
    }

    @Test fun resumesManualChallengeAndRejectsExpiredOrFutureTimestamps() = runBlocking {
        val fixture = Fixture()
        val session = OpenRouterLogin.Attempt.create(0)
        fixture.pending = session.serialize()
        fixture.login.signIn(OpenRouterLogin.Mode.RESUME) {
            assertNull(it.url)
            assertTrue(it.manual)
            assertEquals(session.state, it.id)
            assertTrue(it.submit("one-use-code"))
        }
        assertEquals(1, fixture.commits.get())
        assertThrows(OpenRouterLogin.Expired::class.java) { session.remaining(System.currentTimeMillis() + 601000) }
        assertThrows(OpenRouterLogin.Expired::class.java) { session.remaining(0) }
        assertEquals("", fixture.pending)
    }

    @Test fun cancellationDuringExchangePreventsDurableChanges() = runBlocking {
        val fixture = Fixture()
        val exchanged = CompletableDeferred<Unit>()
        fixture.beforeCommit = { exchanged.complete(Unit); awaitCancellation() }
        val work = launch { fixture.login.signIn(OpenRouterLogin.Mode.CODE) { it.submit("one-use-code") } }
        withTimeout(5000) { exchanged.await(); work.cancelAndJoin() }
        assertEquals(0, fixture.commits.get())
        assertEquals("", fixture.pending)
    }

    @Test fun cancelledBrowserReleasesSocketAndResumesAfterRecreation() = runBlocking {
        val fixture = Fixture()
        val ready = CompletableDeferred<OpenRouterLogin.Prompt>()
        val work = launch { fixture.login.signIn(OpenRouterLogin.Mode.BROWSER) { ready.complete(it) } }
        val prompt = withTimeout(5000) { ready.await() }
        val attempt = checkNotNull(OpenRouterLogin.Attempt.restore(fixture.pending))
        withTimeout(3000) { work.cancelAndJoin() }
        assertTrue(runCatching { Socket("127.0.0.1", attempt.port).close() }.isFailure)
        val rebound = CompletableDeferred<Unit>()
        val next = async {
            fixture.login.signIn(OpenRouterLogin.Mode.RESUME) {
                assertEquals(prompt.id, it.id)
                assertNull(it.url)
                rebound.complete(Unit)
            }
        }
        withTimeout(5000) { rebound.await() }
        send(attempt.port, "${attempt.path}?state=${attempt.state}&code=one-use-code")
        assertNotNull(withTimeout(5000) { next.await() })
        assertEquals(1, fixture.commits.get())
    }

    @Test fun expiredResumeRemovesThePendingVerifierBeforeOpeningAnySocket() = runBlocking {
        val fixture = Fixture()
        fixture.pending = OpenRouterLogin.Attempt("a".repeat(43), "b".repeat(43), 12001, 0L).serialize()
        val result = runSuspendCatching {
            fixture.login.signIn(OpenRouterLogin.Mode.RESUME) { fail("Expired prompt") }
        }
        assertTrue(result.exceptionOrNull() is OpenRouterLogin.Expired)
        assertEquals("", fixture.pending)
        assertEquals(0, fixture.exchanges.get())
    }

    @Test fun neverSendsAnApiKeyOrUrlFromTheCodeField() = runBlocking {
        val fixture = Fixture()
        for (bad in listOf("sk-or-fake-key", "https://example.invalid", "one\ntwo")) {
            val failure = runSuspendCatching {
                fixture.login.signIn(OpenRouterLogin.Mode.CODE) { it.submit(bad) }
            }.exceptionOrNull()
            assertTrue(failure is OpenRouterLogin.InvalidCode)
        }
        assertEquals(0, fixture.exchanges.get())
    }
}
