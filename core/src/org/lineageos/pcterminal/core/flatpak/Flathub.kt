package org.lineageos.pcterminal.core.flatpak

import java.net.URLEncoder
import org.lineageos.pcterminal.core.Json

/** An app of a Flathub list (a collection, a category or a search). */
data class StoreApp(
    val appId: String,
    val name: String,
    val summary: String,
    val iconUrl: String?,
    val developer: String,
    val isVerified: Boolean,
)

/** One page of a list; [page] counts from 1. */
data class StorePage(val apps: List<StoreApp>, val page: Int, val totalPages: Int) {
    val hasMore: Boolean get() = page < totalPages
}

/** An app's page: Flathub's appstream data. [description] is plain text, one paragraph or list item per entry. */
data class StoreDetails(
    val appId: String,
    val name: String,
    val summary: String,
    val description: List<String>,
    val iconUrl: String?,
    val screenshots: List<String>,
    val developer: String,
    val license: String?,
    val homepage: String?,
    val version: String?,
    val isVerified: Boolean,
)

/** What installing the app downloads and takes on disk, in bytes (the runtime it needs not counted). */
data class StoreSize(val downloadBytes: Long?, val installedBytes: Long?)

/** Flathub's lists. */
enum class StoreList(val path: String) {
    POPULAR("popular"),
    TRENDING("trending"),
    RECENTLY_ADDED("recently-added"),
    RECENTLY_UPDATED("recently-updated"),
}

/**
 * Flathub's web API (https://flathub.org/api/v2, the one flathub.org itself uses; no key): lists of apps, the
 * search, an app's appstream data and its download size. Only URLs, bodies and parsing here; the app does the
 * HTTP.
 */
object Flathub {
    const val API = "https://flathub.org/api/v2"
    const val PAGE_SIZE = 30

    /** Flathub's main categories (`GET /collection/category` lists the same). */
    val CATEGORIES = listOf(
        "audiovideo", "development", "education", "game", "graphics", "network", "office", "science", "system",
        "utility",
    )

    private val APP_ID = Regex("^[A-Za-z][A-Za-z0-9_-]*(\\.[A-Za-z0-9_-]+){2,}$")

    /** A Flatpak app id: reverse DNS, at least three parts. Only such ids go into URLs and commands. */
    fun isAppId(text: String): Boolean = text.length <= MAX_ID && APP_ID.matches(text)

    fun buildListUrl(list: StoreList, page: Int, locale: String): String =
        "$API/collection/${list.path}?page=$page&per_page=$PAGE_SIZE&locale=${encode(locale)}"

    fun buildCategoryUrl(category: String, page: Int, locale: String): String =
        "$API/collection/category/${encode(category)}?page=$page&per_page=$PAGE_SIZE&locale=${encode(locale)}"

    fun buildSearchUrl(locale: String): String = "$API/search?locale=${encode(locale)}"

    fun buildSearchBody(query: String, page: Int): String =
        Json.write(mapOf("query" to query, "hits_per_page" to PAGE_SIZE, "page" to page))

    fun buildDetailsUrl(appId: String, locale: String): String = "$API/appstream/${encode(appId)}?locale=${encode(locale)}"

    fun buildSizeUrl(appId: String): String = "$API/summary/${encode(appId)}"

    /** The icon Flathub keeps under the app id alone, for apps known only by their id (the installed ones). */
    fun buildIconUrl(appId: String): String = "https://dl.flathub.org/media/icons/128x128/${encode(appId)}.png"

    /** A list reply (collections, categories and search share it): `hits`, `page`, `totalPages`. */
    fun parsePage(text: String): StorePage? {
        val reply = Json.parseOrNull(text) as? Map<*, *> ?: return null
        val apps = (reply["hits"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.toStoreApp() }
        val page = (reply["page"] as? Number)?.toInt() ?: 1
        return StorePage(apps, page, (reply["totalPages"] as? Number)?.toInt() ?: page)
    }

    fun parseDetails(text: String): StoreDetails? {
        val reply = Json.parseOrNull(text) as? Map<*, *> ?: return null
        val appId = (reply["id"] as? String)?.takeIf(::isAppId) ?: return null
        val metadata = reply["metadata"] as? Map<*, *>
        val urls = reply["urls"] as? Map<*, *>
        return StoreDetails(
            appId = appId,
            name = reply.text("name").ifEmpty { appId },
            summary = reply.text("summary"),
            description = Markup.toParagraphs(reply.text("description")),
            iconUrl = (reply["icon"] as? String)?.takeIf { it.startsWith("https://") },
            screenshots = (reply["screenshots"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let(::pickScreenshot) },
            developer = reply.text("developer_name"),
            license = (reply["project_license"] as? String)?.takeIf { it.isNotBlank() },
            homepage = (urls?.get("homepage") as? String)?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
            version = ((reply["releases"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("version") as? String,
            isVerified = metadata?.get(VERIFIED_KEY).toString() == "true",
        )
    }

    fun parseSize(text: String): StoreSize? {
        val reply = Json.parseOrNull(text) as? Map<*, *> ?: return null
        return StoreSize((reply["download_size"] as? Number)?.toLong(), (reply["installed_size"] as? Number)?.toLong())
    }

    // The size closest to SCREENSHOT_WIDTH: big enough for the app's page, not the original.
    private fun pickScreenshot(shot: Map<*, *>): String? {
        val sizes = (shot["sizes"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        val best = sizes.minByOrNull { kotlin.math.abs((it["width"]?.toString()?.toIntOrNull() ?: 0) - SCREENSHOT_WIDTH) }
        return (best?.get("src") as? String)?.takeIf { it.startsWith("https://") }
    }

    private fun Map<*, *>.toStoreApp(): StoreApp? {
        val appId = (this["app_id"] as? String)?.takeIf(::isAppId) ?: return null
        return StoreApp(
            appId = appId,
            name = text("name").ifEmpty { appId },
            summary = text("summary"),
            iconUrl = (this["icon"] as? String)?.takeIf { it.startsWith("https://") },
            developer = text("developer_name"),
            isVerified = this["verification_verified"] == true,
        )
    }

    private fun Map<*, *>.text(key: String): String = (this[key] as? String)?.trim().orEmpty()

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")

    private const val VERIFIED_KEY = "flathub::verification::verified"
    private const val SCREENSHOT_WIDTH = 752
    private const val MAX_ID = 255
}

/** Appstream's description markup (`p`, `ul`/`ol` with `li`, `em`, `code`) as plain paragraphs. */
object Markup {
    private val BLOCK = Regex("<(p|li)(\\s[^>]*)?>(.*?)</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val TAG = Regex("<[^>]+>")
    private val SPACES = Regex("\\s+")
    private val ENTITIES = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&apos;" to "'", "&#39;" to "'")
    private val BULLETS = mapOf("li" to "• ", "p" to "")

    fun toParagraphs(markup: String): List<String> {
        val blocks = BLOCK.findAll(markup).map { BULLETS[it.groupValues[1].lowercase()].orEmpty() + clean(it.groupValues[3]) }
            .filter { it.isNotBlank() }.toList()
        return blocks.ifEmpty { listOf(clean(markup)).filter { it.isNotBlank() } }
    }

    private fun clean(text: String): String =
        ENTITIES.entries.fold(TAG.replace(text, "")) { acc, (entity, char) -> acc.replace(entity, char) }.replace(SPACES, " ").trim()
}
