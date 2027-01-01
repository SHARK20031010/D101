package com.aicoc.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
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
import com.aicoc.core.Attr
import com.aicoc.core.Character
import com.aicoc.core.CocException
import com.aicoc.core.Rules
import com.aicoc.core.SkillCatalog
import com.aicoc.core.SkillMeta
import com.aicoc.core.Skills
import com.aicoc.core.Weapon
import java.text.Collator
import java.util.Locale

/** CoC7 角色卡编辑器：全量分类技能、专精下拉与属性绑定、逐条物品卡片与独立背景面板。 */
class CharacterEditor(private val app: AppModel, character: Character) : CardEditor {
    private val catOrder = listOf("调查", "社交", "知识与学术", "战斗", "运动与潜行", "维修与技术", "技艺与生存", "神秘与心理", "自定义", "其他")
    private val collator = Collator.getInstance(Locale.CHINA)
    private var saved by mutableStateOf(character)
    private var c by mutableStateOf(character)
    private var filter by mutableStateOf("")
    private val expanded = mutableStateMapOf<String, Boolean>()

    override val dirty: Boolean get() = c != saved

    override fun result(): Character {
        val name = c.name.trim().ifEmpty { throw CocException("请填写姓名") }
        return c.copy(name = name).validated()
    }

    override fun apply(r: Character) {
        c = r
    }

    override fun saved(r: Character) {
        c = r
        saved = r
    }

    private fun isCustomSkill(name: String): Boolean = name !in Skills.all && name !in com.aicoc.core.GameData.rules.specialBase

    private fun groupedSkills(): List<Pair<String, List<String>>> {
        val q = filter.trim()
        val all = SkillCatalog.allNames(c).filter { name ->
            q.isEmpty() || q in name || q in SkillCatalog.desc(c, name) || q in SkillCatalog.boundAttr(c, name)
        }
        return all.groupBy { SkillCatalog.category(c, it) }
            .entries
            .sortedBy { (cat, _) -> catOrder.indexOf(cat).let { if (it < 0) 99 else it } }
            .map { (cat, list) -> cat to list.sortedWith(collator) }
    }

    private fun isCatExpanded(cat: String, list: List<String>): Boolean {
        if (filter.isNotBlank()) return true
        return expanded[cat] ?: (cat == "调查" || list.any { it in c.skills })
    }

