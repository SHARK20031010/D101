package com.aicoc.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aicoc.core.Character
import com.aicoc.core.CocException
import com.aicoc.core.RestKind
import com.aicoc.core.RpgChargen
import com.aicoc.core.RpgResource
import com.aicoc.core.RpgRules
import com.aicoc.core.RpgSheet
import com.aicoc.core.RpgSystem
import com.aicoc.core.RuleSystem
import com.aicoc.core.SkillCatalog
import com.aicoc.core.SkillMeta
import com.aicoc.core.Weapon

interface CardEditor {
    val dirty: Boolean

    /** 检查并返回结果，不合要求时抛出 CocException。 */
    fun result(): Character
    /** 把外部改动（如 AI 局部修改）写入编辑区，保留未保存状态。 */
    fun apply(r: Character)
    fun saved(r: Character)
    fun LazyListScope.view()
}

fun cardEditor(app: AppModel, c: Character): CardEditor = if (c.rpg == null) CharacterEditor(app, c) else RpgEditor(app, c)

fun lines(text: String): List<String> = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }

/** D&D、赛博朋克和通用规则的角色卡编辑器：全量分类技能、自定义专精属性绑定与描述、逐条物品卡片。 */
class RpgEditor(private val app: AppModel, character: Character) : CardEditor {
    private val system = character.system
    private val def = RpgSystem.of(system)
    private val dnd = system == RuleSystem.Dnd5e
    private val cp = system == RuleSystem.Cpred
    private val free = system == RuleSystem.Custom
    private var saved by mutableStateOf(character)
    private var c by mutableStateOf(character)
    private var filter by mutableStateOf("")
    private var statName by mutableStateOf("")
    private val expanded = mutableStateMapOf<String, Boolean>()

    private val r: RpgSheet get() = c.rpg!!
    private fun sheet(change: (RpgSheet) -> RpgSheet) {
        c = c.copy(rpg = change(r))
    }

    override val dirty get() = c != saved

    override fun result(): Character {
        val name = c.name.trim().ifEmpty { throw CocException("请填写姓名") }
        if (c.hp > c.derived.hpMax) throw CocException("当前生命不能超过上限")
        return c.copy(name = name).validated()
    }

    override fun apply(r: Character) {
        c = r
    }

    override fun saved(r: Character) {
        c = r
        saved = r
    }

    private fun groupedSkills(): List<Pair<String, List<String>>> {
        val q = filter.trim()
        val all = SkillCatalog.allNames(c).filter { name ->
            q.isEmpty() || q in name || q in SkillCatalog.desc(c, name) || q in SkillCatalog.boundAttr(c, name)
        }
        return all.groupBy { SkillCatalog.category(c, it) }
            .entries
            .sortedByDescending { (_, list) -> list.count { (r.skills[it] ?: 0) > 0 } }
            .map { (cat, list) -> cat to list.sortedWith(compareByDescending<String> { r.skills[it] ?: 0 }.thenBy { it }) }
    }

    private fun isCatExpanded(cat: String, list: List<String>, idx: Int): Boolean {
        if (filter.isNotBlank()) return true
        return expanded[cat] ?: (idx == 0 || list.any { (r.skills[it] ?: 0) > 0 })
    }

    private fun addCustomSkill(name: String, meta: SkillMeta) {
        val nextMeta = c.skillMeta.orEmpty() + (name to meta)
        val cur = r.skills[name] ?: if (free) 0 else 1
        c = c.copy(rpg = r.copy(skills = r.skills + (name to cur)), skillMeta = nextMeta)
        val cat = SkillCatalog.category(c, name)
        expanded[cat] = true
        app.say("已添加“$name”")
    }

    private fun removeCustomSkill(name: String) {
        val nextMeta = (c.skillMeta.orEmpty() - name).ifEmpty { null }
        c = c.copy(rpg = r.copy(skills = r.skills - name), skillMeta = nextMeta)
    }

