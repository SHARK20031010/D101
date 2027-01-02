package com.aicoc.core.net

import com.aicoc.core.CocException
import com.aicoc.core.RuleSystem
import com.aicoc.core.engine.Book
import com.aicoc.core.engine.BookKind
import com.aicoc.core.engine.BookRole
import com.aicoc.core.importer.LoreEntry
import com.aicoc.core.importer.get
import com.aicoc.core.importer.str
import com.aicoc.core.json
import com.aicoc.core.newId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 在线资料搜索源。前 5 个完全免 Key，Web 项支持可选配置 SearXNG / Tavily / Serper / Bocha。 */
enum class OnlineSource(val label: String, val keyless: Boolean, val hint: String) {
    WikiZh("中文维基", true, "免 Key · 历史、地理、神话与背景设定"),
    WikiEn("English Wiki", true, "免 Key · 英文百科设定与考据"),
    Open5e("Open5e", true, "免 Key · D&D 5e 法术/怪物/装备/职业 SRD"),
    Dnd5eSrd("5e SRD", true, "免 Key · 5e-bits 官方 SRD JSON"),
    Ddg("DuckDuckGo", true, "免 Key · 词条级即时摘要（非完整网页列表）"),
    Web("网页搜索", false, "需在设置中填 SearXNG 地址或 Tavily/Serper/Bocha Key"),
    JinaUrl("网页链接", true, "免 Key · 通过 r.jina.ai 将网页转为 Markdown"),
}

data class SearchItem(
    val source: OnlineSource,
    val title: String,
    val snippet: String,
    val url: String = "",
    val detail: String = "",
)

/** 在线搜索配置；密钥存于 SecretStore（secretId = "search:key" / "search:jina"）。 */
data class WebSearchConfig(
    /** "", "searxng", "tavily", "serper", "bocha" */
    val provider: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val jinaKey: String = "",
) {
    val ready: Boolean
        get() = when (provider) {
            "searxng" -> baseUrl.trim().startsWith("http")
            "tavily", "serper", "bocha" -> apiKey.isNotBlank()
            else -> false
        }
}

/** 轻量可插拔在线检索客户端（全部基于现有 OkHttp，Java 8 兼容）。 */
class OnlineSearchClient(baseHttp: OkHttpClient) {
    private val publicHttp: OkHttpClient = baseHttp.newBuilder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    // 带密钥的请求禁止跨站重定向，避免密钥泄露
    private val authHttp: OkHttpClient = baseHttp.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun httpMessage(code: Int, body: String, source: OnlineSource?): String {
        val cleaned = if (body.contains("<html", ignoreCase = true) || body.contains("<!doctype", ignoreCase = true)) {
            "服务返回网页错误页"
        } else stripHtml(body).take(140)
        val hint = when {
            code == 404 && source == OnlineSource.Open5e -> "（Open5e 接口可能已变更）"
            code == 401 || code == 403 -> "（请检查 API Key 或权限设置）"
            code == 429 -> "（请求过频，请稍后再试）"
            else -> ""
        }
        return "请求失败（HTTP $code）$hint${if (cleaned.isEmpty()) "" else "：$cleaned"}"
    }

    private fun networkMessage(e: IOException, source: OnlineSource?): String {
        val msg = e.message.orEmpty()
        val needsProxy = source in setOf(OnlineSource.WikiZh, OnlineSource.WikiEn, OnlineSource.Ddg, OnlineSource.JinaUrl)
        val tip = if (needsProxy) "。提示：该数据源在部分网络直连会被拦截或超时，请开启代理并确认 D101 已走代理，或改用博查 / 自建 SearXNG / Open5e / 5e SRD" else ""
        return when {
            e is java.net.SocketTimeoutException || msg.contains("timeout", ignoreCase = true) -> "连接超时，请检查网络$tip"
            e is java.net.ConnectException || msg.contains("refused", ignoreCase = true) -> "连接被拒绝$tip"
            e is java.net.UnknownHostException -> "无法解析域名，请检查网络或 DNS$tip"
            else -> "网络请求失败：${msg.ifEmpty { e.javaClass.simpleName }}$tip"
        }
    }

