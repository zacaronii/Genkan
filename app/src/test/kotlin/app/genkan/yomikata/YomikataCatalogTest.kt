package app.genkan.yomikata

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class YomikataCatalogTest {
    private val repo = HashMap<String, String>()
    private val asked = mutableListOf<String>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val path = chain.request().url.encodedPath.substringAfter("/contents/")
        asked += path
        val text = repo[path]
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (text == null) 404 else 200).message("")
            .body(text.orEmpty().toResponseBody()).build()
    }.build()

    private val entry = """{"id": "XXXX-00001", "platform": "psx", "encoding": "table", "tables": ["$TABLE"], "unit": 1}"""

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun index(table: String?) {
        val tables = table?.let { """, "tables": {"$TABLE": "${sha(it)}"}""" }.orEmpty()
        repo["index.json"] = """{"entries": {"XXXX-00001": {"path": "$ENTRY", "sha256": "${sha(entry)}"$tables}}}"""
    }

    @Test
    fun `a table that changed comes though its entry didn't, and only then`() = runBlocking {
        val catalog = YomikataCatalog(ApplicationProvider.getApplicationContext<Context>(), client)
        catalog.save(CatalogConfig("owner/catalog"))
        suspend fun reads() = catalog.refresh(force = true).let { catalog.table(catalog.entry("XXXX-00001")!!)?.char("4A") }
        repo[ENTRY] = entry
        repo[TABLE] = "4A=あ"
        index("4A=あ")
        assertEquals("あ", reads())
        asked.clear()
        assertEquals("あ", reads())
        assertEquals(listOf("index.json"), asked)
        repo[TABLE] = "4A=い"
        index("4A=い")
        assertEquals("い", reads())
        // Neither the one here nor the repository's is the index's: the one here stays.
        repo[TABLE] = "4A=う"
        index("4A=え")
        assertEquals("い", reads())
        // An index without tables' hashes, as it was: with its entry alone.
        index(null)
        asked.clear()
        assertEquals("い", reads())
        assertEquals(listOf("index.json"), asked)
    }

    private companion object {
        const val ENTRY = "games/ps1/XXXX-00001.json"
        const val TABLE = "tables/ps1/XXXX-00001.tbl"
    }
}