    override fun LazyListScope.view() {
        item("basics") { Basics() }
        if (free) item("stats") { Pairs("属性", "属性名", r.stats, statName, { statName = it }) { m -> sheet { it.copy(stats = m) } } }
        else item("stats") { Stats() }
        item("state") { State() }
        if (free) item("skills") { CustomSkills() }
        else {
            val groups = groupedSkills()
            val allOpen = groups.isNotEmpty() && groups.mapIndexed { idx, (cat, list) -> isCatExpanded(cat, list, idx) }.all { it }
            item("skill-head") {
                Panel(
                    "技能（全量分类）",
                    right = {
                        PlainBtn(if (allOpen) "全部折叠" else "全部展开", Look.Text) {
                            val target = !allOpen
                            for ((cat, _) in groups) expanded[cat] = target
                        }
                    },
                ) {
                    Field("查找技能 / 描述 / 属性", filter, max = 40) { filter = it }
                    SpecialtyAddPanel(c, ::addCustomSkill)
                }
            }
            groups.forEachIndexed { idx, (cat, list) ->
                val active = list.count { (r.skills[it] ?: 0) > 0 }
                val open = isCatExpanded(cat, list, idx)
                item("cat-$cat") {
                    CategoryBar(cat, list.size, active, open) { expanded[cat] = !open }
                }
                if (open) items(list, { "skill-$cat-$it" }) { Skill(it) }
            }
        }
        item("weapons") {
            when {
                dnd -> WeaponList(c.weapons, Weapon("新武器", "力量", "1D8"), "攻击属性", "技能栏写攻击属性：力量、敏捷或“灵巧”（取较高者）；魔法武器写“力量+1”。伤害只写骰子，属性加值自动加上。") { c = c.copy(weapons = it) }
                cp -> WeaponList(c.weapons, Weapon("新武器", "手枪", "3D6"), "技能", "技能栏写攻击所用的技能，精良武器可写“手枪+1”。") { c = c.copy(weapons = it) }
                else -> WeaponList(c.weapons, Weapon("新武器", "", "1D6"), "技能或属性", "伤害写成骰子，如 1D8+2。") { c = c.copy(weapons = it) }
            }
        }
        item("resources") { Resources() }
        item("features") {
            Panel(if (dnd) "能力、专长与法术" else if (cp) "义体、装备与人脉" else "能力与特性") {
                Field(
                    if (dnd) "能力、专长与法术" else if (cp) "义体、装备与人脉" else "能力与特性",
                    r.features,
                    hint = "AI 主持时会读到这里，写清效果会更准确。",
                    max = 20000,
                    lines = 4,
                    story = true,
                ) { v -> sheet { it.copy(features = v) } }
            }
        }
        item("gear") { GearPanel(app, c) { c = it } }
        item("backstory") { BackstoryPanel(c, { c = it }) { app.open(CardPatchScreen(app, result()) { apply(it) }) } }
        item("persona") { PersonaPanel(c) { c = it } }
    }

