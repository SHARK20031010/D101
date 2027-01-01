package com.aicoc.core.engine

import com.aicoc.core.*
import com.aicoc.core.engine.AiLibrary.askJson
import com.aicoc.core.engine.AiLibrary.number
import com.aicoc.core.engine.AiLibrary.numbers
import com.aicoc.core.engine.AiLibrary.strings
import com.aicoc.core.engine.AiLibrary.text
import com.aicoc.core.importer.LoreEntry
import com.aicoc.core.importer.get
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** 模组生成第一步：大纲预览，供用户确认后再分场景扩写正文。 */
data class ModuleOutline(
    val title: String,
    val hook: String,
    val truth: String,
    val scenes: List<IndexItem>,
    val npcs: List<IndexItem>,
    val clues: List<IndexItem>,
) {
    fun toMarkdown(): String = buildString {
        appendLine("# $title")
        if (hook.isNotEmpty()) appendLine("\n## 开场引子\n$hook")
        if (truth.isNotEmpty()) appendLine("\n## 幕后真相\n$truth")
        if (scenes.isNotEmpty()) {
            appendLine("\n## 场景")
            for (s in scenes) appendLine("- **${s.name}**：${s.note}")
        }
        if (npcs.isNotEmpty()) {
            appendLine("\n## 人物")
            for (n in npcs) appendLine("- **${n.name}**：${n.note}")
        }
        if (clues.isNotEmpty()) {
            appendLine("\n## 线索")
            for (c in clues) appendLine("- **${c.name}**：${c.note}")
        }
    }.trim()
}

/** AI 从零构建模组、故事书（世界书/短文）和规则书。 */
object AiAuthor {
    private fun itemList(v: JsonElement, key: String, max: Int): List<IndexItem> =
        (v.get(key) as? JsonArray).orEmpty().mapNotNull { e ->
            val name = text(e, "name", 80)
            if (name.isEmpty()) null else IndexItem(name, text(e, "note", 400))
        }.take(max)

    // ---------- 模组：两步防截断 ----------

    suspend fun draftModuleOutline(
        ask: Ask,
        topic: String,
        system: RuleSystem = RuleSystem.Coc7,
        era: String = "",
        players: String = "2–4 人",
        tone: String = "",
    ): ModuleOutline {
        val cleanTopic = topic.trim()
        if (cleanTopic.isEmpty()) throw CocException("请填写模组主题或想法")
        val prompt = listOfNotNull(
            "规则体系：${RpgSystem.label(system)}",
            era.trim().takeIf { it.isNotEmpty() }?.let { "时代背景：$it" },
            "建议人数：$players",
            tone.trim().takeIf { it.isNotEmpty() }?.let { "氛围与风格：$it" },
            "模组构想：$cleanTopic",
            """输出 {"title":"模组标题","hook":"开场引子(1-2句)","truth":"幕后真相(2-4句)","scenes":[{"name":"场景名","note":"本场发生什么、检定或选择点"}],"npcs":[{"name":"NPC名","note":"身份、动机、态度、所知秘密"}],"clues":[{"name":"线索名","note":"在哪发现、指向何处、无单点死锁"}]}；场景 3–6 个，NPC 3–6 个，线索 4–8 条。""",
        ).joinToString("\n")
        return askJson(
            ask,
            "你是资深中文跑团模组设计者，擅长构建逻辑自洽、多线索容错、玩家能动性强的短中篇模组。",
            prompt,
        ) { v ->
            val title = text(v, "title", 80).ifEmpty { throw CocException("缺少 title") }
            val scenes = itemList(v, "scenes", 8)
            if (scenes.isEmpty()) throw CocException("至少需要 1 个场景")
            ModuleOutline(
                title = title,
                hook = text(v, "hook", 500),
                truth = text(v, "truth", 1200),
                scenes = scenes,
                npcs = itemList(v, "npcs", 12),
                clues = itemList(v, "clues", 16),
            )
        }
    }

