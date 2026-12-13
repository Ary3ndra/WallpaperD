package org.piarsenal.wallpaperd.provider

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.piarsenal.wallpaperd.data.SourceConfig
import org.piarsenal.wallpaperd.data.db.UsedImage
import org.piarsenal.wallpaperd.log.Logger
import org.piarsenal.wallpaperd.net.Http
import org.piarsenal.wallpaperd.net.WallhavenSearch
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream

/**
 * Wallhaven REST provider. Fetches a page of search results but stores only the URLs; each image
 * is downloaded on demand (one per change) and deleted after use. The old behaviour downloaded the
 * whole page (~24 full-res files) before applying anything, which looked like "not working".
 */
class WallhavenProvider(
    private val env: ProviderEnv,
    private val cfg: SourceConfig,
    private val searchUrl: String = "https://wallhaven.cc/api/v1/search"   // replaced in tests
) : WallpaperProvider {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun next(): ProvidedImage? {
        if (env.dao.unconsumedCount(cfg.id) == 0) refillQueue()

        // A few dead links shouldn't fail the whole change: try up to 3 rows.
        repeat(MAX_TRIES) {
            val row = env.dao.nextUnconsumed(cfg.id) ?: run {
                Logger.w(env.context, "Wallhaven", "no images available (check query/categories/purity or the log above)")
                return null
            }
            if (row.url.isBlank()) { env.dao.markConsumed(row.key); return@repeat }

            val dir = File(cacheRoot(env), cfg.id).apply { mkdirs() }
            val ext = row.url.substringAfterLast('.', "jpg").take(4)
            val dest = File(dir, "${row.key.substringAfterLast(':')}.$ext")
            if (!downloadTo(row.url, dest, env, "Wallhaven")) {
                dest.delete()
                env.dao.markConsumed(row.key)
                return@repeat
            }
            return ProvidedImage(
                key = row.key,
                label = "wallhaven ${row.key.substringAfterLast(':')}",
                openStream = { FileInputStream(dest) },
                onConsumed = {
                    env.dao.markConsumed(row.key)
                    dest.delete()
                }
            )
        }
        return null
    }

    /**
     * Queue the next batch of unseen results. Used images stay in the table so they aren't served
     * twice; once the search has nothing new left, forget them and start over from page 1.
     */
    private suspend fun refillQueue() {
        val sorting = cfg.whSorting.trim().ifBlank { "random" }
        val seen = env.dao.totalCount(cfg.id)
        // Random ignores paging. Other sorts walk forward; new uploads can shift results so that a
        // page holds only known images, hence a few extra pages before giving up.
        val first = if (sorting == "random") 1 else seen / PAGE_SIZE + 1
        val last = if (sorting == "random") 1 else first + EXTRA_PAGES
        for (page in first..last) {
            val rows = fetchPage(sorting, page) ?: return   // request failed: keep what we know
            if (rows.isEmpty()) break                       // past the last page
            if (queue(rows) > 0) return
        }
        if (seen == 0) {
            Logger.w(env.context, "Wallhaven", "search returned 0 results for this query/filter")
            return
        }

        Logger.i(env.context, "Wallhaven", "every result already used; starting over")
        val rows = fetchPage(sorting, 1) ?: return
        env.dao.clearSource(cfg.id)
        // Don't open the new round with the wallpaper that's already showing.
        queue(rows.filterNot { it.key == env.lastAppliedKey }.ifEmpty { rows })
    }

    /** @return how many of [rows] were new. */
    private suspend fun queue(rows: List<UsedImage>): Int {
        val added = env.dao.insertAll(rows).count { it != -1L }
        Logger.i(env.context, "Wallhaven", "queued $added new images (downloaded one per change)")
        return added
    }

    /** One page of search results; empty past the last page, null if the request failed. */
    private fun fetchPage(sorting: String, page: Int): List<UsedImage>? {
        val url = searchUrl.toHttpUrl().newBuilder().apply {
            if (cfg.whQuery.isNotBlank()) addQueryParameter("q", cfg.whQuery.trim())
            addQueryParameter("categories", bits(cfg.whCategories, "100"))
            addQueryParameter("purity", bits(cfg.whPurity, "100"))
            if (cfg.whRatios.isNotBlank()) addQueryParameter("ratios", cfg.whRatios.trim())
            addQueryParameter("sorting", sorting)
            if (page > 1) addQueryParameter("page", page.toString())
            if (cfg.whApiKey.isNotBlank()) addQueryParameter("apikey", cfg.whApiKey.trim())
        }.build()

        // Logged without the API key.
        Logger.i(env.context, "Wallhaven", "GET ${url.toString().substringBefore("&apikey")}")

        val body = try {
            Http.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val hint = when (resp.code) {
                        401 -> " (invalid API key, or NSFW purity without a key)"
                        429 -> " (rate limited: 45 requests/min; will retry later)"
                        else -> ""
                    }
                    val snippet = resp.body?.string()?.take(160).orEmpty()
                    Logger.e(env.context, "Wallhaven", "search HTTP ${resp.code}$hint $snippet")
                    return null
                }
                resp.body?.string() ?: run {
                    Logger.e(env.context, "Wallhaven", "search: empty body")
                    return null
                }
            }
        } catch (t: Throwable) {
            Logger.e(env.context, "Wallhaven", "search request failed", t)
            return null
        }

        val items = try {
            json.decodeFromString<WallhavenSearch>(body).data
        } catch (t: Throwable) {
            Logger.e(env.context, "Wallhaven", "could not parse search response", t)
            return null
        }

        return items.filter { it.path.isNotBlank() }.map { item ->
            UsedImage(key = "${cfg.id}:${item.id}", sourceId = cfg.id, filePath = "", url = item.path)
        }
    }

    /** Wallhaven wants exactly three 0/1 digits; anything else silently returns nothing. */
    private fun bits(v: String, fallback: String): String {
        val t = v.trim()
        return if (t.length == 3 && t.all { it == '0' || it == '1' } && t != "000") t else {
            Logger.w(env.context, "Wallhaven", "invalid filter '$v', using $fallback")
            fallback
        }
    }

    private companion object { const val MAX_TRIES = 3; const val PAGE_SIZE = 24; const val EXTRA_PAGES = 2 }
}
