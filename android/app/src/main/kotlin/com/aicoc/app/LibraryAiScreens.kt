package com.aicoc.app

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aicoc.core.RuleSystem
import com.aicoc.core.engine.AiAuthor
import com.aicoc.core.engine.Book
import com.aicoc.core.engine.BookKind
import com.aicoc.core.engine.BookRole
import com.aicoc.core.engine.ModuleOutline
import com.aicoc.core.engine.Role
import com.aicoc.core.net.OnlineSearchClient
import com.aicoc.core.net.OnlineSource
import com.aicoc.core.net.SearchItem
import com.aicoc.core.net.WebSearchConfig

/** AI 从零构建模组（两步大纲→正文）、故事书（世界书/长文）与规则书。 */
class AiBookScreen(app: AppModel, initialRole: BookRole) : Screen(app) {
    override val title = "AI 生成资料"
    private var role by mutableStateOf(initialRole)
    private var system by mutableStateOf(app.lastSystem)
    private var topic by mutableStateOf("")
    private var era by mutableStateOf("1920s")
    private var tone by mutableStateOf("")
    private var asLorebook by mutableStateOf(true)
    private var outline by mutableStateOf<ModuleOutline?>(null)
    private var draft by mutableStateOf<Book?>(null)
    private var progress by mutableStateOf("")

