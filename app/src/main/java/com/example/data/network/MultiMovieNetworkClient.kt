package com.example.data.network

import com.example.data.model.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Direct Kotlin scraper for MultiMovies. No Mm-api server is used. */
object MultiMovieNetworkClient {
    private const val BASE = "https://m1.multimovies.courses"
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
    private val http = OkHttpClient.Builder().connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS).callTimeout(18, TimeUnit.SECONDS).followRedirects(true).build()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun fetch(url: String, referer: String = BASE + "/"): String {
        val req = Request.Builder().url(url).header("User-Agent", UA).header("Referer", referer)
            .header("Accept-Language", "en-US,en;q=0.9").build()
        return http.newCall(req).execute().use {
            if (!it.isSuccessful) throw IllegalStateException("MultiMovies HTTP " + it.code)
            it.body?.string().orEmpty()
        }
    }
    private fun abs(value: String?): String = try { URI(BASE).resolve(value.orEmpty()).toString() } catch (_: Exception) { value.orEmpty() }
    private fun itemId(href: String) = href.substringBefore("?").trimEnd('/').substringAfterLast('/')
    private fun cards(html: String): List<MovieSubject> {
        val doc = Jsoup.parse(html, BASE)
        return doc.select("article.poster-card").mapNotNull { c ->
            val art = c.selectFirst("a.poster-art")
            val cap = c.selectFirst(".poster-caption a")
            val href = art?.attr("href").orEmpty().ifBlank { cap?.attr("href").orEmpty() }
            val id = itemId(href)
            val title = cap?.text()?.trim().orEmpty().ifBlank { art?.attr("aria-label").orEmpty() }
                .ifBlank { c.selectFirst("img")?.attr("alt").orEmpty() }
            if (id.isBlank() || title.isBlank()) null else MovieSubject(
                id = "multimovie_" + id, name = title,
                poster = abs(c.selectFirst("img")?.let { it.attr("src").ifBlank { it.attr("data-src") } }),
                rating = c.selectFirst(".poster-rating")?.text()?.replace("★", "")?.trim(),
                isTvShow = href.contains("/series/") || c.selectFirst(".poster-meta")?.text()?.contains("series", true) == true
            )
        }.distinctBy { it.id }
    }

    suspend fun getCategorySections(categoryId: Int, page: Int = 1): List<CategorySection> = try {
        val p = page.coerceAtLeast(1)
        val url = when (categoryId) {
            2 -> BASE + "/catalog?type=movie&sort=latest&page=" + p
            1 -> BASE + "/catalog?type=tv&sort=latest&page=" + p
            else -> BASE + "/catalog?featured=" + p
        }
        val found = cards(fetch(url))
        if (found.isEmpty()) emptyList() else listOf(CategorySection(
            title = when (categoryId) { 2 -> "Latest Movies"; 1 -> "Latest Series"; else -> "Featured" },
            items = found
        ))
    } catch (_: Exception) { emptyList() }

    suspend fun search(query: String, page: Int = 1): List<MovieSubject> = try {
        if (query.isBlank()) emptyList() else cards(fetch(BASE + "/search?q=" + enc(query.trim()) + "&page=" + page.coerceAtLeast(1)))
    } catch (_: Exception) { emptyList() }

    private fun jsonAfter(html: String, name: String): JSONObject? {
        val match = Regex(name + "\\s*=\\s*(\\{[\\s\\S]*?\\});").find(html) ?: return null
        return try { JSONObject(match.groupValues[1]) } catch (_: Exception) { null }
    }
    private fun watchItem(html: String) = jsonAfter(html, "const\\s+watchItem")
    private fun canonicalId(doc: org.jsoup.nodes.Document, fallback: String): String =
        doc.selectFirst("link[rel=canonical]")?.attr("href")?.let { itemId(it) }?.ifBlank { fallback } ?: fallback

    suspend fun getDetail(subjectId: String): MovieSubject? = try {
        val id = subjectId.removePrefix("multimovie_").substringBefore("/season/")
        var html = try { fetch(BASE + "/movie/" + enc(id)) } catch (_: Exception) { fetch(BASE + "/series/" + enc(id)) }
        var doc = Jsoup.parse(html, BASE)
        if (doc.selectFirst(".cinejoy-detail-title") == null) {
            html = fetch(BASE + "/series/" + enc(id))
            doc = Jsoup.parse(html, BASE)
        }
        val wi = watchItem(html)
        val series = doc.selectFirst("link[rel=canonical]")?.attr("href")?.contains("/series/") == true ||
            wi?.optString("type") == "tv"
        val title = doc.selectFirst(".cinejoy-detail-title")?.text()?.trim().orEmpty()
            .ifBlank { wi?.optString("title").orEmpty() }.ifBlank { id }
        val spec = mutableMapOf<String, String>()
        doc.select(".cinejoy-spec-row").forEach { row ->
            val k = row.selectFirst(".cinejoy-spec-label")?.text()?.trim()?.lowercase().orEmpty()
            val v = row.selectFirst(".cinejoy-spec-val")?.text()?.trim().orEmpty()
            if (k.isNotBlank() && v.isNotBlank()) spec[k] = v
        }
        val banner = abs(doc.selectFirst("#watchAmbientImage")?.attr("src")
            .orEmpty().ifBlank { doc.selectFirst("meta[property=og:image]")?.attr("content") }
            .orEmpty().ifBlank { wi?.optString("backdrop") })
        val cast = doc.select(".cinejoy-cast-card").mapNotNull { c ->
            val n = c.selectFirst(".cinejoy-cast-name")?.text()?.trim().orEmpty()
            if (n.isBlank()) null else CastMember(n, c.selectFirst(".cinejoy-cast-role")?.text()?.trim().orEmpty(),
                abs(c.selectFirst("img")?.attr("src")))
        }
        MovieSubject(
            id = "multimovie_" + canonicalId(doc, id), name = title,
            poster = abs(wi?.optString("poster")).ifBlank { banner }, backdrop = banner,
            description = doc.selectFirst("#cinejoyOverview")?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty(),
            rating = doc.selectFirst(".cinejoy-score-pill")?.text()?.trim()
                ?: doc.selectFirst(".cinejoy-badge-imdb span")?.text()?.trim(),
            year = (spec["release date"] ?: spec["first aired"])?.takeLast(4),
            genres = doc.selectFirst(".cinejoy-detail-genres")?.text().orEmpty().split("•").map { it.trim() }.filter { it.isNotBlank() },
            isTvShow = series, totalSeasons = if (series) (spec["available seasons"]?.toIntOrNull()
                ?: doc.select(".cinejoy-season-select option").size.coerceAtLeast(1)) else 1,
            duration = spec["runtime"], cast = cast,
            resourceDetectors = listOf(ResourceDetector("default", "Default"))
        )
    } catch (_: Exception) { null }

    suspend fun getEpisodes(subjectId: String, season: Int): List<Episode> {
        return try {
        val id = subjectId.removePrefix("multimovie_").substringBefore("/season/")
        val detail = getDetail(subjectId)
        if (detail?.isTvShow == false) return listOf(Episode(
            episodeId = "multimovie_" + id, title = detail.name, episodeNumber = 1,
            seasonNumber = 1, duration = detail.duration ?: "Movie", stillPath = detail.poster
        ))
        val doc = Jsoup.parse(fetch(BASE + "/series/" + enc(id) + "/season/" + season + "/episode/1"), BASE)
        val cards = doc.select("#cinejoy-season-" + season + " .cinejoy-ep-card").ifEmpty { doc.select(".cinejoy-ep-card") }
        cards.mapNotNull { c ->
            val a = c.selectFirst("a.cinejoy-ep-thumb-link, a.cinejoy-ep-name")
            val n = Regex("/episode/(\\d+)").find(a?.attr("href").orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                ?: c.selectFirst(".cinejoy-ep-badge-num")?.text()?.filter(Char::isDigit)?.toIntOrNull()
            if (n == null || n < 1) null else Episode(
                episodeId = "multimovie_" + id + "/season/" + season + "/episode/" + n,
                title = c.selectFirst(".cinejoy-ep-name")?.text()?.trim().orEmpty().ifBlank { "Episode " + n },
                episodeNumber = n, seasonNumber = season,
                duration = c.selectFirst(".cinejoy-ep-badge-time")?.text()?.trim().orEmpty().ifBlank { "45 min" },
                stillPath = abs(c.selectFirst(".cinejoy-ep-img")?.attr("src").orEmpty().ifBlank { a?.attr("data-episode-backdrop") })
            )
        }.sortedBy { it.episodeNumber }
        } catch (_: Exception) { emptyList() }
    }

    private fun extractUrls(text: String): List<String> =
        Regex("https?://[^\\s\\\"'<>]+\\.(?:m3u8|mp4|txt)(?:\\?[^\\s\\\"'<>]*)?", RegexOption.IGNORE_CASE)
            .findAll(text).map { it.value.trimEnd('\\') }.distinct().toList()

    private fun decodePa(value: String, key: String): String? {
        if (!value.startsWith("pa!~")) return value.takeIf { it.startsWith("http") }
        return try {
            val bytes = android.util.Base64.decode(value.substring(4).replace('-', '+').replace('_', '/'), android.util.Base64.DEFAULT)
            bytes.indices.map { (bytes[it].toInt() xor key[it % key.length].code).toChar() }.joinToString("")
                .takeIf { it.startsWith("http") }
        } catch (_: Exception) { null }
    }
    private fun hlsQuality(url: String, referer: String): String? = try {
        val body = fetch(url, referer)
        Regex("RESOLUTION=\\d+x(\\d+)").find(body)?.groupValues?.get(1)?.plus("p")
    } catch (_: Exception) { null }

    private fun hubCloud(embed: String): List<StreamItem> {
        val html = fetch(embed, BASE + "/")
        val key = Regex("window\\.__PA_SEAL_KEY__\\s*=\\s*['\"]([^'\"]+)").find(html)?.groupValues?.get(1)
            ?: "pa4u-stream-seal-v1"
        val list = mutableListOf<Pair<String, String>>()
        val json = Regex("window\\.__PA_PLAY__\\s*=\\s*(\\{[\\s\\S]*?\\});").find(html)?.groupValues?.get(1)
        if (json != null) try {
            val arr = JSONObject(json).optJSONArray("streams") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val url = decodePa(s.optString("m3u8_url"), key) ?: continue
                list.add(s.optString("label").ifBlank { s.optString("version_slug") }.ifBlank { "HubCloud" } to url)
            }
        } catch (_: Exception) {}
        extractUrls(html).filter { it.contains(".m3u8", true) }.forEach { url ->
            if (list.none { it.second == url }) list.add("HubCloud" to url)
        }
        val ref = URI(embed).let { it.scheme + "://" + it.host + "/" }
        return list.distinctBy { it.second }.map { (label, url) ->
            StreamItem(hlsQuality(url, ref) ?: label, url, cookie = "Referer=" + ref)
        }
    }
    /** Decode Dean-Edwards packer payloads used by several embed hosts. */
    private fun unpackPacked(source: String): String? {
        val pattern = Regex("""eval\\(function\\(p,a,c,k,e,d\\)[\\s\\S]*?\\}\\(['"]([\\s\\S]*?)['"]\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*['"]([\\s\\S]*?)['"]\\.split\\(['"]\\|['"]\\)""")
        val m = pattern.find(source) ?: return null
        return try {
            val payload = m.groupValues[1]
            val radix = m.groupValues[2].toInt()
            var count = m.groupValues[3].toInt()
            val dictionary = m.groupValues[4].split("|")
            val digits = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
            fun encode(number: Int): String {
                if (number == 0) return "0"
                var n = number
                var result = ""
                while (n > 0) { result = digits[n % radix] + result; n /= radix }
                return result
            }
            val replacements = HashMap<String, String>()
            while (count-- > 0) replacements[encode(count)] = dictionary.getOrNull(count).orEmpty().ifBlank { encode(count) }
            Regex("\\b\\w+\\b").replace(payload) { replacements[it.value] ?: it.value }
        } catch (_: Exception) { null }
    }

    private fun generic(embed: String, name: String): List<StreamItem> {
        val ref = URI(embed).let { it.scheme + "://" + it.host + "/" }
        val html = fetch(embed, BASE + "/")
        val unpacked = unpackPacked(html)
        val urls = (extractUrls(html) + if (unpacked != null) extractUrls(unpacked) else emptyList())
            .filter { it.contains(".m3u8", true) || it.contains(".mp4", true) }.distinct()
        return urls.map { StreamItem(hlsQuality(it, ref) ?: name, it, cookie = "Referer=" + ref) }
    }

    private fun gdMirror(embed: String, serverName: String): List<StreamItem> {
        val html = fetch(embed, BASE + "/")
        fun js(name: String) = Regex("""(?:var|let|const)\s+$name\s*=\s*['"]?([^;'"]+)""").find(html)?.groupValues?.get(1).orEmpty()
        val finalId = js("FinalID")
        val idType = js("idType")
        val key = js("myKey")
        val playerBase = js("player_base").trimEnd('/')
        val apiBase = js("api_url").trimEnd('/')
        if (finalId.isBlank() || idType.isBlank() || key.isBlank() || playerBase.isBlank() || apiBase.isBlank()) return emptyList()
        val series = embed.contains("/embed/tv/") || js("season").isNotBlank()
        val apiUrl = if (series) "$apiBase/myseriesapi?$idType=$finalId&season=${js("season").ifBlank { "1" }}&epname=${js("epname").ifBlank { "1" }}&key=$key"
            else "$apiBase/mymovieapi?$idType=$finalId&key=$key"
        val apiBody = fetch(apiUrl, embed)
        val apiJson = try { JSONObject(apiBody) } catch (_: Exception) { return emptyList() }
        val slug = apiJson.optString("fileslug").ifBlank { apiJson.optString("filename") }
        if (slug.isBlank()) return emptyList()
        val playerHost = URI(playerBase).host ?: return emptyList()
        val embedHost = URI(embed).host ?: return emptyList()
        val form = okhttp3.FormBody.Builder().add("sid", slug).add("UserFavSite", "")
            .add("currentDomain", JSONArray(listOf(embedHost, playerHost)).toString()).build()
        val request = Request.Builder().url(playerBase + "/embedhelper2.php")
            .header("User-Agent", UA).header("Referer", playerBase + "/evid/" + slug).post(form).build()
        val helper = http.newCall(request).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
        val helperJson = try { JSONObject(helper) } catch (_: Exception) { return emptyList() }
        val sources = helperJson.optJSONArray("sources") ?: JSONArray()
        val encoded = helperJson.optString("mresult")
        val mirrorMap = try { JSONObject(String(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT), Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
        val output = mutableListOf<StreamItem>()
        for (i in 0 until sources.length()) {
            val source = sources.optJSONObject(i) ?: continue
            val site = source.optString("site").ifBlank { source.optString("name") }
            val siteKey = source.optString("key").ifBlank { source.optString("id") }
            val fileCode = mirrorMap.optString(siteKey).ifBlank { mirrorMap.optString(site) }
            if (fileCode.isBlank()) continue
            val host = source.optString("url").trimEnd('/')
            if (host.isBlank()) continue
            val target = if (fileCode.startsWith("http")) fileCode else host + "/" + fileCode.trimStart('/')
            try {
                val page = fetch(target, playerBase + "/")
                val unpacked = unpackPacked(page) ?: page
                val linksMatch = Regex("""var\s+links\s*=\s*(\{[\s\S]*?\});""").find(unpacked)
                val links = linksMatch?.groupValues?.get(1)?.let { try { JSONObject(it) } catch (_: Exception) { JSONObject() } } ?: JSONObject()
                val media = listOf("hls4", "hls3", "hls2").firstNotNullOfOrNull { links.optString(it).takeIf { value -> value.isNotBlank() } }
                    ?: extractUrls(unpacked).firstOrNull()
                if (!media.isNullOrBlank()) {
                    val mediaUrl = URI(target).resolve(media).toString()
                    output.add(StreamItem(hlsQuality(mediaUrl, URI(target).let { it.scheme + "://" + it.host + "/" }) ?: site.ifBlank { serverName },
                        mediaUrl, cookie = "Referer=" + URI(target).let { it.scheme + "://" + it.host + "/" }))
                }
            } catch (_: Exception) {}
        }
        return output.distinctBy { it.url }
    }

    suspend fun getPlayInfo(subjectId: String, season: Int, episode: Int): PlayInfo = try {
        val raw = subjectId.removePrefix("multimovie_").trim('/')
        val match = Regex("^(.+)/season/(\\d+)/episode/(\\d+)$").find(raw)
        val id = match?.groupValues?.get(1) ?: raw
        val s = match?.groupValues?.get(2)?.toIntOrNull() ?: season
        val e = match?.groupValues?.get(3)?.toIntOrNull() ?: episode
        val page = if (match == null) BASE + "/movie/" + enc(id)
            else BASE + "/series/" + enc(id) + "/season/" + s + "/episode/" + e
        val html = fetch(page)
        val doc = Jsoup.parse(html, BASE)
        val config = jsonAfter(html, "const\\s+watchConfig")
        val serverList = mutableListOf<Triple<String, String, String>>()
        val seen = mutableSetOf<String>()
        val initial = config?.optJSONArray("initialServers") ?: JSONArray()
        for (i in 0 until initial.length()) {
            val v = initial.optJSONObject(i) ?: continue
            val url = v.optString("url")
            if (url.isNotBlank() && seen.add(url)) serverList.add(Triple(v.optString("name").ifBlank { "Server" }, url, v.optString("quality")))
        }
        doc.select(".server-chip").forEach { c ->
            val url = c.attr("data-url")
            if (url.isNotBlank() && seen.add(url)) serverList.add(Triple(
                c.selectFirst(".server-name")?.text()?.trim().orEmpty().ifBlank { "Server" },
                url, c.selectFirst(".server-badge")?.text()?.trim().orEmpty()))
        }
        val result = mutableListOf<StreamItem>()
        serverList.forEach { (name, url, quality) ->
            val lower = (name + " " + url).lowercase()
            val found = try {
                when { lower.contains("hubcloud") || lower.contains("hdplay4u.tv") -> hubCloud(url)
                    lower.contains("iqsmartgames") || lower.contains("gd mirror") || lower.contains("gdmirror") -> gdMirror(url, name)
                    else -> generic(url, name) }
            } catch (_: Exception) { emptyList() }
            found.forEach { result.add(if (quality.isNotBlank() && it.quality == name) it.copy(quality = quality) else it) }
        }
        PlayInfo(streamList = result.distinctBy { it.url })
    } catch (_: Exception) { PlayInfo() }
}
