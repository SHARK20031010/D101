package com.aicoc.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aicoc.core.Backpack
import com.aicoc.core.BagItem
import com.aicoc.core.BagKind
import com.aicoc.core.Character
import com.aicoc.core.CocException
import com.aicoc.core.Persona
import com.aicoc.core.RuleSystem
import com.aicoc.core.SkillCatalog
import com.aicoc.core.SkillMeta
import com.aicoc.core.Skills
import com.aicoc.core.engine.GearCodec
import com.aicoc.core.engine.Role

private val editorBagKinds = listOf(
    BagKind.Weapon to "武器",
    BagKind.Armor to "护甲",
    BagKind.Consumable to "消耗品",
    BagKind.Tool to "工具",
    BagKind.Document to "文件",
    BagKind.Valuable to "贵重物",
    BagKind.Other to "其他",
)

internal fun bagKindLabel(k: BagKind): String = editorBagKinds.firstOrNull { it.first == k }?.second ?: "其他"

/** 分类折叠栏标题：显示分类名、总项数、已加点项数。 */
@Composable
fun CategoryBar(title: String, count: Int, active: Int, expanded: Boolean, onToggle: () -> Unit) {
    val angle by animateFloatAsState(if (expanded) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "cat")
    Row(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClickLabel = if (expanded) "收起$title" else "展开$title", onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Strong(title, Modifier.weight(1f))
        Muted(if (active > 0) "已点 $active / $count" else "$count 项")
        Icon(Icons.Down, null, Modifier.rotate(angle))
    }
}

/** 下拉选择专精与自定义属性绑定的添加面板（CoC7 与 RPG 通用）。 */
@Composable
fun SpecialtyAddPanel(
    c: Character,
    onAdd: (name: String, meta: SkillMeta) -> Unit,
) {
    val isCoc = c.system == RuleSystem.Coc7
    val groups = remember(c.system) { if (isCoc) SkillCatalog.cocGroups() + "自定义" else SkillCatalog.rpgGroups(c.system) }
    var open by remember { mutableStateOf(false) }
    var group by remember(c.system) { mutableStateOf(groups.firstOrNull().orEmpty()) }
    var presetPick by remember(c.system, group) { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var attr by remember(c.system, group) { mutableStateOf(SkillCatalog.defaultAttr(c.system, group)) }
    var note by remember { mutableStateOf("") }
    var base by remember { mutableStateOf("") }
    val presets = remember(c.system, group) { SkillCatalog.presets(c.system, group) }
    val attrOpts = remember(c.system, c.rpg?.stats?.keys?.toList()) { SkillCatalog.attrChoices(c) }

    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        PlainBtn(if (open) "收起添加专精" else "添加专精 / 自定义技能", icon = if (open) Icons.Minus else Icons.Add) { open = !open }
        AnimatedVisibility(open) {
            Tile {
                Pick("专精大类", groups.map { it to it }, group) { g ->
                    group = g
                    presetPick = ""
                    attr = SkillCatalog.defaultAttr(c.system, g)
                    note = ""
                    if (g != "自定义" && isCoc) {
                        val b = com.aicoc.core.GameData.rules.skillGroups[g] ?: 1
                        base = b.toString()
                    } else base = ""
                }
                if (presets.isNotEmpty()) {
                    Pick(
                        "常用专精（下拉快选）",
                        listOf("" to "手动填写或从下列选择") + presets.map { it.name to it.name },
                        presetPick,
                    ) { p ->
                        presetPick = p
                        val hit = presets.find { it.name == p }
                        if (hit != null) {
                            name = hit.name
                            if (hit.attr.isNotEmpty()) attr = hit.attr
                            if (hit.desc.isNotEmpty()) note = hit.desc
                            if (isCoc) base = Skills.base(hit.name, c.attrs).toString()
                        }
                    }
                }
                Field(
                    "技能 / 专精名称",
                    name,
                    placeholder = if (isCoc) "如 技艺:摄影（可只写摄影）" else "如 语言:日语 或 盗贼工具",
                    max = 40,
                ) { name = it }
                Pick("绑定属性", attrOpts, attr) { attr = it }
                if (isCoc) {
                    Field("初始值（可选）", base, hint = "留空按规则默认", max = 3, keyboard = KeyboardType.Number) { base = it.filter { ch -> ch in '0'..'9' } }
                }
                Field("描述（用途与触发场景）", note, placeholder = "例如：拍摄取证、暗房冲印与识别伪造照片", max = 200, lines = 2) { note = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlainBtn("确认添加", Look.Primary, icon = Icons.Add, enabled = name.isNotBlank()) {
                        val raw = name.trim()
                        val fullName = if (isCoc && group != "自定义" && ':' !in raw && !raw.startsWith(group)) "$group:$raw" else raw
                        val normalized = if (isCoc) Skills.normalize(fullName) else com.aicoc.core.RpgRules.canonical(c.system, fullName)
                        if (normalized.isNotEmpty()) {
                            val baseVal = if (isCoc) base.toIntOrNull()?.coerceIn(0, 99) else null
                            onAdd(normalized, SkillMeta(attr = attr, note = note.trim(), base = baseVal))
                            name = ""
                            presetPick = ""
                            note = ""
                            open = false
                        }
                    }
                    PlainBtn("取消", Look.Text) { open = false }
                }
            }
        }
    }
}

