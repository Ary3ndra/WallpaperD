package org.piarsenal.wallpaperd

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.piarsenal.wallpaperd.data.SourceConfig
import org.piarsenal.wallpaperd.data.SourceType
import org.piarsenal.wallpaperd.data.db.AppDatabase
import org.piarsenal.wallpaperd.provider.JsonApiProvider
import org.piarsenal.wallpaperd.provider.ProviderEnv
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Custom headers can hold API keys, so only the configured endpoint may ever see them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JsonApiHeadersTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val api = MockWebServer()
    private val other = MockWebServer()   // different port, so a different origin
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        api.start(); other.start()
    }
    @After fun tearDown() { db.close(); api.shutdown(); other.shutdown() }

    private val image get() = MockResponse().setHeader("Content-Type", "image/jpeg").setBody("image")
    private fun json(url: Any) = MockResponse().setBody("""{"url":"$url"}""")
    private fun redirect(url: Any) = MockResponse().setResponseCode(302).setHeader("Location", url.toString())

    private fun fetch() = runBlocking {
        val cfg = SourceConfig(
            id = "j", type = SourceType.JSON_API, name = "j",
            jsonEndpoint = api.url("/list").toString(), jsonImagePath = "url",
            jsonHeaders = mapOf("X-Api-Key" to "secret", "Referer" to "https://example.com/")
        )
        assertNotNull(JsonApiProvider(ProviderEnv(context, db.usedImageDao()), cfg).next())
    }

    @Test fun `image on another host does not get the key`() {
        api.enqueue(json(other.url("/a.jpg"))); other.enqueue(image)
        fetch()
        assertEquals("secret", api.takeRequest().getHeader("X-Api-Key"))
        val req = other.takeRequest()
        assertNull(req.getHeader("X-Api-Key"))
        assertEquals("https://example.com/", req.getHeader("Referer"))
    }

    @Test fun `image on the API host still gets the key`() {
        api.enqueue(json(api.url("/a.jpg"))); api.enqueue(image)
        fetch()
        api.takeRequest()
        assertEquals("secret", api.takeRequest().getHeader("X-Api-Key"))
    }

    @Test fun `redirects to another host do not carry the key`() {
        api.enqueue(redirect(other.url("/list")))           // the endpoint itself redirects...
        other.enqueue(json(api.url("/a.jpg")))
        api.enqueue(redirect(other.url("/a.jpg")))          // ...and so does the image
        other.enqueue(image)
        fetch()
        repeat(2) { assertEquals("secret", api.takeRequest().getHeader("X-Api-Key")) }
        repeat(2) { assertNull(other.takeRequest().getHeader("X-Api-Key")) }
    }
}