    /** 基于已确认大纲逐场景扩写，并自动写入 ModuleIndex。 */
    suspend fun expandModule(
        ask: Ask,
        outline: ModuleOutline,
        system: RuleSystem = RuleSystem.Coc7,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> },
    ): Book {
        val parts = mutableListOf<String>()
        parts += "# ${outline.title}"
        if (outline.hook.isNotEmpty()) parts += "## 开场引子\n${outline.hook}"
        if (outline.truth.isNotEmpty()) parts += "## 幕后真相\n${outline.truth}"
        if (outline.npcs.isNotEmpty()) {
            parts += "## 主要人物\n" + outline.npcs.joinToString("\n") { "- **${it.name}**：${it.note}" }
        }
        val total = outline.scenes.size
        outline.scenes.forEachIndexed { idx, scene ->
            onProgress(idx, total, "正在扩写场景 ${idx + 1}/$total：${scene.name}")
            val body = askJson(
                ask,
                "你是中文跑团模组作者，正在为${RpgSystem.label(system)}模组扩写单个场景。写清可感官描写、NPC 可扮演细节、线索获取路径、失败代价与推进衔接，不堆废话。",
                buildString {
                    appendLine("模组：《${outline.title}》")
                    appendLine("真相：${outline.truth}")
                    if (outline.npcs.isNotEmpty()) appendLine("人物：${outline.npcs.joinToString("；") { "${it.name}(${it.note})" }}")
                    if (outline.clues.isNotEmpty()) appendLine("线索清单：${outline.clues.joinToString("；") { "${it.name}(${it.note})" }}")
                    appendLine("当前场景（${idx + 1}/$total）：${scene.name} —— ${scene.note}")
                    appendLine("""输出 {"body":"本场景完整主持人用 Markdown 正文（约 400–800 字，含建议检定/线索/分支后果）"}""")
                },
            ) { v -> text(v, "body", 6000).ifEmpty { throw CocException("场景正文为空") } }
            parts += "## 第${idx + 1}场：${scene.name}\n\n$body"
        }
        if (outline.clues.isNotEmpty()) {
            parts += "## 线索总表\n" + outline.clues.joinToString("\n") { "- **${it.name}**：${it.note}" }
        }
        onProgress(total, total, "完成")
        return Book(
            id = newId(),
            role = BookRole.Module,
            kind = BookKind.Text,
            title = outline.title.take(100),
            text = parts.joinToString("\n\n"),
            index = ModuleIndex(outline.scenes, outline.npcs, outline.clues),
            createdAt = System.currentTimeMillis(),
            system = system,
        )
    }

    // ---------- 故事书：世界书词条 / 短篇设定 ----------

    suspend fun createLorebook(
        ask: Ask,
        topic: String,
        system: RuleSystem? = null,
        era: String = "",
        count: Int = 12,
    ): Book {
        val clean = topic.trim()
        if (clean.isEmpty()) throw CocException("请填写故事书/世界书主题")
        val targetCount = count.coerceIn(4, 24)
        return askJson(
            ask,
            "你是跑团世界观设定作者，擅长撰写可按关键词触发的精炼世界书词条（地点、势力、人物、物品、传闻、风俗）。每条信息密度高、可直接给主持人引用。",
            listOfNotNull(
                system?.let { "适用规则：${RpgSystem.label(it)}" },
                era.trim().takeIf { it.isNotEmpty() }?.let { "时代背景：$it" },
                "主题与需求：$clean",
                "生成 $targetCount 条左右的结构化词条。",
                """输出 {"title":"世界书名称","entries":[{"title":"词条标题","keys":["关键词1","关键词2"],"content":"80–220字设定正文","constant":false}]}""",
            ).joinToString("\n"),
        ) { v ->
            val title = text(v, "title", 80).ifEmpty { clean.take(40) }
            val entries = (v.get("entries") as? JsonArray).orEmpty().mapIndexedNotNull { i, e ->
                val t = text(e, "title", 80)
                val body = text(e, "content", 4000)
                if (t.isEmpty() || body.isEmpty()) null
                else LoreEntry(
                    id = newId(),
                    title = t,
                    keys = strings(e, "keys", 10).ifEmpty { listOf(t) },
                    content = body,
                    constant = (e.get("constant") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true,
                    enabled = true,
                    order = (i + 1) * 10.0,
                )
            }.take(30)
            if (entries.isEmpty()) throw CocException("未生成有效词条")
            Book(
                id = newId(),
                role = BookRole.Story,
                kind = BookKind.Lorebook,
                title = title,
                entries = entries,
                createdAt = System.currentTimeMillis(),
                system = system,
            )
        }
    }

    suspend fun createStoryText(
        ask: Ask,
        topic: String,
        system: RuleSystem? = null,
        era: String = "",
    ): Book {
        val clean = topic.trim()
        if (clean.isEmpty()) throw CocException("请填写设定主题")
        return askJson(
            ask,
            "你是跑团世界观设定作者，请编写结构清晰、带分节标题（##）且方便检索的设定手册正文。",
            listOfNotNull(
                system?.let { "适用规则：${RpgSystem.label(it)}" },
                era.trim().takeIf { it.isNotEmpty() }?.let { "时代背景：$it" },
                "主题与需求：$clean",
                """输出 {"title":"设定书标题","text":"约 1000–2500 字 Markdown 分节设定正文（含地理/势力/日常/冲突/禁忌）"}""",
            ).joinToString("\n"),
        ) { v ->
            val title = text(v, "title", 80).ifEmpty { clean.take(40) }
            val body = text(v, "text", 20000).ifEmpty { throw CocException("正文为空") }
            Book(
                id = newId(),
                role = BookRole.Story,
                kind = BookKind.Text,
                title = title,
                text = body,
                createdAt = System.currentTimeMillis(),
                system = system,
            )
        }
    }

    // ---------- 规则书：RuleSheet + 条文正文 ----------

    suspend fun createRuleBook(
        ask: Ask,
        topic: String,
        system: RuleSystem = RuleSystem.Custom,
    ): Book {
        val clean = topic.trim()
        if (clean.isEmpty()) throw CocException("请填写规则设计想法")
        return askJson(
            ask,
            "你是桌面角色扮演游戏规则设计师，负责设计一套数值自洽、流程清楚、便于 AI 主持人和玩家执行的轻量中文规则书。",
            listOf(
                "目标体系：${RpgSystem.label(system)}（若为通用规则，可自由定义检定骰与属性）",
                "规则构想：$clean",
                """输出 {"title":"规则书名称","sheet":{"dice":"如2D6或1D100","low":false,"target":8,"hp":12,"stats":{"体魄":2},"skills":{"观察":1},"resources":[{"name":"运气","max":3,"rest":"long"}],"summary":"核心机制摘要(200–500字)"},"text":"分节 Markdown 规则正文（含 ## 核心检定、## 角色创建、## 战斗与对抗、## 伤病与恢复、## 示例）"}""",
                "注意：dice 必须是标准骰子表达式（如 2D6、1D20、1D100）；low=true 表示掷不大于数值成功（此时 target 设为 null）。",
            ).joinToString("\n"),
        ) { v ->
            val title = text(v, "title", 80).ifEmpty { clean.take(40) }
            val body = text(v, "text", 24000).ifEmpty { throw CocException("规则正文为空") }
            val s = v.get("sheet")
            val sheet = if (s == null) null else {
                val low = (s.get("low") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true
                val rawDice = text(s, "dice", 40)
                if (rawDice.isNotEmpty()) Dice.range(rawDice)
                RuleSheet(
                    dice = rawDice,
                    low = low,
                    target = if (low) null else number(s.get("target"), "sheet.target"),
                    hp = (number(s.get("hp"), "sheet.hp") ?: 0).coerceIn(0, 999),
                    stats = numbers(s, "stats").associate { it.first.take(60) to it.second.coerceIn(-999, 999) },
                    skills = numbers(s, "skills").associate { it.first.take(60) to it.second.coerceIn(-999, 999) },
                    resources = RpgLibrary.resources(s),
                    summary = text(s, "summary", RuleSheet.MAX_SUMMARY),
                ).checked()
            }
            Book(
                id = newId(),
                role = BookRole.Rules,
                kind = BookKind.Text,
                title = title,
                text = body,
                createdAt = System.currentTimeMillis(),
                system = system,
                sheet = sheet,
            )
        }
    }
}
