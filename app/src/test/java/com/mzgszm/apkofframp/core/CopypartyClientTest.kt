package com.mzgszm.apkofframp.core

import com.mzgszm.apkofframp.core.copyparty.Chunk
import com.mzgszm.apkofframp.core.copyparty.CopypartyClient
import com.mzgszm.apkofframp.core.copyparty.RedirectException
import com.mzgszm.apkofframp.core.copyparty.UnexpectedReplyException
import com.mzgszm.apkofframp.core.copyparty.Up2kUploader
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** How the client treats replies a real copyparty never sends, and what it lets out. */
class CopypartyClientTest {
    private val servers = mutableListOf<HttpServer>()

    @After fun stop() = servers.forEach { it.stop(0) }

    private fun serve(handler: (HttpExchange) -> Unit): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex -> val body = ex.requestBody.readBytes(); check(body.size < 1_000_000); handler(ex); ex.close() }
        s.start()
        servers += s
        return "http://127.0.0.1:${s.address.port}"
    }

    private fun HttpExchange.reply(code: Int, body: String) {
        val b = body.toByteArray()
        sendResponseHeaders(code, b.size.toLong())
        responseBody.write(b)
    }

    private fun client(base: String, password: String = "hunter") =
        CopypartyClient(RemoteConfig("$base/apks/", password, RemoteConfig.mib(32), allowHttp = true), OkHttpClient())

    @Test fun thePasswordDoesNotFollowARedirect() {
        val seen = CopyOnWriteArrayList<String>()
        val login = serve { ex -> seen += ex.requestHeaders.getFirst("PW") ?: "none"; ex.reply(200, "<html>log in</html>") }
        val server = serve { ex -> ex.responseHeaders.add("Location", "$login/login"); ex.sendResponseHeaders(302, -1) }
        assertThrows(RedirectException::class.java) { client(server).ls(listOf("apks"), dots = false) }
        // A followed POST would come back as 200, and the move would count as done.
        assertThrows(RedirectException::class.java) { client(server).move(listOf("a"), listOf("b")) }
        assertEquals(emptyList<String>(), seen)
    }

    @Test fun aPasswordWithOtherLettersIsSentAsUtf8() {
        val seen = CopyOnWriteArrayList<String>()
        val server = serve { ex ->
            // This server reads headers as Latin-1. Turn that back into the bytes that were sent.
            seen += String(ex.requestHeaders.getFirst("PW").toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
            ex.reply(200, """{"dirs":[],"files":[],"perms":["read"]}""")
        }
        client(server, "grün€1").ls(listOf("apks"), dots = false)
        assertEquals(listOf("grün€1"), seen)
    }

    @Test fun aReplyWithoutANameIsNotTakenAsOne() {
        // The name goes into a delete request. An empty one would have meant the whole app folder.
        for (body in listOf("{}", """{"name":"","purl":"/apks/"}""", """{"name":"../x","purl":"/apks/"}""", """{"name":"..","purl":"/apks/"}""")) {
            val server = serve { ex -> ex.reply(200, body) }
            assertThrows(body, UnexpectedReplyException::class.java) { client(server).handshake(listOf("apks"), "a.apk", listOf("h"), 1, 1) }
        }
    }

    @Test fun aLoginPageIsNotAListing() {
        val server = serve { ex -> ex.reply(200, "<html>please log in</html>") }
        assertThrows(UnexpectedReplyException::class.java) { client(server).ls(listOf("apks"), dots = false) }
    }

    @Test fun thePlaceOfAnUnfinishedUploadIsReadFromTheError() {
        val body = "<pre>partial upload exists at a different location; please resume uploading here instead:\n" +
            "/apks/my%20app/.incoming-5-com.a.apk.part  \nURL: apks/two"
        assertEquals(listOf("apks", "my app", ".incoming-5-com.a.apk.part"), CopypartyClient.partialAt(body))
        assertEquals(null, CopypartyClient.partialAt("<pre>source file busy; please try again later"))
    }

    @Test fun filekeysAreNotPartOfTheName() {
        assertEquals("a b.apk", CopypartyClient.decodeHref("a%20b.apk?k=AbCdEfGh"))
        assertEquals("what?.apk", CopypartyClient.decodeHref("what%3F.apk"))
    }

    @Test fun joinedChunksUseTheShortHeader() {
        fun chunk(c: Char, i: Int) = Chunk(c.toString().repeat(44), i * 10L, 10)
        val three = listOf(chunk('a', 0), chunk('b', 1), chunk('c', 2))
        assertEquals("a".repeat(44), CopypartyClient.hashHeader(three.take(1)))
        assertEquals("a".repeat(44) + ",9," + "b".repeat(9) + "c".repeat(9), CopypartyClient.hashHeader(three))
        assertEquals(44 + 3 + 63 * 3, CopypartyClient.hashHeader(List(64) { chunk('d', it) }).length)
    }

    @Test fun onlyNeighborsUpToTheLimitAreJoined() {
        val chunks = List(6) { Chunk("h$it", it * 10L, 10) }
        assertEquals(listOf(3, 3), Up2kUploader.runs(chunks, 30).map { it.size })
        assertEquals(listOf(1, 1, 1, 1, 1, 1), Up2kUploader.runs(chunks, 0).map { it.size })
        assertEquals("a gap starts a new request", listOf(2, 3), Up2kUploader.runs(chunks - chunks[2], 100).map { it.size })
        assertTrue(Up2kUploader.runs(emptyList(), 100).isEmpty())
        assertFalse(Up2kUploader.runs(chunks, 25).any { run -> run.sumOf { it.length } > 25 })
    }
}