/** 逐条物品卡片面板：每件物品显示分类、重量、装备态、描述与功能，支持弹窗编辑与 AI 一键补全。 */
@Composable
fun GearPanel(
    app: AppModel,
    c: Character,
    set: (Character) -> Unit,
) {
    val screen = LocalScreen.current
    val list = c.held
    val unit = Backpack.unit(c.system)
    var bulkText by remember(c.items) { mutableStateOf(c.items.joinToString("\n")) }

    fun saveList(next: List<BagItem>) {
        set(c.setBag(next))
    }

    suspend fun openEditor(existing: BagItem?) {
        var name by mutableStateOf(existing?.name.orEmpty())
        var count by mutableIntStateOf(existing?.count ?: 1)
        var kind by mutableStateOf(existing?.let { Backpack.kindOf(c.system, it) } ?: BagKind.Other)
        var weight by mutableStateOf(existing?.weight?.let(Backpack::number).orEmpty())
        var equipped by mutableStateOf(existing?.equipped ?: false)
        var container by mutableStateOf(existing?.container ?: false)
        var capacity by mutableStateOf(existing?.capacity?.let(Backpack::number).orEmpty())
        var note by mutableStateOf(existing?.note.orEmpty())
        var effect by mutableStateOf(existing?.effect.orEmpty())

        val ok = app.confirm(if (existing == null) "添加物品" else "编辑物品：${existing.name}", ok = "保存") {
            Field("名称", name, placeholder = "例如：老式手电筒", max = 200) { name = it }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text("数量")
                NumBox("数量", count, Modifier.width(84.dp), 1..Backpack.MAX_COUNT) { count = it }
                Pick("分类", editorBagKinds.map { it.first.name to it.second }, kind.name, Modifier.weight(1f)) { kind = BagKind.valueOf(it) }
            }
            Field("单件重量（$unit）", weight, placeholder = "留空按物品表估计", max = 8, keyboard = KeyboardType.Decimal) { weight = it }
            Field("描述（外观、来历或材质）", note, placeholder = "例如：黄铜外壳，父辈留下的旧物", max = 500, lines = 2) { note = it }
            Field("功能 / 效果", effect, placeholder = "例如：照明前方 10 米，持续约 4 小时", max = 500, lines = 2) { effect = it }
            CheckRow("当前已装备 / 随身佩戴", equipped) { equipped = it }
            CheckRow("作为容器（可装入其他物品）", container) { container = it }
            if (container) Field("容器容量（$unit）", capacity, placeholder = "留空表示不限", max = 8, keyboard = KeyboardType.Decimal) { capacity = it }
        }
        if (!ok) return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw CocException("请填写物品名称")
        fun parseOptDouble(raw: String, label: String): Double? {
            val t = raw.trim()
            if (t.isEmpty()) return null
            return t.toDoubleOrNull()?.takeIf { it in 0.0..9999.0 } ?: throw CocException("${label}应为 0–9999 的数字")
        }
        val item = (existing ?: BagItem(id = "", name = trimmed)).copy(
            name = trimmed,
            count = count.coerceIn(1, Backpack.MAX_COUNT),
            kind = kind,
            weight = parseOptDouble(weight, "重量"),
            equipped = equipped,
            container = container,
            capacity = if (container) parseOptDouble(capacity, "容量") else null,
            note = note.trim().ifEmpty { null },
            effect = effect.trim().ifEmpty { null },
        )
        val next = if (existing == null) {
            Backpack.put(list, listOf(item))
        } else {
            list.map { if (it.id == existing.id) item else it }
        }
        saveList(next)
    }

    Panel(
        "随身物品与装备",
        right = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (list.isNotEmpty() || c.weapons.isNotEmpty()) {
                    Btn("AI 补全", icon = Icons.Sparkle, busy = "补全中…") {
                        val enriched = GearCodec.enrichCardGear({ screen.services.chat(Role.Kp, it) }, c)
                        set(enriched)
                        app.say("已补全物品描述/功能与武器属性，请核对后保存")
                    }
                }
                PlainBtn("添加", icon = Icons.Add) { screen.task { openEditor(null) } }
            }
        },
    ) {
        if (list.isEmpty()) {
            Muted("还没有随身物品。点右上角“添加”，或展开下方按文本批量导入。")
        } else {
            for (x in list) {
                val effKind = Backpack.kindOf(c.system, x)
                val w = Backpack.weightOf(c.system, x) * x.count
                val meta = listOf(
                    bagKindLabel(effKind),
                    if (w > 0) "${Backpack.number(w)} $unit" else "",
                    if (x.equipped) "装备中" else "",
                    if (x.container) "容器" else "",
                ).filter { it.isNotEmpty() }.joinToString(" · ")
                Tile {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { screen.task { openEditor(x) } }, Arrangement.spacedBy(2.dp)) {
                            Text(Backpack.format(x), fontWeight = if (x.equipped) FontWeight.SemiBold else FontWeight.Medium)
                            if (meta.isNotEmpty()) Muted(meta)
                        }
                        IconBtn(Icons.Edit, "编辑${x.name}") { screen.task { openEditor(x) } }
                        IconBtn(Icons.Delete, "删除${x.name}") { saveList(list.filterNot { it.id == x.id }) }
                    }
                    x.note?.takeIf { it.isNotBlank() }?.let { Muted("描述：$it") }
                    x.effect?.takeIf { it.isNotBlank() }?.let { Text("功能：$it", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        Field("现金与资产", c.cash, max = 200) { set(c.copy(cash = it)) }
        Fold("按文本批量导入 / 编辑") {
            Field("每行一件", bulkText, hint = "数量写作“绷带×3”。点“应用文本”会保留同名物品已有描述与功能。", max = 20000, lines = 4) { bulkText = it }
            PlainBtn("应用文本") { set(c.withItems(lines(bulkText))) }
        }
    }
}

/** 独立背景故事面板：附带常用要素模板一键插入。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackstoryPanel(
    c: Character,
    set: (Character) -> Unit,
    onAiPolish: (() -> Unit)? = null,
) {
    val chips = remember(c.system) {
        when (c.system) {
            RuleSystem.Coc7 -> listOf("信念", "重要之人", "宝贵之物", "意义非凡之地", "伤口与疤痕", "特质")
            else -> listOf("动机", "弱点", "羁绊", "关键经历", "外貌与气质")
        }
    }
    Panel(
        "背景故事",
        right = onAiPolish?.let { { PlainBtn("AI 润色", Look.Text, icon = Icons.Sparkle, onClick = it) } },
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (label in chips) {
                AssistChip(
                    onClick = {
                        val header = "【$label】"
                        if (header !in c.backstory) {
                            val sep = if (c.backstory.isBlank() || c.backstory.endsWith("\n")) "" else "\n"
                            set(c.copy(backstory = (c.backstory + sep + "$header ").take(20000)))
                        }
                    },
                    label = { Text("+ $label") },
                )
            }
        }
        Field("背景故事", c.backstory, max = 20000, lines = 6, story = true) { set(c.copy(backstory = it)) }
    }
}

/** 独立性格与立场面板（默认折叠，避免主编辑页过长）。 */
@Composable
fun PersonaPanel(c: Character, set: (Character) -> Unit) = Panel {
    val p = c.persona ?: Persona()
    fun put(next: Persona) = set(c.copy(persona = next.takeIf { !it.empty }))
    Fold("性格与立场（可选，给 AI 扮演参考）") {
        Muted("主要给 AI 扮演的同伴用，只有本人和 KP 看得到。")
        Field("在意的事", p.cares, placeholder = "例如：失踪的妹妹", max = Persona.MAX) { put(p.copy(cares = it)) }
        Field("底线", p.line, placeholder = "例如：不伤害病人", max = Persona.MAX) { put(p.copy(line = it)) }
        Field("说话习惯", p.voice, placeholder = "例如：紧张时会讲冷笑话", max = Persona.MAX) { put(p.copy(voice = it)) }
        Field("心事", p.want, placeholder = "例如：想找回父亲的怀表", max = Persona.MAX) { put(p.copy(want = it)) }
    }
}