    @Composable
    override fun Content(pad: PaddingValues) = Body(pad, 12.dp) {
        item("cfg") {
            Panel("生成设定") {
                Segments(roles, role.name) {
                    role = BookRole.valueOf(it)
                    outline = null
                    draft = null
                }
                Pick("适用规则", systemOptions(), system.name) { system = RuleSystem.valueOf(it) }
                Field(
                    "主题与需求",
                    topic,
                    placeholder = when (role) {
                        BookRole.Module -> "例如：冬季海港灯塔失踪案，含 2 个反转与非战斗解法"
                        BookRole.Story -> "例如：民国上海租界暗巷、报馆、地下药坊与神秘社团"
                        BookRole.Rules -> "例如：轻量化 2D6 生存探险规则，带理智/疲劳与装备耐久"
                    },
                    max = 2000,
                    lines = 3,
                ) { topic = it }
                if (role != BookRole.Rules) Field("时代或背景（可选）", era, max = 40) { era = it }
                if (role == BookRole.Module) Field("氛围或偏好（可选）", tone, placeholder = "如：克制悬疑、快节奏动作", max = 120) { tone = it }
                if (role == BookRole.Story) {
                    SwitchRow("生成世界书词条（推荐）", "按关键词自动触发，省上下文；关闭则生成分节长文。", asLorebook) { asLorebook = it }
                }
                Muted("产物为 AI 原创初稿，保存前可预览，开团前请核对关键数值与线索自洽。")
                Buttons {
                    when (role) {
                        BookRole.Module -> Btn("第一步：生成模组大纲", Look.Primary, Icons.Sparkle, Modifier.fillMaxWidth(), "正在构思大纲…") {
                            draft = null
                            outline = AiAuthor.draftModuleOutline({ services.chat(Role.Kp, it) }, topic, system, era, tone = tone)
                        }
                        BookRole.Story -> Btn(if (asLorebook) "生成世界书词条" else "生成设定长文", Look.Primary, Icons.Sparkle, Modifier.fillMaxWidth(), "正在生成…") {
                            draft = if (asLorebook) AiAuthor.createLorebook({ services.chat(Role.Kp, it) }, topic, system, era)
                            else AiAuthor.createStoryText({ services.chat(Role.Kp, it) }, topic, system, era)
                        }
                        BookRole.Rules -> Btn("生成规则书与要点", Look.Primary, Icons.Sparkle, Modifier.fillMaxWidth(), "正在设计规则…") {
                            draft = AiAuthor.createRuleBook({ services.chat(Role.Kp, it) }, topic, system)
                        }
                    }
                }
                if (progress.isNotEmpty()) Loading(progress)
            }
        }
        val o = outline
        if (o != null && draft == null) {
            item("outline") {
                Panel("模组大纲预览") {
                    SelectionContainer { Rich(o.toMarkdown()) }
                    Btn("第二步：按场景扩写正文并生成索引", Look.Primary, Icons.Sparkle, Modifier.fillMaxWidth(), "正在扩写…") {
                        try {
                            draft = AiAuthor.expandModule({ services.chat(Role.Kp, it) }, o, system) { i, total, msg -> progress = msg }
                        } finally {
                            progress = ""
                        }
                    }
                }
            }
        }
        val d = draft
        if (d != null) {
            item("preview") {
                Panel("预览：《${d.title}》") {
                    Muted(if (d.kind == BookKind.Lorebook) "世界书 · ${d.entries.size} 个词条" else "长文 · %,d 字".format(d.text.length))
                    d.sheet?.let { s -> Tile { Strong("规则要点"); Muted(s.toText()) } }
                    if (d.kind == BookKind.Lorebook) {
                        for (e in d.entries.take(20)) {
                            Tile {
                                Strong(e.title)
                                if (e.keys.isNotEmpty()) Muted("关键词：${e.keys.joinToString("、")}")
                                Text(e.content, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    } else {
                        SelectionContainer { Rich(d.text.take(8000)) }
                        if (d.text.length > 8000) Muted("预览仅显示前 8,000 字，保存后可在资料库查看全文。")
                    }
                    Buttons {
                        Btn("保存到资料库", Look.Primary, Icons.Save) {
                            io { store.save(d) }
                            app.say("已保存到资料库：《${d.title}》")
                            app.replace(BookScreen(app, d.id, d.title))
                        }
                        PlainBtn("丢弃草稿") { draft = null }
                    }
                }
            }
        }
    }
}

/** 免 Key 开放数据源 + 可选配置网页搜索（SearXNG / Tavily / Serper / Bocha）与 r.jina.ai 抓取导入。 */
class OnlineBookSearchScreen(app: AppModel, initialRole: BookRole) : Screen(app) {
    override val title = "在线搜索与导入"
    private val client = OnlineSearchClient(services.http)
    private var source by mutableStateOf(OnlineSource.WikiZh)
    private var targetRole by mutableStateOf(if (initialRole == BookRole.Rules) BookRole.Rules else BookRole.Story)
    private var query by mutableStateOf("")
    private var results by mutableStateOf<List<SearchItem>>(emptyList())
    private var selected by mutableStateOf<SearchItem?>(null)
    private var searched by mutableStateOf(false)
    private var lastError by mutableStateOf("")

    private fun webConfig(forSource: OnlineSource): WebSearchConfig {
        val p = services.prefs.value
        val needWebKey = forSource == OnlineSource.Web
        val needJinaKey = forSource in setOf(OnlineSource.JinaUrl, OnlineSource.Web, OnlineSource.Ddg)
        val key = if (needWebKey) services.secrets.get(OnlineSearchClient.SECRET_SEARCH_KEY).orEmpty() else ""
        val jina = if (needJinaKey) services.secrets.get(OnlineSearchClient.SECRET_JINA_KEY).orEmpty() else ""
        return WebSearchConfig(p.searchProvider, p.searchUrl, key, jina)
    }

    private fun hasCjk(s: String): Boolean = s.any { it in '\u4e00'..'\u9fff' }

    @Composable
    override fun Content(pad: PaddingValues) = Body(pad, 12.dp) {
        item("search") {
            Panel("搜索源") {
                Pick("数据源", OnlineSource.entries.map { it.name to it.label }, source.name) {
                    source = OnlineSource.valueOf(it)
                    results = emptyList()
                    selected = null
                    searched = false
                    lastError = ""
                    if (source == OnlineSource.Open5e || source == OnlineSource.Dnd5eSrd) targetRole = BookRole.Rules
                }
                Muted(source.hint)
                Field(
                    if (source == OnlineSource.JinaUrl) "网页链接" else "关键词",
                    query,
                    placeholder = when (source) {
                        OnlineSource.JinaUrl -> "https://..."
                        OnlineSource.Open5e, OnlineSource.Dnd5eSrd -> "例如：fireball、goblin、longsword"
                        else -> "例如：克苏鲁神话、1920年代上海、维多利亚伦敦"
                    },
                    max = 400,
                ) { query = it }
                Btn(if (source == OnlineSource.JinaUrl) "读取网页正文" else "搜索", Look.Primary, Icons.Search, Modifier.fillMaxWidth(), "正在查询…") {
                    lastError = ""
                    try {
                        val cfg = io { webConfig(source) }
                        val list = client.search(source, query, cfg)
                        results = list
                        selected = if (list.size == 1 && source == OnlineSource.JinaUrl) list[0] else null
                        searched = true
                        if (list.isEmpty()) app.say("没有找到匹配结果")
                    } catch (e: com.aicoc.core.CocException) {
                        lastError = e.message.orEmpty()
                        throw e
                    }
                }
                if (lastError.isNotEmpty()) {
                    Note {
                        Strong("搜索失败")
                        Text(lastError, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        val sel = selected
        if (sel != null) {
            item("detail") {
                Panel("导入预览：${sel.title}") {
                    if (sel.url.isNotBlank()) Muted(sel.url)
                    Pick("存为", roles, targetRole.name) { targetRole = BookRole.valueOf(it) }
                    SelectionContainer { Text(sel.detail.ifBlank { sel.snippet }.take(8000), style = MaterialTheme.typography.bodySmall) }
                    if (sel.detail.length > 8000) Muted("预览仅显示前 8,000 字，保存后会保留更多内容。")
                    Buttons {
                        Btn("保存为长文", Look.Primary, Icons.Save) {
                            val b = OnlineSearchClient.toBook(sel, targetRole, asLorebook = false)
                            io { store.save(b) }
                            app.say("已保存：《${b.title}》")
                            app.replace(BookScreen(app, b.id, b.title))
                        }
                        if (targetRole == BookRole.Story) {
                            Btn("保存为世界书词条") {
                                val b = OnlineSearchClient.toBook(sel, BookRole.Story, asLorebook = true)
                                io { store.save(b) }
                                app.say("已存入故事书词条：《${b.title}》")
                                app.replace(BookScreen(app, b.id, b.title))
                            }
                        }
                        PlainBtn("返回列表") { selected = null }
                    }
                }
            }
        } else {
            if (searched && results.isEmpty() && lastError.isEmpty()) item("empty") {
                val langTip = if (source in setOf(OnlineSource.Open5e, OnlineSource.Dnd5eSrd, OnlineSource.Ddg) && hasCjk(query)) {
                    "该数据源主要收录英文词条，请改用英文关键词（如 fireball、goblin、cthulhu）重试。"
                } else "没有检索到结果，可换个关键词或数据源。"
                Empty(langTip)
            }
            items(results, { "${it.source}-${it.title}-${it.url}" }) { item ->
                ListCard({
                    task {
                        val cfg = io { webConfig(item.source) }
                        selected = client.fetchDetail(item, cfg)
                    }
                }) {
                    Text(item.title, style = MaterialTheme.typography.titleMediumEmphasized)
                    if (item.snippet.isNotBlank()) Muted(item.snippet)
                }
            }
        }
    }
}
