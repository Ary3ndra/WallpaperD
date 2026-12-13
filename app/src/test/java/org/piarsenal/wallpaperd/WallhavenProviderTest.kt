package org.piarsenal.wallpaperd

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.piarsenal.wallpaperd.data.SourceConfig
import org.piarsenal.wallpaperd.data.SourceType
import org.piarsenal.wallpaperd.data.db.AppDatabase
import org.piarsenal.wallpaperd.provider.ProviderEnv
import org.piarsenal.wallpaperd.provider.WallhavenProvider
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WallhavenProviderTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = MockWebServer()
    private lateinit var db: AppDatabase

    /** What the fake search returns, 24 per page like the real one. */
    private var results = listOf<String>()
    private var searchFails = false

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath != "/search") {
                    return MockResponse().setHeader("Content-Type", "image/jpeg").setBody("image")
                }
                if (searchFails) return MockResponse().setResponseCode(500)
                val page = url.queryParameter("page")?.toInt() ?: 1
                val items = results.drop((page - 1) * 24).take(24)
                return MockResponse().setBody(items.joinToString(",", """{"data":[""", "]}") {
                    """{"id":"$it","path":"${server.url("/$it.jpg")}"}"""
                })
            }
        }
        server.start()
    }

    @After fun tearDown() { db.close(); server.shutdown() }

    private fun source(sorting: String) =
        SourceConfig(id = "wh", type = SourceType.WALLHAVEN, name = "wh", whSorting = sorting)

    /** One wallpaper change: fetch an image, "apply" it, mark it used. Returns its key. */
    private var lastKey = ""
    private fun change(sorting: String): String? = runBlocking {
        val env = ProviderEnv(context, db.usedImageDao(), lastKey)
        val image = WallhavenProvider(env, source(sorting), server.url("/search").toString()).next()
        image?.onConsumed?.invoke()
        image?.key?.also { lastKey = it }
    }

    @Test fun `small random search keeps working after every result was used`() = keepsGoing("random", 3)
    @Test fun `small sorted search keeps working after every result was used`() = keepsGoing("toplist", 3)
    @Test fun `sorted search with exactly one full page starts over`() = keepsGoing("toplist", 24)

    private fun keepsGoing(sorting: String, size: Int) {
        results = List(size) { "img$it" }
        val firstRound = List(size) { change(sorting) }
        assertEquals("each image once before repeating", size, firstRound.filterNotNull().toSet().size)
        repeat(size * 2) {
            val before = lastKey
            val next = change(sorting)
            assertNotNull("ran dry on change ${size + it + 1}", next)
            assertNotEquals("same wallpaper twice in a row", before, next)
        }
    }

    @Test fun `sorted search walks through all pages before repeating`() {
        results = List(60) { "img$it" }
        assertEquals(60, List(60) { change("toplist") }.filterNotNull().toSet().size)
        assertNotNull(change("toplist"))
    }

    @Test fun `new uploads shifting the pages do not stall the search`() {
        results = List(30) { "old$it" }
        repeat(30) { assertNotNull(change("date_added")) }
        results = List(24) { "new$it" } + results
        repeat(40) { assertNotNull("stalled on change $it", change("date_added")) }
    }

    @Test fun `single result is served again`() {
        results = listOf("only")
        repeat(3) { assertEquals("wh:only", change("random")) }
    }

    @Test fun `failed search keeps the list of used images`() {
        results = List(3) { "img$it" }
        repeat(3) { change("random") }
        searchFails = true
        assertNull(change("random"))
        assertEquals(3, runBlocking { db.usedImageDao().totalCount("wh") })
    }

    @Test fun `no results gives no image`() = assertNull(change("toplist"))
}
