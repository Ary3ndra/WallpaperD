package org.piarsenal.wallpaperd.provider

import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.piarsenal.wallpaperd.data.SourceConfig
import org.piarsenal.wallpaperd.log.Logger
import org.piarsenal.wallpaperd.net.GlEntry
import org.piarsenal.wallpaperd.net.GlProject
import org.piarsenal.wallpaperd.net.Http
import java.io.File
import java.io.FileInputStream

/**
 * #13: GitLab repo source (gitlab.com or self-hosted). Lists the repository tree via the REST API
 * (paginated, capped), picks a random image under the chosen folder, downloads only that one file
 * through the raw-file endpoint, deletes it after use. Accepts .../-/tree/<branch>/<path> links.
 */
class GitlabProvider(
    private val env: ProviderEnv,
    private val cfg: SourceConfig
) : WallpaperProvider {

    private val json = Json { ignoreUnknownKeys = true }

    private data class Repo(val apiBase: HttpUrl, val project: String, val branch: String?, val path: String?)

    override suspend fun next(): ProvidedImage? {
        val repo = parse(cfg.glUrl.trim()) ?: run {
            Logger.e(env.context, TAG, "could not parse GitLab URL '${cfg.glUrl}'")
            return null
        }
        val branch = cfg.glBranch.trim().ifBlank { repo.branch ?: defaultBranch(repo) ?: return null }
        val base = cfg.glPath.trim('/', ' ').ifBlank { repo.path?.trim('/') ?: "" }

        val files = listTree(repo, branch, base) ?: return null
        // recursive=false is handled server-side: the tree call then returns only direct children.
        val images = files.filter { it.isImage() }
        if (images.isEmpty()) {
            Logger.w(env.context, TAG, "no images under '${base.ifBlank { "/" }}' on $branch (recursive=${cfg.glRecursive})")
            return null
        }
        val pool = images.filterNot { "gl:$it" == env.lastAppliedKey }.ifEmpty { images }
        val path = pool.random()

        val raw = projectUrl(repo).newBuilder()
            .addPathSegments("repository/files")
            .addPathSegment(path)              // encodes '/' as %2F, as the API requires
            .addPathSegment("raw")
            .addQueryParameter("ref", branch)
            .build()
        val dir = File(cacheRoot(env), cfg.id).apply { mkdirs() }
        val dest = File(dir, "gl_${System.currentTimeMillis()}_${path.substringAfterLast('/')}")
        if (!downloadTo(raw.toString(), dest, env, TAG, authHeaders())) return null

        return ProvidedImage(
            key = "gl:$path",
            label = "${repo.project.substringAfterLast('/')}/$path".takeLast(48),
            openStream = { FileInputStream(dest) },
            onConsumed = { dest.delete() }
        )
    }

    /** https://host/group/sub/project[.git][/-/tree/branch/path] */
    private fun parse(url: String): Repo? {
        val u = (if (url.startsWith("http")) url else "https://$url").toHttpUrlOrNull() ?: return null
        val segs = u.pathSegments.filter { it.isNotBlank() }
        val dash = segs.indexOf("-")
        val projectSegs = if (dash >= 0) segs.subList(0, dash) else segs
        if (projectSegs.size < 2) return null
        var branch: String? = null
        var path: String? = null
        if (dash >= 0 && segs.getOrNull(dash + 1) == "tree" && segs.size > dash + 2) {
            branch = segs[dash + 2]
            if (segs.size > dash + 3) path = segs.subList(dash + 3, segs.size).joinToString("/")
        }
        val apiBase = HttpUrl.Builder().scheme(u.scheme).host(u.host).port(u.port)
            .addPathSegments("api/v4").build()
        return Repo(apiBase, projectSegs.joinToString("/").removeSuffix(".git"), branch, path)
    }

    private fun projectUrl(repo: Repo): HttpUrl =
        repo.apiBase.newBuilder().addPathSegment("projects").addPathSegment(repo.project).build()

    private fun authHeaders(): Map<String, String> =
        if (cfg.glToken.isNotBlank()) mapOf("PRIVATE-TOKEN" to cfg.glToken.trim()) else emptyMap()

    private fun get(url: HttpUrl): Pair<String, String?>? = try {
        val b = Request.Builder().url(url)
        authHeaders().forEach { (k, v) -> b.header(k, v) }
        Http.client.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val hint = when (resp.code) { 401, 403 -> " (private project? set a token)"; 404 -> " (wrong URL/branch/path, or private)"; else -> "" }
                Logger.e(env.context, TAG, "HTTP ${resp.code}$hint for ${url.encodedPath}")
                null
            } else (resp.body?.string() ?: "") to resp.header("X-Next-Page")
        }
    } catch (t: Throwable) {
        Logger.e(env.context, TAG, "request failed", t)
        null
    }

    private fun defaultBranch(repo: Repo): String? {
        val (body, _) = get(projectUrl(repo)) ?: return null
        return runCatching { json.decodeFromString<GlProject>(body).defaultBranch }.getOrNull()
            ?: run { Logger.e(env.context, TAG, "could not read default branch"); null }
    }

    private fun listTree(repo: Repo, branch: String, base: String): List<String>? {
        val out = ArrayList<String>()
        var page = "1"
        var pages = 0
        while (page.isNotBlank() && pages < MAX_PAGES) {
            val url = projectUrl(repo).newBuilder()
                .addPathSegments("repository/tree")
                .addQueryParameter("ref", branch)
                .apply { if (base.isNotEmpty()) addQueryParameter("path", base) }
                .addQueryParameter("recursive", cfg.glRecursive.toString())
                .addQueryParameter("per_page", "100")
                .addQueryParameter("page", page)
                .build()
            val (body, next) = get(url) ?: return if (out.isEmpty()) null else out
            val entries = runCatching { json.decodeFromString<List<GlEntry>>(body) }.getOrElse {
                Logger.e(env.context, TAG, "could not parse tree page $page", it)
                return if (out.isEmpty()) null else out
            }
            entries.filter { it.type == "blob" }.mapTo(out) { it.path }
            page = next.orEmpty()
            pages++
        }
        if (pages >= MAX_PAGES && page.isNotBlank()) Logger.w(env.context, TAG, "tree capped at ${out.size} files; picking from those")
        return out
    }

    private fun String.isImage(): Boolean {
        val n = lowercase()
        return listOf(".jpg", ".jpeg", ".png", ".webp", ".bmp").any(n::endsWith)
    }

    private companion object {
        const val TAG = "GitLab"
        const val MAX_PAGES = 50   // 5,000 entries; enough to pick from without hammering the API
    }
}
