package com.aicoc.core.engine

import com.aicoc.core.*
import com.aicoc.core.engine.AiLibrary.askJson
import com.aicoc.core.engine.AiLibrary.number
import com.aicoc.core.engine.AiLibrary.numbers
import com.aicoc.core.engine.AiLibrary.strings
import com.aicoc.core.engine.AiLibrary.text
import com.aicoc.core.importer.get
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 角色卡局部修改的硬锁范围，由代码层拦截而非仅依赖提示词。 */
enum class PatchLock(val label: String) {
    Profile("身份与基础"),
    Stats("属性"),
    Skills("技能"),
    Weapons("武器"),
    Items("物品"),
    Backstory("背景与人设"),
}

data class PatchChange(val label: String, val before: String, val after: String)

data class CardPatchResult(
    val updated: Character,
    val changes: List<PatchChange>,
    val warnings: List<String>,
    val summary: String,
)

/** 稀疏补丁方式局部修改已有角色卡，未触碰字段严格保持不变。 */
object CardPatcher {
    private val attrAlias: Map<String, Attr> = buildMap {
        for (a in Attr.entries) {
            put(a.name.lowercase(), a)
            put(Rules.name(a), a)
        }
    }

    private fun compactCard(c: Character): String = buildString {
        appendLine("规则：${RpgSystem.label(c.system)}")
        appendLine("姓名：${c.name}；职业：${c.occupation}；年龄：${c.age}；性别：${c.gender}")
        if (c.residence.isNotEmpty() || c.birthplace.isNotEmpty() || c.era.isNotEmpty()) {
            appendLine("住地：${c.residence}；故乡：${c.birthplace}；时代：${c.era}")
        }
        if (c.rpg == null) {
            appendLine("属性：${Attr.entries.joinToString(" ") { "${it.name}(${Rules.name(it)})=${c.attrs[it]}" }}；幸运=${c.luck}")
            appendLine("当前生命=${c.hp}/${c.derived.hpMax}，魔法=${c.mp}/${c.derived.mpMax}，理智=${c.san}/${c.sanMax}")
            appendLine("技能：${c.skills.entries.joinToString(" ") { "${it.key}=${it.value}" }.ifEmpty { "仅初始值" }}")
        } else {
            val r = c.rpg
            appendLine("出身：${r.origin}；等级：${r.level}；生命：${c.hp}/${c.derived.hpMax}；护甲：${r.armor}${if (c.system == RuleSystem.Cpred) "（头部${r.headArmor}）" else ""}")
            appendLine("属性：${r.stats.entries.joinToString(" ") { "${it.key}=${it.value}" }}")
            appendLine("技能：${r.skills.entries.joinToString(" ") { "${it.key}=${it.value}" }.ifEmpty { "无" }}")
            if (r.resources.isNotEmpty()) appendLine("资源：${r.resources.joinToString("；") { "${it.name}=${it.cur}/${it.max}(${it.rest.name.lowercase()})" }}")
            if (r.features.isNotEmpty()) appendLine("特性与能力：${r.features.take(2000)}")
        }
        if (c.weapons.isNotEmpty()) appendLine("武器：${c.weapons.joinToString("；") { "${it.name}[${it.skill} ${it.damage}${if (it.range.isEmpty()) "" else " ${it.range}"}${it.note?.takeIf { n -> n.isNotBlank() }?.let { n -> "，$n" }.orEmpty()}]" }}")
        val held = c.held
        if (held.isNotEmpty()) appendLine("物品：${held.joinToString("；") { x ->
            val meta = listOfNotNull(
                x.note?.takeIf { it.isNotBlank() }?.let { "描述=$it" },
                x.effect?.takeIf { it.isNotBlank() }?.let { "功能=$it" },
                if (x.equipped) "已装备" else null,
            ).joinToString("，")
            "${Backpack.format(x)}${if (meta.isEmpty()) "" else "[$meta]"}"
        }}")
        if (c.backstory.isNotEmpty()) appendLine("背景：${c.backstory.take(3000)}")
        c.persona?.takeUnless { it.empty }?.let { appendLine("人设：${it.describe()}") }
    }

    private fun trimStrMap(v: JsonElement, key: String): Map<String, String> {
        val o = v.get(key) as? JsonObject ?: return emptyMap()
        return o.entries.mapNotNull { (k, e) ->
            val p = e as? JsonPrimitive ?: return@mapNotNull null
            if (!p.isString) return@mapNotNull null
            k to p.content.trim()
        }.toMap()
    }

    private fun parseWeapons(v: JsonElement, key: String, system: RuleSystem): List<Weapon> = GearCodec.parseWeapons(v, system, key, 30)

    private fun shortText(s: String, max: Int = 80): String = s.replace('\n', ' ').trim().let { if (it.length <= max) it else it.take(max) + "…" }

    /** 解析并应用稀疏补丁。锁定区域会被程序直接忽略并记录告警。 */
    fun applyPatch(orig: Character, v: JsonElement, locks: Set<PatchLock>): CardPatchResult {
        val changes = mutableListOf<PatchChange>()
        val warnings = mutableListOf<String>()
        var c = orig
        val isCoc = orig.rpg == null

        fun warnLocked(lock: PatchLock, what: String) {
            warnings += "已锁定“${lock.label}”，跳过对「$what」的修改"
        }

        // 1. 基础身份字段
        val setObj = v.get("set") as? JsonObject
        if (setObj != null && setObj.isNotEmpty()) {
            val strSet = trimStrMap(v, "set")
            fun strField(key: String, label: String, max: Int, lock: PatchLock, cur: String, put: (String) -> Unit) {
                val raw = strSet[key] ?: return
                val next = raw.take(max)
                if (next == cur) return
                if (lock in locks) { warnLocked(lock, label); return }
                put(next)
                changes += PatchChange(label, shortText(cur.ifEmpty { "（空）" }), shortText(next.ifEmpty { "（空）" }))
            }
            strField("name", "姓名", 60, PatchLock.Profile, c.name) { if (it.isNotEmpty()) c = c.copy(name = it) else warnings += "姓名不能为空，已保留原值" }
            strField("occupation", "职业", 60, PatchLock.Profile, c.occupation) { c = c.copy(occupation = it) }
            strField("gender", "性别", 20, PatchLock.Profile, c.gender) { c = c.copy(gender = it) }
            strField("residence", "住地", 100, PatchLock.Profile, c.residence) { c = c.copy(residence = it) }
            strField("birthplace", "故乡", 100, PatchLock.Profile, c.birthplace) { c = c.copy(birthplace = it) }
            strField("era", "时代", 30, PatchLock.Profile, c.era) { c = c.copy(era = it) }
            strField("cash", "现金与资产", 200, PatchLock.Items, c.cash) { c = c.copy(cash = it) }
            strField("backstory", "背景", 20000, PatchLock.Backstory, c.backstory) { c = c.copy(backstory = it) }

            setObj["age"]?.let { ageEl ->
                val age = number(ageEl, "age")?.coerceIn(1, 999)
                if (age != null && age != c.age) {
                    if (PatchLock.Profile in locks) warnLocked(PatchLock.Profile, "年龄")
                    else {
                        changes += PatchChange("年龄", c.age.toString(), age.toString())
                        c = c.copy(age = age)
                    }
                }
            }
            if (isCoc) {
                setObj["luck"]?.let { el ->
                    val luck = number(el, "luck")?.coerceIn(0, 999)
                    if (luck != null && luck != c.luck) {
                        if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "幸运")
                        else {
                            changes += PatchChange("幸运", c.luck.toString(), luck.toString())
                            c = c.copy(luck = luck)
                        }
                    }
                }
            } else {
                var r = c.rpg!!
                strField("origin", "出身", 60, PatchLock.Profile, r.origin) { r = r.copy(origin = it) }
                strField("features", "特性与能力", 20000, PatchLock.Backstory, r.features) { r = r.copy(features = it) }
                setObj["level"]?.let { el ->
                    val lv = number(el, "level")?.coerceIn(0, 99)
                    if (lv != null && lv != r.level) {
                        if (PatchLock.Profile in locks) warnLocked(PatchLock.Profile, "等级")
                        else {
                            changes += PatchChange("等级", r.level.toString(), lv.toString())
                            r = r.copy(level = lv)
                        }
                    }
                }
                setObj["armor"]?.let { el ->
                    val ar = number(el, "armor")?.coerceIn(0, 999)
                    if (ar != null && ar != r.armor) {
                        if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "护甲")
                        else {
                            changes += PatchChange("护甲", r.armor.toString(), ar.toString())
                            r = r.copy(armor = ar)
                        }
                    }
                }
                setObj["headArmor"]?.let { el ->
                    val ar = number(el, "headArmor")?.coerceIn(0, 999)
                    if (c.system == RuleSystem.Cpred && ar != null && ar != r.headArmor) {
                        if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "头部护甲")
                        else {
                            changes += PatchChange("头部护甲", r.headArmor.toString(), ar.toString())
                            r = r.copy(headArmor = ar)
                        }
                    }
                }
                setObj["hpMax"]?.let { el ->
                    val hp = number(el, "hpMax")?.coerceIn(1, 999)
                    if (hp != null && hp != (c.hpMax ?: c.derived.hpMax)) {
                        if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "生命上限")
                        else {
                            changes += PatchChange("生命上限", (c.hpMax ?: c.derived.hpMax).toString(), hp.toString())
                            c = c.copy(hpMax = hp, hp = minOf(c.hp, hp))
                        }
                    }
                }
                c = c.copy(rpg = r)
            }
        }

        // 人设（Persona）
        val personaObj = v.get("persona") as? JsonObject
        if (personaObj != null && personaObj.isNotEmpty()) {
            val cur = c.persona ?: Persona()
            val pm = trimStrMap(v, "persona")
            val next = cur.copy(
                cares = pm["cares"]?.take(Persona.MAX) ?: cur.cares,
                line = pm["line"]?.take(Persona.MAX) ?: cur.line,
                voice = pm["voice"]?.take(Persona.MAX) ?: cur.voice,
                want = pm["want"]?.take(Persona.MAX) ?: cur.want,
            )
            if (next != cur) {
                if (PatchLock.Backstory in locks) warnLocked(PatchLock.Backstory, "人设")
                else {
                    c = c.copy(persona = next.takeUnless { it.empty })
                    changes += PatchChange("人设", shortText(cur.describe().ifEmpty { "（空）" }), shortText(next.describe().ifEmpty { "（空）" }))
                }
            }
        }

        // 2. 属性
        val statUpdates = numbers(v, "attrs_set") + numbers(v, "stats_set")
        if (statUpdates.isNotEmpty()) {
            if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, statUpdates.joinToString("、") { it.first })
            else if (isCoc) {
                var a = c.attrs
                for ((k, rawVal) in statUpdates) {
                    val attr = attrAlias[k.trim().lowercase()] ?: attrAlias[k.trim()]
                    if (attr == null) { warnings += "未识别的 CoC 属性「$k」，已跳过"; continue }
                    val nv = rawVal.coerceIn(0, 999)
                    if (nv != a[attr]) {
                        changes += PatchChange("属性·${Rules.name(attr)}", a[attr].toString(), nv.toString())
                        a = a.with(attr, nv)
                    }
                }
                c = c.copy(attrs = a)
            } else {
                val r = c.rpg!!
                val next = LinkedHashMap(r.stats)
                for ((k, rawVal) in statUpdates) {
                    val key = if (c.system == RuleSystem.Custom) k.trim().take(60) else RpgRules.canonical(c.system, k.trim())
                    if (key.isEmpty()) continue
                    if (c.system != RuleSystem.Custom && key !in next) { warnings += "未识别的属性「$k」，已跳过"; continue }
                    val nv = rawVal.coerceIn(0, 999)
                    val old = next[key]
                    if (old != nv) {
                        next[key] = nv
                        changes += PatchChange("属性·$key", old?.toString() ?: "（新增）", nv.toString())
                    }
                }
                c = c.copy(rpg = r.copy(stats = next))
            }
        }

        // 3. 技能
        val skillSet = numbers(v, "skills_set")
        val skillRm = strings(v, "skills_remove", 100)
        if (skillSet.isNotEmpty() || skillRm.isNotEmpty()) {
            if (PatchLock.Skills in locks) warnLocked(PatchLock.Skills, (skillSet.map { it.first } + skillRm).joinToString("、"))
            else if (isCoc) {
                val next = LinkedHashMap(c.skills)
                for ((k, rawVal) in skillSet) {
                    val key = Skills.normalize(k).take(60)
                    if (key.isEmpty()) continue
                    val nv = rawVal.coerceIn(0, 999)
                    val old = next[key] ?: Skills.base(key, c.attrs)
                    if (nv > 99) warnings += "技能「$key」设为 $nv，已超过 CoC7 常规上限 99"
                    if (old != nv) {
                        next[key] = nv
                        changes += PatchChange("技能·$key", old.toString(), nv.toString())
                    }
                }
                for (k in skillRm) {
                    val key = Skills.normalize(k)
                    if (key in next) {
                        val old = next.remove(key)!!
                        changes += PatchChange("技能·$key", old.toString(), "已移除（回到初始值）")
                    }
                }
                if (next.size > 300) { warnings += "技能数量超过 300 项，已截断"; }
                c = c.copy(skills = next.entries.take(300).associate { it.key to it.value })
            } else {
                val r = c.rpg!!
                val next = LinkedHashMap(r.skills)
                for ((k, rawVal) in skillSet) {
                    val key = if (c.system == RuleSystem.Custom) k.trim().take(60) else RpgRules.canonical(c.system, k.trim()).take(60)
                    if (key.isEmpty()) continue
                    val nv = rawVal.coerceIn(0, if (c.system == RuleSystem.Dnd5e) 2 else 999)
                    val old = next[key]
                    if (old != nv) {
                        next[key] = nv
                        changes += PatchChange("技能·$key", old?.toString() ?: "（新增）", nv.toString())
                    }
                }
                for (k in skillRm) {
                    val key = if (c.system == RuleSystem.Custom) k.trim() else RpgRules.canonical(c.system, k.trim())
                    if (key in next) {
                        val old = next.remove(key)!!
                        changes += PatchChange("技能·$key", old.toString(), "已移除")
                    }
                }
                c = c.copy(rpg = r.copy(skills = next.entries.take(300).associate { it.key to it.value }))
            }
        }

        // 4. 武器
        val wAdd = parseWeapons(v, "weapons_add", c.system)
        val wRm = strings(v, "weapons_remove", 30).toSet()
        if (wAdd.isNotEmpty() || wRm.isNotEmpty()) {
            if (PatchLock.Weapons in locks) warnLocked(PatchLock.Weapons, (wAdd.map { it.name } + wRm).joinToString("、"))
            else {
                val next = c.weapons.toMutableList()
                for (rm in wRm) {
                    val hit = next.filter { it.name == rm }
                    if (hit.isNotEmpty()) {
                        next.removeAll(hit)
                        changes += PatchChange("删除武器", rm, "已移除")
                    }
                }
                for (w in wAdd) {
                    val idx = next.indexOfFirst { it.name == w.name }
                    if (idx >= 0) {
                        changes += PatchChange("更新武器·${w.name}", "${next[idx].skill} ${next[idx].damage}", "${w.skill} ${w.damage}")
                        next[idx] = w
                    } else if (next.size < 30) {
                        next += w
                        changes += PatchChange("新增武器", "（无）", "${w.name}[${w.skill} ${w.damage}]")
                    } else warnings += "武器数量已达上限 30，跳过「${w.name}」"
                }
                c = c.copy(weapons = next)
            }
        }

        // 5. 物品（兼容 items_add/items_remove 与结构化 bag_add/bag_update/bag_remove）
        val iAdd = strings(v, "items_add", 50)
        val iRm = strings(v, "items_remove", 50)
        val bAdd = GearCodec.parseBagItems(v, "bag_add", c.system, 50)
        val bUpd = GearCodec.parseBagItems(v, "bag_update", c.system, 50)
        val bRm = strings(v, "bag_remove", 50)
        if (iAdd.isNotEmpty() || iRm.isNotEmpty() || bAdd.isNotEmpty() || bUpd.isNotEmpty() || bRm.isNotEmpty()) {
            if (PatchLock.Items in locks) warnLocked(PatchLock.Items, (iAdd + iRm + bAdd.map { it.name } + bUpd.map { it.name } + bRm).joinToString("、"))
            else {
                val next = c.held.toMutableList()
                for (rm in iRm + bRm) {
                    val idx = next.indexOfFirst { it.id == rm || it.name == rm || Backpack.format(it) == rm }
                    if (idx >= 0) {
                        val old = next.removeAt(idx)
                        changes += PatchChange("删除物品", Backpack.format(old), "已移除")
                    }
                }
                for (add in iAdd) {
                    if (next.none { it.name == add || Backpack.format(it) == add } && next.size < Backpack.MAX_ENTRIES) {
                        val (nm, cnt) = Backpack.parse(add)
                        val known = Backpack.known(c.system, nm)
                        next += BagItem(id = nm, name = nm, count = cnt ?: 1, kind = known?.kind ?: BagKind.Other, weight = known?.weight)
                        changes += PatchChange("新增物品", "（无）", add)
                    }
                }
                if (bAdd.isNotEmpty()) {
                    val beforeNames = next.map { Backpack.format(it) }.toSet()
                    val merged = GearCodec.mergeBag(next, bAdd)
                    next.clear()
                    next.addAll(merged)
                    for (x in bAdd) {
                        val fmt = Backpack.format(x)
                        if (fmt !in beforeNames) changes += PatchChange("新增物品", "（无）", "$fmt${x.effect?.let { "［$it］" }.orEmpty()}")
                    }
                }
                val bUpdArr = (v.get("bag_update") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                for (u in bUpd) {
                    val rawEl = bUpdArr.find { text(it, "name", 200) == u.name }
                    val idx = next.indexOfFirst { it.name == u.name }
                    if (idx >= 0) {
                        val old = next[idx]
                        val updated = old.copy(
                            count = if (rawEl != null && rawEl.containsKey("count")) u.count else old.count,
                            kind = if (u.kind != BagKind.Other) u.kind else old.kind,
                            weight = if (rawEl != null && rawEl.containsKey("weight")) u.weight else old.weight,
                            note = u.note ?: old.note,
                            effect = u.effect ?: old.effect,
                            equipped = if (rawEl != null && rawEl.containsKey("equipped")) u.equipped else old.equipped,
                            container = if (rawEl != null && (rawEl.containsKey("container") || rawEl.containsKey("is_container"))) u.container else old.container,
                            capacity = if (rawEl != null && rawEl.containsKey("capacity")) u.capacity else old.capacity,
                        )
                        if (updated != old) {
                            next[idx] = updated
                            changes += PatchChange("更新物品·${u.name}", old.effect ?: old.note ?: "基础", updated.effect ?: updated.note ?: "已更新")
                        }
                    }
                }
                c = c.setBag(next)
            }
        }

        // 6. RPG 资源
        if (!isCoc) {
            val resArray = (v.get("resources_set") as? JsonArray)
            val parsedRes = if (resArray != null) {
                RpgLibrary.resources(buildJsonObject { put("resources", resArray) })
            } else emptyList()
            val resRm = strings(v, "resources_remove", 50).toSet()
            if (parsedRes.isNotEmpty() || resRm.isNotEmpty()) {
                if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, (parsedRes.map { it.name } + resRm).joinToString("、"))
                else {
                    val r = c.rpg!!
                    val next = r.resources.toMutableList()
                    for (rm in resRm) if (next.removeAll { it.name == rm }) changes += PatchChange("删除资源", rm, "已移除")
                    for (x in parsedRes) {
                        val idx = next.indexOfFirst { it.name == x.name }
                        if (idx >= 0) {
                            changes += PatchChange("更新资源·${x.name}", "${next[idx].max}", "${x.max}")
                            next[idx] = x
                        } else if (next.size < 50) {
                            next += x
                            changes += PatchChange("新增资源", "（无）", "${x.name} ${x.max}")
                        }
                    }
                    c = c.copy(rpg = r.copy(resources = next))
                }
            }
        }

        val summary = text(v, "summary", 300).ifEmpty {
            if (changes.isEmpty()) "未产生实际变更" else "共修改 ${changes.size} 项"
        }
        return CardPatchResult(c.validated(), changes, warnings, summary)
    }

    /** 调用 LLM 生成稀疏补丁并硬锁校验。 */
    suspend fun patch(ask: Ask, card: Character, instruction: String, locks: Set<PatchLock> = emptySet()): CardPatchResult {
        val req = instruction.trim()
        if (req.isEmpty()) throw CocException("请先填写修改要求")
        val lockNote = if (locks.isEmpty()) "" else "\n已锁定（不要输出这些方面的改动）：${locks.joinToString("、") { it.label }}"
        val skillRule = when (card.system) {
            RuleSystem.Coc7 -> "skills_set 填最终成功率（整数）；attrs_set 可用 STR/CON/SIZ/DEX/APP/INT/POW/EDU。"
            RuleSystem.Dnd5e -> "skills_set 填 1（熟练）或 2（专精）；stats_set 用标准属性名。"
            RuleSystem.Cpred -> "skills_set 填技能等级（不含属性）；stats_set 用标准属性名。"
            RuleSystem.Custom -> "skills_set 与 stats_set 按卡上现有命名填写整数。"
        }
        val prompt = buildString {
            appendLine("<当前角色卡>")
            appendLine(compactCard(card).trim())
            appendLine("</当前角色卡>")
            appendLine()
            appendLine("修改要求：$req$lockNote")
            appendLine()
            appendLine("只输出确实要修改的字段（未改字段一律省略，不要重写整张卡）。可用字段：")
            appendLine("""{"set":{"name":"","occupation":"","age":25,"gender":"","residence":"","birthplace":"","era":"","cash":"","backstory":"","origin":"","level":1,"armor":0,"headArmor":0,"hpMax":10,"luck":50,"features":""},"persona":{"cares":"","line":"","voice":"","want":""},"attrs_set":{},"stats_set":{},"skills_set":{},"skills_remove":[],"weapons_add":[{"name":"","skill":"","damage":"","range":"","attacks":"1","ammo":"","malfunction":"","note":""}],"weapons_remove":[],"items_add":[],"items_remove":[],"bag_add":[{"name":"","count":1,"kind":"tool","weight":0.5,"equipped":false,"note":"","effect":""}],"bag_update":[{"name":"","kind":"tool","weight":0.5,"note":"","effect":"","equipped":false}],"bag_remove":[],"resources_set":[{"name":"","max":1,"rest":"long"}],"resources_remove":[],"summary":"一句话说明改了什么"}""")
            appendLine(skillRule)
        }
        return askJson(
            ask,
            "你是跑团角色卡编辑助手，只按玩家要求对已有角色卡做局部稀疏修改。未要求修改的字段绝不要输出，绝不要改变无关数值。",
            prompt,
        ) { v -> applyPatch(card, v, locks) }
    }
}
