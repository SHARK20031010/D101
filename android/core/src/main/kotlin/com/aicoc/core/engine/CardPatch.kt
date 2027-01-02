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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** 角色卡局部修改的硬锁范围，由代码层拦截而非仅依赖提示词。 */
enum class PatchLock(val label: String) {
    Profile("身份与基础"),
    Stats("属性与状态"),
    Skills("技能与专精"),
    Weapons("武器"),
    Items("物品"),
    Features("能力与法术"),
    Backstory("背景与人设"),
}

data class PatchChange(val label: String, val before: String, val after: String)

data class CardPatchResult(
    val updated: Character,
    val changes: List<PatchChange>,
    val warnings: List<String>,
    val summary: String,
)

/** 稀疏补丁方式局部修改已有角色卡，支持除系统/图片字段外的全部业务字段。 */
object CardPatcher {
    private val attrAlias: Map<String, Attr> = buildMap {
        for (a in Attr.entries) {
            put(a.name.lowercase(), a)
            put(Rules.name(a), a)
        }
    }

    private fun optDouble(el: JsonElement?): Double? = (el as? JsonPrimitive)?.let { p ->
        val raw = p.content.trim()
        if (raw.isEmpty()) null else (if (p.isString) raw.toDoubleOrNull() else p.doubleOrNull)
    }