    @Composable
    private fun Basics() = Panel("基本信息", right = if (!dnd) null else ({
        Btn("升一级") {
            val (next, note) = RpgChargen.levelUp(c)
            c = next
            app.say(note)
        }
    })) {
        Muted("规则：${RpgSystem.label(system)}")
        FacePick(app, c) { c = c.copy(avatar = it) }
        Field("姓名", c.name, max = 60) { c = c.copy(name = it) }
        Field(def.className, c.occupation, max = 60) { c = c.copy(occupation = it) }
        Field(def.originName, r.origin, max = 60) { v -> sheet { it.copy(origin = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(def.levelName)
            NumBox(def.levelName, r.level, Modifier.width(72.dp), 0..99) { v -> sheet { it.copy(level = v) } }
            Text("年龄")
            NumBox("年龄", c.age, Modifier.width(72.dp), 1..999) { c = c.copy(age = it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("性别", c.gender, Modifier.weight(1f), max = 20) { c = c.copy(gender = it) }
            Field("玩家", c.playerName, Modifier.weight(1f), max = 60) { c = c.copy(playerName = it) }
        }
    }

    @Composable
    private fun Stats() = Panel("属性") {
        Grid(def.stats, 76.dp) { k ->
            val v = r.stats[k] ?: 0
            StatBox(k, if (dnd) RpgRules.signed(RpgRules.mod(v)) else null) { NumBox(k, v, Modifier.fillMaxWidth(), 0..if (dnd) 30 else 20) { n -> sheet { it.copy(stats = it.stats + (k to n)) } } }
        }
        if (dnd) {
            Strong("熟练的豁免")
            Buttons {
                for (k in def.stats) {
                    val on = k in r.saves
                    FilterChip(on, { sheet { it.copy(saves = if (on) it.saves - k else it.saves + k) } }, { Text("${k}豁免") })
                }
            }
        }
    }

    private class Cell(val label: String, val value: Int, val min: Int = 0, val set: (Int) -> Unit)

    @Composable
    private fun State() = Panel("状态") {
        val cells = listOfNotNull(
            Cell("当前生命", c.hp) { c = c.copy(hp = it) },
            Cell("生命上限", c.derived.hpMax, 1) { c = c.copy(hpMax = it) },
            Cell(if (dnd) "护甲等级" else if (cp) "躯干护甲" else "护甲", r.armor) { v -> sheet { it.copy(armor = v) } },
            if (cp) Cell("头部护甲", r.headArmor) { v -> sheet { it.copy(headArmor = v) } } else null,
            if (cp) Cell("当前幸运", c.luck) { c = c.copy(luck = it) } else null,
        )
        Grid(cells, 92.dp) { x -> StatBox(x.label) { NumBox(x.label, x.value, Modifier.fillMaxWidth(), x.min..999) { x.set(it) } } }
        val more = RpgRules.summary(c)
        if (more.isNotEmpty()) Muted(more.joinToString("　"))
    }

    /** 通用规则的属性。 */
    @Composable
    private fun Pairs(title: String, label: String, all: Map<String, Int>, name: String, onName: (String) -> Unit, set: (Map<String, Int>) -> Unit) = Panel(title) {
        if (all.isEmpty()) Muted("还没有$title。")
        for ((k, v) in all) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(k, Modifier.weight(1f))
            NumBox(k, v, Modifier.width(80.dp), -999..999) { set(all + (k to it)) }
            IconBtn(Icons.Delete, "删除$k") { set(all - k) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(label, name, Modifier.weight(1f), max = 40, onChange = onName)
            PlainBtn("添加$title", enabled = name.isNotBlank()) {
                val n = RpgRules.canonical(system, name)
                if (n.isNotEmpty() && n !in all) set(all + (n to 0))
                onName("")
            }
        }
    }

    /** 通用规则的技能：支持绑定属性与描述。 */
    @Composable
    private fun CustomSkills() = Panel("技能与专精") {
        if (r.skills.isEmpty()) Muted("还没有技能。")
        for ((k, v) in r.skills) {
            val attr = SkillCatalog.boundAttr(c, k)
            val desc = SkillCatalog.desc(c, k)
            Tile {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(1.dp)) {
                        Text(if (attr.isEmpty()) k else "$k · $attr", fontWeight = FontWeight.Medium)
                        if (desc.isNotEmpty()) Muted(desc)
                    }
                    NumBox(k, v, Modifier.width(72.dp), -999..999) { n -> sheet { it.copy(skills = it.skills + (k to n)) } }
                    IconBtn(Icons.Delete, "删除$k") { removeCustomSkill(k) }
                }
            }
        }
        SpecialtyAddPanel(c, ::addCustomSkill)
    }

    // ---------- 技能 ----------

    private fun skill(k: String, v: Int) = sheet { it.copy(skills = if (v == 0 && k in def.skills) it.skills - k else it.skills + (k to v)) }

    @Composable
    private fun Skill(k: String) = Tile(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        val stat = SkillCatalog.boundAttr(c, k)
        val desc = SkillCatalog.desc(c, k)
        val v = r.skills[k] ?: 0
        val custom = k !in def.skills
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(1.dp)) {
                Text(if (stat.isEmpty()) k else "$k · $stat", fontWeight = if (v > 0) FontWeight.SemiBold else null)
                if (desc.isNotEmpty()) Muted(desc)
            }
            if (dnd) ChipPick(k, listOf("0" to "未熟练", "1" to "熟练", "2" to "专精"), "${v.coerceIn(0, 2)}") { skill(k, it.toInt()) }
            else NumBox(k, v, Modifier.width(60.dp), 0..20) { skill(k, it) }
            val total = if (stat.isEmpty() && k !in r.skills) "" else RpgRules.resolve(c, k).modifier.let { if (dnd) RpgRules.signed(it) else "$it" }
            Text(total, Modifier.width(34.dp), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
            if (custom) IconBtn(Icons.Delete, "删除$k") { removeCustomSkill(k) }
        }
    }

    // ---------- 资源 ----------

    @Composable
    private fun Resources() = Panel("资源", right = {
        PlainBtn("添加资源", icon = Icons.Add, enabled = r.resources.size < 50) {
            val name = generateSequence(1) { it + 1 }.map { if (it == 1) "新资源" else "新资源 $it" }.first { n -> r.resources.none { it.name == n } }
            sheet { it.copy(resources = it.resources + RpgResource(name, 1, 1, RestKind.Long)) }
        }
    }) {
        if (r.resources.isEmpty()) Muted("没有资源。法术位、法力、人性等都可以记在这里。")
        r.resources.forEachIndexed { i, x ->
            fun edit(n: RpgResource) = sheet { it.copy(resources = it.resources.mapIndexed { j, old -> if (i == j) n else old }) }
            Tile {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Field("名称", x.name, Modifier.weight(1f), max = 40) { edit(x.copy(name = it)) }
                    IconBtn(Icons.Delete, "删除${x.name}") { sheet { it.copy(resources = it.resources.filterIndexed { j, _ -> j != i }) } }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    NumBox("${x.name}当前", x.cur, Modifier.width(68.dp), 0..9999) { edit(x.copy(cur = it)) }
                    Text("/")
                    NumBox("${x.name}上限", x.max, Modifier.width(68.dp), 0..9999) { edit(x.copy(max = it)) }
                    ChipPick("${x.name}恢复方式", listOf(RestKind.None.name to "不自动恢复", RestKind.Short.name to "短休恢复", RestKind.Long.name to "长休恢复"), x.rest.name) { edit(x.copy(rest = RestKind.valueOf(it))) }
                }
            }
        }
    }
}

