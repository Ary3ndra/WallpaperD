package org.piarsenal.wallpaperd.provider

import okhttp3.Request
import org.piarsenal.wallpaperd.data.SourceConfig
import org.piarsenal.wallpaperd.log.Logger
import org.piarsenal.wallpaperd.net.Http
import java.io.File
import java.io.FileInputStream

/**
 * #9: reads a text file of image links (e.g. a .txt in a GitHub repo) and applies a random one.
 * Links that 404, need a login (HTML response) or aren't images are skipped and logged.
 * The parsed list is cached in memory for an hour so each change costs one image download.
 */
class LinkFileProvider(
    private val env: ProviderEnv,
    private val cfg: SourceConfig
) : WallpaperProvider {

    override suspend fun next(): ProvidedImage? {
        val listUrl = toRaw(cfg.linkFileUrl.trim())
        if (listUrl.isBlank()) {
            Logger.e(env.context, TAG, "no link file URL set")
            return null
        }
        val links = links(listUrl) ?: return null
        if (links.isEmpty()) {
            Logger.w(env.context, TAG, "link file has no http(s) URLs: $listUrl")
            return null
        }

        val pool = links.filterNot { it == env.lastAppliedKey }.ifEmpty { links }.shuffled()
        val dir = File(cacheRoot(env), cfg.id).apply { mkdirs() }
        for (url in pool.take(MAX_TRIES)) {
            val dest = File(dir, "link_${System.currentTimeMillis()}.img")
            if (downloadTo(url, dest, env, TAG)) {
                return ProvidedImage(
                    key = url,
                    label = url.substringAfterLast('/').take(48).ifBlank { url.takeLast(48) },
                    openStream = { FileInputStream(dest) },
                    onConsumed = { dest.delete() }
                )
            }
            dest.delete()   // downloadTo already logged why (404, login page, timeout...)
        }
        Logger.w(env.context, TAG, "skipped $MAX_TRIES dead/blocked links in a row")
        return null
    }

    private fun links(listUrl: String): List<String>? {
        cache[listUrl]?.let { (at, list) -> if (System.currentTimeMillis() - at < CACHE_MS) return list }
        val text = try {
            Http.client.newCall(Request.Builder().url(listUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Logger.e(env.context, TAG, "link file HTTP ${resp.code}: $listUrl")
                    return null
                }
                val body = resp.body ?: return null
                if (body.contentLength() > MAX_LIST_BYTES) {
                    Logger.e(env.context, TAG, "link file too large (${body.contentLength()} bytes)")
                    return null
                }
                body.string().take(MAX_LIST_BYTES.toInt())
            }
        } catch (t: Throwable) {
            Logger.e(env.context, TAG, "could not fetch link file", t)
            return null
        }
        val list = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .flatMap { line -> URL_RE.findAll(line).map { it.value.trimEnd(')', ']', '>', '"', '\'', ',') } }
            .map { toRaw(it) }
            .distinct()
            .toList()
        Logger.i(env.context, TAG, "link file: ${list.size} URLs")
        cache[listUrl] = System.currentTimeMillis() to list
        return list
    }

    /** github.com/.../blob/... pages are HTML; rewrite to the raw file. */
    private fun toRaw(url: String): String {
        val m = BLOB_RE.matchEntire(url) ?: return url
        val (owner, repo, rest) = m.destructured
        return "https://raw.githubusercontent.com/$owner/$repo/$rest"
    }

    private companion object {
        const val TAG = "LinkFile"
        const val MAX_TRIES = 5
        const val MAX_LIST_BYTES = 2L * 1024 * 1024
        const val CACHE_MS = 60 * 60 * 1000L
        val URL_RE = Regex("""https?://[^\s<>"']+""")
        val BLOB_RE = Regex("""https?://(?:www\.)?github\.com/([^/]+)/([^/]+)/blob/(.+)""")
        val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<String>>>()
    }
}