    private fun optBool(el: JsonElement?): Boolean? = (el as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun optInt(el: JsonElement?): Int? = when (el) {
        is JsonPrimitive -> el.content.trim().toIntOrNull()
        else -> null
    }

    private fun parseRest(raw: String): RestKind = when (raw.trim().lowercase()) {
        "short", "短休", "短" -> RestKind.Short
        "long", "长休", "长" -> RestKind.Long
        else -> RestKind.None
    }

    private fun compactCard(c: Character): String = buildString {
        appendLine("规则：${RpgSystem.label(c.system)}")
        appendLine("姓名：${c.name}${if (c.playerName.isEmpty()) "" else "；玩家：${c.playerName}"}；职业：${c.occupation}；年龄：${c.age}；性别：${c.gender}")
        if (c.residence.isNotEmpty() || c.birthplace.isNotEmpty() || c.era.isNotEmpty()) {
            appendLine("住地：${c.residence}；故乡：${c.birthplace}；时代：${c.era}")
        }
        if (c.cash.isNotEmpty() || c.carryMax != null) {
            appendLine("现金与资产：${c.cash.ifEmpty { "（空）" }}；负重上限：${c.carryMax?.let { Backpack.number(it) } ?: "按规则默认"}")
        }
        if (c.rpg == null) {
            appendLine("属性：${Attr.entries.joinToString(" ") { "${it.name}(${Rules.name(it)})=${c.attrs[it]}" }}；幸运=${c.luck}")
            appendLine("生命=${c.hp}/${c.derived.hpMax}${c.hpMax?.let { "（自定义上限$it）" }.orEmpty()}，魔法=${c.mp}/${c.derived.mpMax}${c.mpMax?.let { "（自定义上限$it）" }.orEmpty()}，理智=${c.san}/${c.sanMax}")
            appendLine("技能：${c.skills.entries.joinToString(" ") { "${it.key}=${it.value}" }.ifEmpty { "仅初始值" }}")
        } else {
            val r = c.rpg
            appendLine("出身：${r.origin}；等级：${r.level}；生命：${c.hp}/${c.derived.hpMax}${c.hpMax?.let { "（自定义上限$it）" }.orEmpty()}；护甲：${r.armor}${if (c.system == RuleSystem.Cpred) "（头部${r.headArmor}）；幸运：${c.luck}" else ""}")
            appendLine("属性：${r.stats.entries.joinToString(" ") { "${it.key}=${it.value}" }}")
            if (r.saves.isNotEmpty()) appendLine("熟练豁免：${r.saves.joinToString("、")}")
            appendLine("技能：${r.skills.entries.joinToString(" ") { "${it.key}=${it.value}" }.ifEmpty { "无" }}")
            if (r.resources.isNotEmpty()) appendLine("资源：${r.resources.joinToString("；") { "${it.name}=${it.cur}/${it.max}(${it.rest.name.lowercase()})" }}")
            if (r.features.isNotEmpty()) appendLine("特性与能力：${r.features.take(20000)}")
        }
        c.skillMeta?.takeIf { it.isNotEmpty() }?.let { sm ->
            appendLine("专精说明：${sm.entries.joinToString("；") { (k, m) ->
                val parts = listOfNotNull(
                    m.attr.takeIf { it.isNotEmpty() }?.let { "绑定=$it" },
                    m.base?.let { "初始=$it" },
                    m.note.takeIf { it.isNotEmpty() }?.let { "描述=$it" },
                )
                "$k[${parts.joinToString("，")}]"
            }}")
        }
        if (c.weapons.isNotEmpty()) appendLine("武器：${c.weapons.joinToString("；") { w ->
            val extra = listOfNotNull(
                w.range.takeIf { it.isNotEmpty() }?.let { "射程=$it" },
                w.attacks.takeIf { it.isNotEmpty() }?.let { "攻次=$it" },
                w.ammo.takeIf { it.isNotEmpty() }?.let { "弹药=$it" },
                w.malfunction.takeIf { it.isNotEmpty() }?.let { "故障=$it" },
                w.note?.takeIf { it.isNotBlank() }?.let { "特性=$it" },
            )
            "${w.name}[${w.skill} ${w.damage}${if (extra.isEmpty()) "" else "，" + extra.joinToString("，")}]"
        }}")
        val held = c.held
        if (held.isNotEmpty()) {
            val byId = held.associateBy { it.id }
            appendLine("物品：${held.joinToString("；") { x ->
                val meta = listOfNotNull(
                    "类型=${x.kind.name.lowercase()}",
                    x.weight?.let { "重=${Backpack.number(it)}" },
                    if (x.equipped) "已装备" else null,
                    if (x.container) "容器${x.capacity?.let { "(容${Backpack.number(it)})" }.orEmpty()}" else null,
                    x.inside?.let { pid -> "位于=${byId[pid]?.name ?: pid}" },
                    x.note?.takeIf { it.isNotBlank() }?.let { "描述=$it" },
                    x.effect?.takeIf { it.isNotBlank() }?.let { "功能=$it" },
                ).joinToString("，")
                "${Backpack.format(x)}[$meta]"
            }}")
        }
        if (c.backstory.isNotEmpty()) appendLine("背景：${c.backstory.take(20000)}")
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

    private fun shortText(s: String, max: Int = 80): String = s.replace('\n', ' ').trim().let { if (it.length <= max) it else it.take(max) + "…" }

    private fun weaponSummary(w: Weapon): String = listOfNotNull(
        "${w.skill} ${w.damage}".trim(),
        w.range.takeIf { it.isNotEmpty() },
        w.ammo.takeIf { it.isNotEmpty() }?.let { "弹药$it" },
        w.malfunction.takeIf { it.isNotEmpty() }?.let { "故障$it" },
        w.note?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    private fun mergeWeaponObj(old: Weapon, obj: JsonObject, system: RuleSystem): Weapon {
        val newName = if (obj.containsKey("rename") || obj.containsKey("new_name")) {
            text(obj, "rename", 60).ifEmpty { text(obj, "new_name", 60) }.ifEmpty { old.name }
        } else if (obj.containsKey("old_name") && obj.containsKey("name")) {
            text(obj, "name", 60).ifEmpty { old.name }
        } else old.name
        val skill = if (obj.containsKey("skill")) {
            val raw = text(obj, "skill", 40)
            if (raw.isEmpty()) old.skill else GearCodec.normalizeWeaponSkill(system, raw)
        } else old.skill
        val damage = if (obj.containsKey("damage")) text(obj, "damage", 60) else old.damage
        val range = if (obj.containsKey("range")) text(obj, "range", 30) else old.range
        val attacks = if (obj.containsKey("attacks")) text(obj, "attacks", 20).ifEmpty { "1" } else old.attacks
        val ammo = if (obj.containsKey("ammo")) text(obj, "ammo", 20) else old.ammo
        val malfunction = if (obj.containsKey("malfunction")) text(obj, "malfunction", 10) else old.malfunction
        val note = if (obj.containsKey("note")) {
            val el = obj["note"]
            if (el is JsonNull) null else text(obj, "note", 500).ifEmpty { null }
        } else old.note
        return Weapon(newName, skill, damage, range, attacks, ammo, malfunction, note)
    }

    private fun resolveContainerId(list: List<BagItem>, ref: String): String? {
        if (ref.isEmpty()) return null
        return list.firstOrNull { it.container && (it.id == ref || it.name == ref) }?.id
    }

    /** 解析并应用稀疏补丁。锁定区域会被程序直接忽略并记录告警。 */
    fun applyPatch(orig: Character, v: JsonElement, locks: Set<PatchLock>): CardPatchResult {
        val changes = mutableListOf<PatchChange>()
        val warnings = mutableListOf<String>()
        var c = orig
        val isCoc = orig.rpg == null

        fun warnLocked(lock: PatchLock, what: String) {
            warnings += "已锁定“${lock.label}”，跳过对「$what」的修改"
        }

        // 1. 基础身份与数值状态字段
        val setObj = v.get("set") as? JsonObject
        if (setObj != null && setObj.isNotEmpty()) {
            val strSet = trimStrMap(v, "set")
            fun strField(key: String, label: String, max: Int, lock: PatchLock, cur: String, put: (String) -> Unit) {
                if (!setObj.containsKey(key)) return
                val raw = if (setObj[key] is JsonNull) "" else strSet[key] ?: return
                val next = raw.take(max)
                if (next == cur) return
                if (lock in locks) { warnLocked(lock, label); return }
                put(next)
                changes += PatchChange(label, shortText(cur.ifEmpty { "（空）" }), shortText(next.ifEmpty { "（空）" }))
            }
            strField("name", "姓名", 60, PatchLock.Profile, c.name) { if (it.isNotEmpty()) c = c.copy(name = it) else warnings += "姓名不能为空，已保留原值" }
            strField("playerName", "玩家名", 60, PatchLock.Profile, c.playerName) { c = c.copy(playerName = it) }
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
            if (setObj.containsKey("carryMax")) {
                val el = setObj["carryMax"]
                val next = if (el is JsonNull) null else optDouble(el)?.let { if (it <= 0.0) null else it.coerceIn(0.0, 99999.0) }
                if (next != c.carryMax) {
                    if (PatchLock.Items in locks) warnLocked(PatchLock.Items, "负重上限")
                    else {
                        changes += PatchChange("负重上限", c.carryMax?.let { Backpack.number(it) } ?: "默认", next?.let { Backpack.number(it) } ?: "默认")
                        c = c.copy(carryMax = next)
                    }
                }
            }
            if (setObj.containsKey("hp")) {
                val hp = number(setObj["hp"], "hp")?.coerceIn(0, 999)
                if (hp != null && hp != c.hp) {
                    if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "当前生命")
                    else {
                        changes += PatchChange("当前生命", c.hp.toString(), hp.toString())
                        c = c.copy(hp = hp)
                    }
                }
            }
            if (isCoc) {
                if (setObj.containsKey("hpMax")) {
                    val el = setObj["hpMax"]
                    val next = if (el is JsonNull) null else number(el, "hpMax")?.coerceIn(1, 999)
                    if (next != c.hpMax) {
                        if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "生命上限")
                        else {
                            changes += PatchChange("生命上限", (c.hpMax ?: c.derived.hpMax).toString(), (next ?: Rules.derive(c.attrs, c.age).hpMax).toString())
                            c = c.copy(hpMax = next)
                        }
                    }
                }
                if (setObj.containsKey("mpMax")) {
                    val el = setObj["mpMax"]
                    val next = if (el is JsonNull) null else number(el, "mpMax")?.coerceIn(1, 999)
                    if (next != c.mpMax) {
                        if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "魔法上限")
                        else {
                            changes += PatchChange("魔法上限", (c.mpMax ?: c.derived.mpMax).toString(), (next ?: Rules.derive(c.attrs, c.age).mpMax).toString())
                            c = c.copy(mpMax = next)
                        }
                    }
                }
                setObj["mp"]?.let { el ->
                    val mp = number(el, "mp")?.coerceIn(0, 999)
                    if (mp != null && mp != c.mp) {
                        if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "当前魔法")
                        else {
                            changes += PatchChange("当前魔法", c.mp.toString(), mp.toString())
                            c = c.copy(mp = mp)
                        }
                    }
                }
                setObj["san"]?.let { el ->
                    val san = number(el, "san")?.coerceIn(0, 999)
                    if (san != null && san != c.san) {
                        if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, "当前理智")
                        else {
                            changes += PatchChange("当前理智", c.san.toString(), san.toString())
                            c = c.copy(san = san)
                        }
                    }
                }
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
                strField("features", "特性与能力", 20000, PatchLock.Features, r.features) { r = r.copy(features = it) }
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
                if (c.system == RuleSystem.Cpred) {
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

        // 人设（Persona）—— 传空串或 null 清空对应项
        val clearPersona = optBool(v.get("persona_clear")) == true
        val personaObj = v.get("persona") as? JsonObject
        if (clearPersona || (personaObj != null && personaObj.isNotEmpty())) {
            val cur = c.persona ?: Persona()
            val next = if (clearPersona) Persona() else {
                val pm = trimStrMap(v, "persona")
                fun pf(k: String, old: String) = if (!personaObj!!.containsKey(k)) old else if (personaObj[k] is JsonNull) "" else (pm[k] ?: old).take(Persona.MAX)
                cur.copy(cares = pf("cares", cur.cares), line = pf("line", cur.line), voice = pf("voice", cur.voice), want = pf("want", cur.want))
            }
            if (next != cur) {
                if (PatchLock.Backstory in locks) warnLocked(PatchLock.Backstory, "人设")
                else {
                    c = c.copy(persona = next.takeUnless { it.empty })
                    changes += PatchChange("人设", shortText(cur.describe().ifEmpty { "（空）" }), shortText(next.describe().ifEmpty { "（空）" }))
                }
            }
        }

        // 2. 属性与豁免
        val statUpdates = numbers(v, "attrs_set") + numbers(v, "stats_set")
        val statRm = if (c.system == RuleSystem.Custom) strings(v, "stats_remove", 50) else emptyList()
        if (statUpdates.isNotEmpty() || statRm.isNotEmpty()) {
            if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, (statUpdates.map { it.first } + statRm).joinToString("、"))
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
                for (rm in statRm) {
                    val key = rm.trim()
                    if (key in next) {
                        val old = next.remove(key)
                        changes += PatchChange("属性·$key", old.toString(), "已移除")
                    }
                }
                for ((k, rawVal) in statUpdates) {
                    val key = if (c.system == RuleSystem.Custom) k.trim().take(60) else RpgRules.canonical(c.system, k.trim())
                    if (key.isEmpty()) continue
                    if (c.system != RuleSystem.Custom && key !in next) { warnings += "未识别的属性「$k」，已跳过"; continue }
                    val nv = rawVal.coerceIn(-999, 999)
                    val old = next[key]
                    if (old != nv) {
                        next[key] = nv
                        changes += PatchChange("属性·$key", old?.toString() ?: "（新增）", nv.toString())
                    }
                }
                c = c.copy(rpg = r.copy(stats = next))
            }
        }

        if (!isCoc) {
            val savesAdd = strings(v, "saves_add", 30)
            val savesRm = strings(v, "saves_remove", 30).toSet()
            if (savesAdd.isNotEmpty() || savesRm.isNotEmpty()) {
                if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, (savesAdd + savesRm).joinToString("、"))
                else {
                    val r = c.rpg!!
                    val next = r.saves.toMutableList()
                    for (rm in savesRm) {
                        val key = if (c.system == RuleSystem.Custom) rm.trim() else RpgRules.canonical(c.system, rm.trim())
                        if (next.removeAll { it == key || it == rm.trim() }) changes += PatchChange("熟练豁免", key, "已移除")
                    }
                    for (raw in savesAdd) {
                        val key = (if (c.system == RuleSystem.Custom) raw.trim() else RpgRules.canonical(c.system, raw.trim())).take(30)
                        if (key.isNotEmpty() && key !in next && next.size < 30) {
                            next += key
                            changes += PatchChange("熟练豁免", "（无）", key)
                        }
                    }
                    c = c.copy(rpg = r.copy(saves = next))
                }
            }
        }

        // 3. 技能与自定义专精元数据（skillMeta）
        val skillSet = numbers(v, "skills_set")
        val skillRm = strings(v, "skills_remove", 100)
        val smSetObj = v.get("skill_meta_set") as? JsonObject
        val smRm = strings(v, "skill_meta_remove", 100)
        if (skillSet.isNotEmpty() || skillRm.isNotEmpty() || (smSetObj != null && smSetObj.isNotEmpty()) || smRm.isNotEmpty()) {
            val touched = skillSet.map { it.first } + skillRm + smSetObj?.keys.orEmpty() + smRm
            if (PatchLock.Skills in locks) warnLocked(PatchLock.Skills, touched.joinToString("、"))
            else {
                if (isCoc) {
                    val next = LinkedHashMap(c.skills)
                    for ((k, rawVal) in skillSet) {
                        val key = Skills.normalize(k).take(60)
                        if (key.isEmpty()) continue
                        val nv = rawVal.coerceIn(0, 999)
                        val old = next[key] ?: c.skillBase(key)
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
                    if (next.size > 300) warnings += "技能数量超过 300 项，已截断"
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

                if ((smSetObj != null && smSetObj.isNotEmpty()) || smRm.isNotEmpty()) {
                    val nextMeta = LinkedHashMap(c.skillMeta.orEmpty())
                    fun canonSkill(raw: String) = (if (isCoc) Skills.normalize(raw) else if (c.system == RuleSystem.Custom) raw.trim() else RpgRules.canonical(c.system, raw.trim())).take(60)
                    for (k in smRm) {
                        val key = canonSkill(k)
                        if (nextMeta.remove(key) != null || nextMeta.remove(k.trim()) != null) {
                            changes += PatchChange("专精说明·$key", "已有", "已清除")
                        }
                    }
                    if (smSetObj != null) {
                        for ((rawKey, el) in smSetObj) {
                            val obj = el as? JsonObject ?: continue
                            val key = canonSkill(rawKey)
                            if (key.isEmpty()) continue
                            val old = nextMeta[key] ?: SkillMeta()
                            val attr = if (obj.containsKey("attr")) {
                                if (obj["attr"] is JsonNull) "" else text(obj, "attr", 40)
                            } else old.attr
                            val base = if (obj.containsKey("base")) {
                                if (obj["base"] is JsonNull) null else optInt(obj["base"])?.coerceIn(0, 99)
                            } else old.base
                            val note = if (obj.containsKey("note")) {
                                if (obj["note"] is JsonNull) "" else text(obj, "note", 300)
                            } else old.note
                            val updated = SkillMeta(attr = attr, note = note, base = base)
                            if (updated != old) {
                                if (updated.attr.isEmpty() && updated.base == null && updated.note.isEmpty()) nextMeta.remove(key)
                                else if (key in nextMeta || nextMeta.size < 300) nextMeta[key] = updated
                                val fmt = { m: SkillMeta -> listOfNotNull(m.attr.takeIf { it.isNotEmpty() }?.let { "绑定$it" }, m.base?.let { "初始$it" }, m.note.takeIf { it.isNotEmpty() }).joinToString("，").ifEmpty { "（空）" } }
                                changes += PatchChange("专精说明·$key", fmt(old), fmt(updated))
                            }
                        }
                    }
                    c = c.copy(skillMeta = nextMeta.takeIf { it.isNotEmpty() })
                }
            }
        }

        // 4. 武器（支持新增、字段级局部更新/改名、删除）
        val wAddArr = (v.get("weapons_add") as? JsonArray).orEmpty()
        val wUpdArr = (v.get("weapons_update") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val wRm = strings(v, "weapons_remove", 30).toSet()
        if (wAddArr.isNotEmpty() || wUpdArr.isNotEmpty() || wRm.isNotEmpty()) {
            val touched = wAddArr.map { if (it is JsonObject) text(it, "name", 60) else it.toString() } +
                wUpdArr.map { text(it, "old_name", 60).ifEmpty { text(it, "name", 60) } } + wRm
            if (PatchLock.Weapons in locks) warnLocked(PatchLock.Weapons, touched.joinToString("、"))
            else {
                val next = c.weapons.toMutableList()
                for (rm in wRm) {
                    val hit = next.filter { it.name == rm }
                    if (hit.isNotEmpty()) {
                        next.removeAll(hit)
                        changes += PatchChange("删除武器", rm, "已移除")
                    }
                }
                for (el in wAddArr.take(30)) {
                    val parsed = GearCodec.parseWeapons(kotlinx.serialization.json.buildJsonObject { put("weapons", JsonArray(listOf(el))) }, c.system, "weapons", 1).firstOrNull() ?: continue
                    val idx = next.indexOfFirst { it.name == parsed.name }
                    if (idx >= 0) {
                        val merged = if (el is JsonObject) mergeWeaponObj(next[idx], el, c.system) else parsed
                        if (merged != next[idx]) {
                            changes += PatchChange("更新武器·${next[idx].name}", weaponSummary(next[idx]), weaponSummary(merged))
                            next[idx] = merged
                        }
                    } else if (next.size < 30) {
                        next += parsed
                        changes += PatchChange("新增武器", "（无）", "${parsed.name}[${weaponSummary(parsed)}]")
                    } else warnings += "武器数量已达上限 30，跳过「${parsed.name}」"
                }
                for (obj in wUpdArr.take(30)) {
                    val targetName = text(obj, "old_name", 60).ifEmpty { text(obj, "name", 60) }
                    val idx = next.indexOfFirst { it.name == targetName }
                    if (idx < 0) {
                        warnings += "未找到要更新的武器「$targetName」，已跳过"
                        continue
                    }
                    val old = next[idx]
                    val merged = mergeWeaponObj(old, obj, c.system)
                    if (merged != old) {
                        val label = if (merged.name != old.name) "更新武器·${old.name}→${merged.name}" else "更新武器·${old.name}"
                        changes += PatchChange(label, weaponSummary(old), weaponSummary(merged))
                        next[idx] = merged
                    }
                }
                c = c.copy(weapons = next)
            }
        }

        // 5. 物品（兼容 items_add/items_remove 与结构化 bag_add/bag_update/bag_remove，含 inside / rename / 显式清空）
        val iAdd = strings(v, "items_add", 50)
        val iRm = strings(v, "items_remove", 50)
        val bAddArr = (v.get("bag_add") as? JsonArray).orEmpty()
        val bAdd = GearCodec.parseBagItems(v, "bag_add", c.system, 50)
        val bUpdArr = (v.get("bag_update") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val bRm = strings(v, "bag_remove", 50)
        if (iAdd.isNotEmpty() || iRm.isNotEmpty() || bAddArr.isNotEmpty() || bUpdArr.isNotEmpty() || bRm.isNotEmpty()) {
            val touched = iAdd + iRm + bAdd.map { it.name } + bUpdArr.map { text(it, "old_name", 200).ifEmpty { text(it, "name", 200) } } + bRm
            if (PatchLock.Items in locks) warnLocked(PatchLock.Items, touched.joinToString("、"))
            else {
                val next = c.held.toMutableList()
                for (rm in iRm + bRm) {
                    val idx = next.indexOfFirst { it.id == rm || it.name == rm || Backpack.format(it) == rm }
                    if (idx >= 0) {
                        val old = next.removeAt(idx)
                        if (old.container) {
                            for (i in next.indices) if (next[i].inside == old.id) next[i] = next[i].copy(inside = null)
                        }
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
                    for ((idx, el) in bAddArr.take(50).withIndex()) {
                        val x = bAdd.getOrNull(idx) ?: continue
                        val insideRef = if (el is JsonObject && el.containsKey("inside")) text(el, "inside", 200) else ""
                        if (insideRef.isNotEmpty()) {
                            val pid = resolveContainerId(next, insideRef)
                            val pos = next.indexOfFirst { it.name == x.name }
                            if (pid != null && pos >= 0 && next[pos].id != pid) next[pos] = next[pos].copy(inside = pid)
                        }
                        val fmt = Backpack.format(x)
                        if (fmt !in beforeNames) changes += PatchChange("新增物品", "（无）", "$fmt${x.effect?.let { "［$it］" }.orEmpty()}")
                    }
                }
                for (obj in bUpdArr.take(50)) {
                    val target = text(obj, "old_name", 200).ifEmpty { text(obj, "name", 200) }
                    val idx = next.indexOfFirst { it.id == target || it.name == target }
                    if (idx < 0) {
                        warnings += "未找到要更新的物品「$target」，已跳过"
                        continue
                    }
                    val old = next[idx]
                    val newName = if (obj.containsKey("rename") || obj.containsKey("new_name")) {
                        text(obj, "rename", 200).ifEmpty { text(obj, "new_name", 200) }.ifEmpty { old.name }
                    } else if (obj.containsKey("old_name") && obj.containsKey("name")) {
                        text(obj, "name", 200).ifEmpty { old.name }
                    } else old.name
                    val count = if (obj.containsKey("count")) (number(obj["count"], "count") ?: old.count).coerceIn(1, Backpack.MAX_COUNT) else old.count
                    val kind = if (obj.containsKey("kind")) GearCodec.parseKind(text(obj, "kind", 30)) else old.kind
                    val weight = if (obj.containsKey("weight")) {
                        if (obj["weight"] is JsonNull) null else optDouble(obj["weight"])?.coerceIn(0.0, 9999.0)
                    } else old.weight
                    val note = if (obj.containsKey("note")) {
                        if (obj["note"] is JsonNull) null else text(obj, "note", 500).ifEmpty { null }
                    } else old.note
                    val effect = if (obj.containsKey("effect")) {
                        if (obj["effect"] is JsonNull) null else text(obj, "effect", 500).ifEmpty { null }
                    } else old.effect
                    val equipped = if (obj.containsKey("equipped")) optBool(obj["equipped"]) ?: old.equipped else old.equipped
                    val container = if (obj.containsKey("container") || obj.containsKey("is_container")) {
                        optBool(obj["container"]) ?: optBool(obj["is_container"]) ?: old.container
                    } else old.container
                    val capacity = if (!container) null else if (obj.containsKey("capacity")) {
                        if (obj["capacity"] is JsonNull) null else optDouble(obj["capacity"])?.coerceIn(0.0, 9999.0)
                    } else old.capacity
                    val inside = if (obj.containsKey("inside")) {
                        val ref = if (obj["inside"] is JsonNull) "" else text(obj, "inside", 200)
                        if (ref.isEmpty()) null else resolveContainerId(next, ref)?.takeIf { it != old.id } ?: old.inside
                    } else old.inside
                    val updated = old.copy(
                        name = newName,
                        count = count,
                        kind = kind,
                        weight = weight,
                        note = note,
                        effect = effect,
                        equipped = equipped,
                        container = container,
                        capacity = capacity,
                        inside = inside,
                    )
                    if (updated != old) {
                        next[idx] = updated
                        if (!updated.container) {
                            for (i in next.indices) if (next[i].inside == updated.id) next[i] = next[i].copy(inside = null)
                        }
                        val label = if (updated.name != old.name) "更新物品·${old.name}→${updated.name}" else "更新物品·${old.name}"
                        changes += PatchChange(label, old.effect ?: old.note ?: Backpack.format(old), updated.effect ?: updated.note ?: Backpack.format(updated))
                    }
                }
                c = c.setBag(next)
            }
        }

        // 6. RPG 资源（支持 cur / max / rest 局部更新与新增）
        if (!isCoc) {
            val resArr = (v.get("resources_set") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val resRm = strings(v, "resources_remove", 50).toSet()
            if (resArr.isNotEmpty() || resRm.isNotEmpty()) {
                val touched = resArr.map { text(it, "name", 40) } + resRm
                if (PatchLock.Stats in locks) warnLocked(PatchLock.Stats, touched.joinToString("、"))
                else {
                    val r = c.rpg!!
                    val next = r.resources.toMutableList()
                    for (rm in resRm) if (next.removeAll { it.name == rm }) changes += PatchChange("删除资源", rm, "已移除")
                    for (obj in resArr.take(50)) {
                        val name = text(obj, "name", 40)
                        if (name.isEmpty()) continue
                        val idx = next.indexOfFirst { it.name == name }
                        if (idx >= 0) {
                            val old = next[idx]
                            val max = if (obj.containsKey("max")) (optInt(obj["max"]) ?: old.max).coerceIn(0, 9999) else old.max
                            val cur = if (obj.containsKey("cur")) (optInt(obj["cur"]) ?: old.cur).coerceIn(0, max) else minOf(old.cur, max)
                            val rest = if (obj.containsKey("rest")) parseRest(text(obj, "rest", 20)) else old.rest
                            val updated = RpgResource(name, cur, max, rest)
                            if (updated != old) {
                                changes += PatchChange("更新资源·$name", "${old.cur}/${old.max}(${old.rest.name.lowercase()})", "${updated.cur}/${updated.max}(${updated.rest.name.lowercase()})")
                                next[idx] = updated
                            }
                        } else if (next.size < 50) {
                            val max = (optInt(obj["max"]) ?: optInt(obj["cur"]) ?: 1).coerceIn(0, 9999)
                            val cur = (optInt(obj["cur"]) ?: max).coerceIn(0, max)
                            val rest = parseRest(text(obj, "rest", 20))
                            next += RpgResource(name, cur, max, rest)
                            changes += PatchChange("新增资源", "（无）", "$name $cur/$max")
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
            RuleSystem.Coc7 -> "skills_set 填最终成功率（整数）；attrs_set 可用 STR/CON/SIZ/DEX/APP/INT/POW/EDU；set 支持 hp/mp/san/hpMax/mpMax/luck/carryMax/playerName。"
            RuleSystem.Dnd5e -> "skills_set 填 1（熟练）或 2（专精）；stats_set 用标准属性名；saves_add/saves_remove 管理熟练豁免。"
            RuleSystem.Cpred -> "skills_set 填技能等级（不含属性）；stats_set 用标准属性名；set 支持 luck/armor/headArmor。"
            RuleSystem.Custom -> "skills_set 与 stats_set 按卡上现有命名填写整数；stats_remove 可删除自定义属性。"
        }
        val prompt = buildString {
            appendLine("<当前角色卡>")
            appendLine(compactCard(card).trim())
            appendLine("</当前角色卡>")
            appendLine()
            appendLine("修改要求：$req$lockNote")
            appendLine()
            appendLine("只输出确实要修改的字段（未改字段一律省略，不要重写整张卡；局部改武器/物品优先用 weapons_update/bag_update，省略字段会自动保留，显式传 \"\" 或 null 表示清空）：")
            appendLine("""{"set":{"name":"","playerName":"","occupation":"","age":25,"gender":"","residence":"","birthplace":"","era":"","cash":"","carryMax":null,"backstory":"","origin":"","level":1,"armor":0,"headArmor":0,"hp":10,"hpMax":10,"mp":10,"mpMax":10,"san":50,"luck":50,"features":""},"persona":{"cares":"","line":"","voice":"","want":""},"persona_clear":false,"attrs_set":{},"stats_set":{},"stats_remove":[],"saves_add":[],"saves_remove":[],"skills_set":{},"skills_remove":[],"skill_meta_set":{"专精名":{"attr":"","base":null,"note":""}},"skill_meta_remove":[],"weapons_add":[{"name":"","skill":"","damage":"","range":"","attacks":"1","ammo":"","malfunction":"","note":""}],"weapons_update":[{"name":"","old_name":"","rename":"","skill":"","damage":"","range":"","attacks":"","ammo":"","malfunction":"","note":""}],"weapons_remove":[],"items_add":[],"items_remove":[],"bag_add":[{"name":"","count":1,"kind":"tool","weight":0.5,"equipped":false,"container":false,"capacity":null,"inside":"","note":"","effect":""}],"bag_update":[{"name":"","old_name":"","rename":"","count":1,"kind":"tool","weight":0.5,"note":"","effect":"","equipped":false,"container":false,"capacity":null,"inside":""}],"bag_remove":[],"resources_set":[{"name":"","cur":1,"max":1,"rest":"long"}],"resources_remove":[],"summary":"一句话说明改了什么"}""")
            appendLine(skillRule)
        }
        return askJson(
            ask,
            "你是跑团角色卡编辑助手，只按玩家要求对已有角色卡做局部稀疏修改。未要求修改的字段绝不要输出，绝不要改变无关数值。",
            prompt,
        ) { v -> applyPatch(card, v, locks) }
    }
}