// ---------- 两种编辑器共用 ----------

@Composable
fun FacePick(app: AppModel, c: Character, onChange: (String?) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Avatar(c, 72.dp)
    Buttons {
        Btn("更换头像") { app.pickFiles(mime = "image/*").firstOrNull()?.let { f -> onChange(io { makeAvatar(f.data) }) } }
        if (c.avatar != null) PlainBtn("移除", Look.Text) { onChange(null) }
    }
}

@Composable
fun WeaponList(all: List<Weapon>, fresh: Weapon, skill: String, hint: String, set: (List<Weapon>) -> Unit) =
    Panel("武器", right = { PlainBtn("添加武器", icon = Icons.Add, enabled = all.size < 30) { set(all + fresh) } }) {
        all.forEachIndexed { i, w ->
            fun edit(n: Weapon) = set(all.mapIndexed { j, x -> if (i == j) n else x })
            Tile {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Field("名称", w.name, Modifier.weight(1f), max = 60) { edit(w.copy(name = it)) }
                    IconBtn(Icons.Delete, "删除${w.name}") { set(all.filterIndexed { j, _ -> j != i }) }
                }
                Field(skill, w.skill, max = 40) { edit(w.copy(skill = it)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("伤害", w.damage, Modifier.weight(1f), max = 60) { edit(w.copy(damage = it)) }
                    Field("射程", w.range, Modifier.weight(1f), max = 30) { edit(w.copy(range = it)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("次数", w.attacks, Modifier.weight(1f), max = 20) { edit(w.copy(attacks = it)) }
                    Field("弹药", w.ammo, Modifier.weight(1f), max = 20) { edit(w.copy(ammo = it)) }
                    Field("故障", w.malfunction, Modifier.weight(1f), max = 10) { edit(w.copy(malfunction = it)) }
                }
                Field("特性 / 描述", w.note.orEmpty(), placeholder = "例如：银质镀层、可消音、魔法+1、破甲", max = 500, lines = 2) { edit(w.copy(note = it.ifEmpty { null })) }
            }
        }
        Muted(hint)
    }
