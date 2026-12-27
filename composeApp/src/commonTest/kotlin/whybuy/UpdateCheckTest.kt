package whybuy

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class UpdateCheckTest {
    private suspend fun notice(current: String?, tag: String) =
        UpdateCheck(current) { tag }.also { it.check() }.available

    @Test
    fun noticesOnlyNewerVersions() = runTest {
        assertEquals("1.2.0", notice("1.1.0", "v1.2.0"))
        assertEquals("1.10.0", notice("1.9.0", "v1.10.0")) // 글자 순서로 비교하면 틀린다.
        assertEquals("1.1.0.1", notice("1.1.0", "v1.1.0.1"))
        assertNull(notice("1.1.0", "v1.1.0"))
        assertNull(notice("1.1.0", "v1.1"))
        assertNull(notice("1.2.0", "v1.1.9"))
        assertNull(notice("1.1.0", "nightly"))
        assertNull(notice("1.1.0", ""))
        assertNull(notice(null, "v9.0.0"))
    }

    @Test
    fun staysQuietAfterDismissUntilNextVersion() = runTest {
        var tag = "v1.2.0"
        val update = UpdateCheck("1.1.0") { tag }
        update.check()
        update.dismiss()
        update.check()
        assertNull(update.available)
        tag = "v1.3.0"
        update.check()
        assertEquals("1.3.0", update.available)
    }

    @Test
    fun keepsWatchingAfterFailure() = runTest {
        var calls = 0
        val update = UpdateCheck("1.1.0") { if (++calls == 1) error("인터넷 끊김") else "v1.2.0" }
        backgroundScope.launch { update.watch() }
        runCurrent()
        assertNull(update.available)
        advanceTimeBy(UpdateCheck.INTERVAL)
        runCurrent()
        assertEquals(2, calls)
        assertEquals("1.2.0", update.available)
    }

    @Test
    fun readsTagFromGitHub() = runTest {
        fun http(body: String, status: HttpStatusCode = HttpStatusCode.OK) = HttpClient(MockEngine { request ->
            assertEquals("https://api.github.com/repos/appkery/whybuy-app/releases/latest", request.url.toString())
            respond(body, status)
        })
        assertEquals("v1.2.0", latestReleaseTag(http("""{"tag_name":"v1.2.0","draft":false}""")))
        assertFailsWith<IllegalStateException> {
            latestReleaseTag(http("""{"message":"API rate limit exceeded"}""", HttpStatusCode.Forbidden))
        }
    }
}