    override fun LazyListScope.view() {
        val groups = groupedSkills()
        val allOpen = groups.isNotEmpty() && groups.all { (cat, list) -> isCatExpanded(cat, list) }

        item("basics") { Basics() }
        item("attrs") { Attributes() }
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
                SpecialtyAddPanel(c) { n, meta ->
                    val nextMeta = c.skillMeta.orEmpty() + (n to meta)
                    val baseVal = meta.base ?: Skills.base(n, c.attrs)
                    val nextSkills = if (n in c.skills) c.skills else c.skills + (n to baseVal)
                    c = c.copy(skills = nextSkills, skillMeta = nextMeta)
                    val cat = SkillCatalog.category(c, n)
                    expanded[cat] = true
                    app.say("已添加专精“$n”")
                }
            }
        }
        for ((cat, list) in groups) {
            val active = list.count { it in c.skills }
            val open = isCatExpanded(cat, list)
            item("cat-$cat") {
                CategoryBar(cat, list.size, active, open) { expanded[cat] = !open }
            }
            if (open) {
                items(list.chunked(2), { "skill-$cat-${it[0]}" }) { pair ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                        if (windowWidth() < 600) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (n in pair) Skill(n, Modifier)
                        } else {
                            for (n in pair) Skill(n, Modifier.weight(1f))
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        item("weapons") {
            WeaponList(c.weapons, Weapon("新武器", damage = "1D3+DB"), "技能", "徒手格斗按 1D3+DB 计算。点开武器可填写攻击次数、弹药、故障值与特性。") {
                c = c.copy(weapons = it)
            }
        }
        item("gear") { GearPanel(app, c) { c = it } }
        item("backstory") { BackstoryPanel(c, { c = it }) { app.open(CardPatchScreen(app, result()) { apply(it) }) } }
        item("persona") { PersonaPanel(c) { c = it } }
    }

    @Composable
    private fun Basics() = Panel("基本信息") {
        FacePick(app, c) { c = c.copy(avatar = it) }
        Field("姓名", c.name, max = 60) { c = c.copy(name = it) }
        Field("职业", c.occupation, max = 60) { c = c.copy(occupation = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("年龄")
            NumBox("年龄", c.age, Modifier.width(80.dp), 1..999) { c = c.copy(age = it) }
            Field("性别", c.gender, Modifier.weight(1f), max = 20) { c = c.copy(gender = it) }
        }
        Fold("更多信息") {
            Field("住地", c.residence, max = 100) { c = c.copy(residence = it) }
            Field("故乡", c.birthplace, max = 100) { c = c.copy(birthplace = it) }
            Field("时代", c.era, max = 30) { c = c.copy(era = it) }
            Field("玩家", c.playerName, max = 60) { c = c.copy(playerName = it) }
        }
    }

    private class Cell(val label: String, val value: Int, val foot: String, val set: (Int) -> Unit)

    @Composable
    private fun Cells(cells: List<Cell>) = Grid(cells, 76.dp) { x -> StatBox(x.label, x.foot) { NumBox(x.label, x.value, Modifier.fillMaxWidth()) { x.set(it) } } }

    @Composable
    private fun Attributes() = Panel("属性") {
        val d = c.derived
        Cells(Attr.entries.map { a -> Cell(Rules.name(a), c.attrs[a], halfFifth(c.attrs[a])) { c = c.copy(attrs = c.attrs.with(a, it)) } } + Cell("幸运", c.luck, halfFifth(c.luck)) { c = c.copy(luck = it) })
        Strong("当前状态")
        Cells(
            listOf(
                Cell("生命", c.hp, "上限 ${d.hpMax}") { c = c.copy(hp = it) },
                Cell("理智", c.san, "上限 ${c.sanMax}") { c = c.copy(san = it) },
                Cell("魔法", c.mp, "上限 ${d.mpMax}") { c = c.copy(mp = it) },
            ),
        )
        Muted("移动 ${d.mov}　体格 ${d.build}　伤害加值 ${d.db}")
    }

    private fun skill(name: String) = c.skills[name] ?: c.skillBase(name)

    private fun setSkill(name: String, value: Int) {
        if (skill(name) == value) return
        c = c.copy(skills = if (value == c.skillBase(name) && name in Skills.all) c.skills - name else c.skills + (name to value))
    }

    private fun removeCustomSkill(name: String) {
        val nextMeta = (c.skillMeta.orEmpty() - name).ifEmpty { null }
        c = c.copy(skills = c.skills - name, skillMeta = nextMeta)
    }

    @Composable
    private fun Skill(name: String, modifier: Modifier) = Tile(modifier, MaterialTheme.colorScheme.surfaceContainerLow) {
        val attrCode = SkillCatalog.boundAttr(c, name)
        val attrLabel = Attr.entries.find { it.name == attrCode }?.let { Rules.name(it) } ?: attrCode
        val desc = SkillCatalog.desc(c, name)
        val custom = isCustomSkill(name)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(1.dp)) {
                Text(
                    if (attrLabel.isEmpty()) name else "$name · $attrLabel",
                    fontWeight = if (name in c.skills) FontWeight.SemiBold else null,
                )
                if (desc.isNotEmpty()) Muted(desc)
            }
            NumBox(name, skill(name), Modifier.width(62.dp)) { setSkill(name, it) }
            Muted(halfFifth(skill(name)), Modifier.width(48.dp), TextAlign.End)
            if (custom) IconBtn(Icons.Delete, "删除$name") { removeCustomSkill(name) }
        }
    }
}