    private fun getText(url: String, headers: Map<String, String> = emptyMap(), auth: Boolean = false, source: OnlineSource? = null): String {
        val b = Request.Builder().url(url).header("User-Agent", USER_AGENT)
        for ((k, v) in headers) b.header(k, v)
        val client = if (auth) authHttp else publicHttp
        try {
            client.newCall(b.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw CocException(httpMessage(resp.code, body, source))
                return body
            }
        } catch (e: IOException) {
            throw CocException(networkMessage(e, source))
        }
    }

    private fun postJson(url: String, payload: String, headers: Map<String, String> = emptyMap(), source: OnlineSource? = null): String {
        val b = Request.Builder().url(url).post(payload.toRequestBody(jsonType)).header("User-Agent", USER_AGENT)
        for ((k, v) in headers) b.header(k, v)
        try {
            authHttp.newCall(b.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw CocException(httpMessage(resp.code, body, source))
                return body
            }
        } catch (e: IOException) {
            throw CocException(networkMessage(e, source))
        }
    }

    suspend fun search(source: OnlineSource, query: String, config: WebSearchConfig = WebSearchConfig()): List<SearchItem> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty()) throw CocException("请输入搜索关键词或网页链接")
            when (source) {
                OnlineSource.WikiZh -> parseMediaWiki(getText(wikiSearchUrl("zh", q), source = source), source, "zh")
                OnlineSource.WikiEn -> parseMediaWiki(getText(wikiSearchUrl("en", q), source = source), source, "en")
                OnlineSource.Open5e -> parseOpen5e(getText(open5eSearchUrl(q), source = source))
                OnlineSource.Dnd5eSrd -> searchDnd5e(q)
                OnlineSource.Ddg -> parseDdg(getText("https://api.duckduckgo.com/?q=${enc(q)}&format=json&no_html=1&skip_disambig=1", source = source))
                OnlineSource.JinaUrl -> listOf(fetchJina(q, config.jinaKey))
                OnlineSource.Web -> searchWeb(q, config)
            }
        }

    suspend fun fetchDetail(item: SearchItem, config: WebSearchConfig = WebSearchConfig()): SearchItem =
        withContext(Dispatchers.IO) {
            if (item.detail.isNotBlank()) return@withContext item
            when (item.source) {
                OnlineSource.WikiZh -> {
                    val body = getText(wikiExtractUrl("zh", item.title), source = item.source)
                    val text = parseWikiExtract(body)
                    item.copy(detail = text.ifEmpty { item.snippet })
                }
                OnlineSource.WikiEn -> {
                    val body = getText(wikiExtractUrl("en", item.title), source = item.source)
                    val text = parseWikiExtract(body)
                    item.copy(detail = text.ifEmpty { item.snippet })
                }
                OnlineSource.Dnd5eSrd -> {
                    if (item.url.isBlank()) item
                    else {
                        val raw = getText(item.url, source = item.source)
                        item.copy(detail = formatJsonPretty(raw))
                    }
                }
                else -> {
                    if (item.url.startsWith("http")) {
                        val md = fetchJina(item.url, config.jinaKey).detail
                        item.copy(detail = md.ifEmpty { item.snippet })
                    } else item.copy(detail = item.snippet)
                }
            }
        }

    private fun fetchJina(url: String, jinaKey: String): SearchItem {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            throw CocException("请输入以 http:// 或 https:// 开头的网页链接")
        }
        val headers = if (jinaKey.isNotBlank()) mapOf("Authorization" to "Bearer ${jinaKey.trim()}") else emptyMap()
        val md = getText("https://r.jina.ai/$cleanUrl", headers, auth = jinaKey.isNotBlank(), source = OnlineSource.JinaUrl).take(MAX_DETAIL)
        val firstHeading = md.lineSequence().firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim()
            ?: md.lineSequence().firstOrNull { it.startsWith("Title:") }?.removePrefix("Title:")?.trim()
            ?: cleanUrl.take(60)
        return SearchItem(
            source = OnlineSource.JinaUrl,
            title = firstHeading.take(80),
            snippet = md.replace('\n', ' ').trim().take(180),
            url = cleanUrl,
            detail = md,
        )
    }

    private fun searchDnd5e(query: String): List<SearchItem> {
        val out = mutableListOf<SearchItem>()
        for (cat in listOf("spells", "monsters", "equipment", "classes", "rules")) {
            val raw = try {
                getText("https://www.dnd5eapi.co/api/2014/$cat?name=${enc(query)}", source = OnlineSource.Dnd5eSrd)
            } catch (_: CocException) {
                continue
            }
            out += parseDnd5eList(raw, cat)
            if (out.size >= 15) break
        }
        return out.take(15)
    }

    private fun searchWeb(query: String, config: WebSearchConfig): List<SearchItem> {
        if (!config.ready) throw CocException("请先在“设置 → 搜索接口”填写 SearXNG 实例地址或 Tavily / Serper / Bocha API Key")
        return when (config.provider) {
            "searxng" -> {
                val base = config.baseUrl.trim().trimEnd('/')
                val raw = getText("$base/search?q=${enc(query)}&format=json&language=zh-CN", source = OnlineSource.Web)
                parseSearxng(raw)
            }
            "tavily" -> {
                val payload = buildJsonObject {
                    put("api_key", config.apiKey.trim())
                    put("query", query)
                    put("max_results", 8)
                }.toString()
                parseTavily(postJson("https://api.tavily.com/search", payload, source = OnlineSource.Web))
            }
            "serper" -> {
                val payload = buildJsonObject {
                    put("q", query)
                    put("num", 8)
                }.toString()
                parseSerper(postJson("https://google.serper.dev/search", payload, mapOf("X-API-KEY" to config.apiKey.trim()), source = OnlineSource.Web))
            }
            "bocha" -> {
                val payload = buildJsonObject {
                    put("query", query)
                    put("count", 8)
                    put("summary", true)
                }.toString()
                parseBocha(postJson("https://api.bochaai.com/v1/web-search", payload, mapOf("Authorization" to "Bearer ${config.apiKey.trim()}"), source = OnlineSource.Web))
            }
            else -> throw CocException("未知的搜索服务：${config.provider}")
        }
    }

    companion object {
        const val USER_AGENT = "D101-Android/1.0.1 (TRPG Assistant)"
        const val SECRET_SEARCH_KEY = "search:key"
        const val SECRET_JINA_KEY = "search:jina"
        private const val MAX_DETAIL = 24_000

        private val htmlTags = Regex("<[^>]+>")

        fun open5eSearchUrl(query: String): String =
            "https://api.open5e.com/v2/search/?query=${URLEncoder.encode(query, "UTF-8")}&limit=10"

        fun wikiSearchUrl(lang: String, query: String): String =
            "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=${URLEncoder.encode(query, "UTF-8")}&srlimit=8&utf8=1&format=json"

        fun wikiExtractUrl(lang: String, title: String): String =
            "https://$lang.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&redirects=1${if (lang == "zh") "&variant=zh-cn" else ""}&titles=${URLEncoder.encode(title, "UTF-8")}&format=json"

        fun toBook(item: SearchItem, role: BookRole, asLorebook: Boolean = false, system: RuleSystem? = null): Book {
            val content = item.detail.ifBlank { item.snippet }.take(MAX_DETAIL)
            val sourceNote = if (item.url.isNotBlank()) "\n\n来源：${item.url}" else ""
            return if (asLorebook && role == BookRole.Story) {
                Book(
                    id = newId(),
                    role = role,
                    kind = BookKind.Lorebook,
                    title = item.title.take(100),
                    entries = listOf(
                        LoreEntry(
                            id = newId(),
                            title = item.title.take(80),
                            keys = listOf(item.title.take(40)).filter { it.isNotEmpty() },
                            content = (content + sourceNote).take(4000),
                            enabled = true,
                            order = 10.0,
                        ),
                    ),
                    createdAt = System.currentTimeMillis(),
                    system = system,
                )
            } else {
                Book(
                    id = newId(),
                    role = role,
                    kind = BookKind.Text,
                    title = item.title.take(100),
                    text = content + sourceNote,
                    createdAt = System.currentTimeMillis(),
                    system = system ?: if (item.source == OnlineSource.Open5e || item.source == OnlineSource.Dnd5eSrd) RuleSystem.Dnd5e else null,
                )
            }
        }

        internal fun stripHtml(s: String): String = s.replace(htmlTags, "").replace("&quot;", "\"").replace("&amp;", "&").replace("&#039;", "'").trim()

        internal fun parseMediaWiki(raw: String, source: OnlineSource, lang: String): List<SearchItem> {
            val root = json.parseToJsonElement(raw)
            val arr = root.get("query")?.get("search") as? JsonArray ?: return emptyList()
            return arr.mapNotNull { e ->
                val title = e.get("title").str().trim()
                if (title.isEmpty()) null
                else SearchItem(
                    source = source,
                    title = title,
                    snippet = stripHtml(e.get("snippet").str()),
                    url = "https://$lang.wikipedia.org/wiki/${URLEncoder.encode(title.replace(' ', '_'), "UTF-8")}",
                )
            }
        }

        internal fun parseWikiExtract(raw: String): String {
            val root = json.parseToJsonElement(raw)
            val pages = root.get("query")?.get("pages") as? JsonObject ?: return ""
            return pages.values.firstNotNullOfOrNull { it.get("extract").str().trim().ifEmpty { null } }.orEmpty().take(MAX_DETAIL)
        }

        internal fun parseOpen5e(raw: String): List<SearchItem> {
            val root = json.parseToJsonElement(raw)
            val arr = root.get("results") as? JsonArray ?: return emptyList()
            return arr.mapNotNull { e ->
                // 兼容 Open5e v2（object_name/object_pk/object_model/document.name）与旧版 v1 字段
                val name = e.get("object_name", "name", "title").str().trim()
                if (name.isEmpty()) null
                else {
                    val text = e.get("text", "desc").str().trim()
                    val route = e.get("route").str().trim()
                    val pk = e.get("object_pk").str().trim()
                    val model = e.get("object_model").str().trim()
                    val slug = e.get("slug").str().trim()
                    val docName = (e.get("document") as? JsonObject)?.get("name").str().trim()
                    val src = docName.ifEmpty { e.get("document__title", "document__slug").str().trim() }
                    val cleanRoute = route.trim('/')
                    val url = when {
                        route.startsWith("http") -> route
                        cleanRoute.isNotEmpty() && pk.isNotEmpty() -> "https://api.open5e.com/$cleanRoute/$pk/"
                        cleanRoute.isNotEmpty() -> "https://open5e.com/$cleanRoute"
                        slug.isNotEmpty() -> open5eSearchUrl(name)
                        else -> ""
                    }
                    SearchItem(
                        source = OnlineSource.Open5e,
                        title = name,
                        snippet = listOf(model, src, text.replace('\n', ' ').take(140)).filter { it.isNotEmpty() }.joinToString(" · "),
                        url = url,
                        detail = listOfNotNull(
                            "# $name",
                            model.takeIf { it.isNotEmpty() }?.let { "类型：$it" },
                            src.takeIf { it.isNotEmpty() }?.let { "来源：$it" },
                            text.takeIf { it.isNotEmpty() },
                        ).joinToString("\n\n").take(MAX_DETAIL),
                    )
                }
            }
        }

        internal fun parseDnd5eList(raw: String, category: String): List<SearchItem> {
            val root = json.parseToJsonElement(raw)
            val arr = root.get("results") as? JsonArray ?: return emptyList()
            return arr.mapNotNull { e ->
                val name = e.get("name").str().trim()
                val url = e.get("url").str().trim()
                if (name.isEmpty()) null
                else SearchItem(
                    source = OnlineSource.Dnd5eSrd,
                    title = name,
                    snippet = "D&D 5e SRD · $category",
                    url = if (url.startsWith("http")) url else "https://www.dnd5eapi.co$url",
                )
            }
        }

        internal fun parseDdg(raw: String): List<SearchItem> {
            val root = json.parseToJsonElement(raw)
            val out = mutableListOf<SearchItem>()
            val abs = root.get("AbstractText").str().trim()
            if (abs.isNotEmpty()) {
                out += SearchItem(
                    source = OnlineSource.Ddg,
                    title = root.get("Heading").str().ifEmpty { "DuckDuckGo 摘要" },
                    snippet = abs.take(180),
                    url = root.get("AbstractURL").str(),
                    detail = abs,
                )
            }
            val related = root.get("RelatedTopics") as? JsonArray ?: return out
            for (t in related) {
                val txt = t.get("Text").str().trim()
                if (txt.isNotEmpty()) {
                    out += SearchItem(
                        source = OnlineSource.Ddg,
                        title = txt.substringBefore(" - ").take(60),
                        snippet = txt.take(180),
                        url = t.get("FirstURL").str(),
                        detail = txt,
                    )
                }
                if (out.size >= 10) break
            }
            return out
        }

        internal fun parseSearxng(raw: String): List<SearchItem> {
            val root = json.parseToJsonElement(raw)
            val arr = root.get("results") as? JsonArray ?: return emptyList()
            return arr.take(10).mapNotNull { e ->
                val title = e.get("title").str().trim()
                if (title.isEmpty()) null
                else SearchItem(OnlineSource.Web, title, e.get("content").str().trim().take(200), e.get("url").str())
            }
        }

        internal fun parseTavily(raw: String): List<SearchItem> {
            val root = json.parseToJsonElement(raw)
            val arr = root.get("results") as? JsonArray ?: return emptyList()
            return arr.take(10).mapNotNull { e ->
                val title = e.get("title").str().trim()
                if (title.isEmpty()) null
                else SearchItem(OnlineSource.Web, title, e.get("content").str().trim().take(220), e.get("url").str(), e.get("content").str().trim().take(MAX_DETAIL))
            }
        }

        internal fun parseSerper(raw: String): List<SearchItem> {
            val root = json.parseToJsonElement(raw)
            val arr = root.get("organic") as? JsonArray ?: return emptyList()
            return arr.take(10).mapNotNull { e ->
                val title = e.get("title").str().trim()
                if (title.isEmpty()) null
                else SearchItem(OnlineSource.Web, title, e.get("snippet").str().trim().take(220), e.get("link").str())
            }
        }

        internal fun parseBocha(raw: String): List<SearchItem> {
            val root = json.parseToJsonElement(raw)
            val arr = (root.get("data")?.get("webPages")?.get("value") ?: root.get("webPages")?.get("value")) as? JsonArray ?: return emptyList()
            return arr.take(10).mapNotNull { e ->
                val name = e.get("name", "title").str().trim()
                val summary = e.get("summary", "snippet").str().trim()
                if (name.isEmpty()) null
                else SearchItem(OnlineSource.Web, name, summary.take(220), e.get("url").str(), summary.take(MAX_DETAIL))
            }
        }

        internal fun formatJsonPretty(raw: String): String = try {
            val el = json.parseToJsonElement(raw)
            val sb = StringBuilder()
            fun render(v: JsonElement, indent: Int) {
                val pad = "  ".repeat(indent)
                when (v) {
                    is JsonPrimitive -> sb.append(v.content)
                    is JsonArray -> for (x in v.take(30)) {
                        sb.append(pad).append("- ")
                        if (x is JsonPrimitive) sb.appendLine(x.content) else { sb.appendLine(); render(x, indent + 1) }
                    }
                    is JsonObject -> for ((k, x) in v) {
                        if (k in setOf("index", "url", "updated_at")) continue
                        if (x is JsonPrimitive) sb.appendLine("$pad$k: ${x.content}")
                        else { sb.appendLine("$pad$k:"); render(x, indent + 1) }
                    }
                }
            }
            render(el, 0)
            sb.toString().trim().take(MAX_DETAIL)
        } catch (_: IllegalArgumentException) {
            raw.take(MAX_DETAIL)
        }
    }
}
