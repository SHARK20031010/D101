package com.aicoc.core.engine

import com.aicoc.core.*
import com.aicoc.core.engine.AiLibrary.askJson
import com.aicoc.core.engine.AiLibrary.number
import com.aicoc.core.engine.AiLibrary.text
import com.aicoc.core.importer.get
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** 结构化物品与武器的 JSON 解析、规范化与 AI 补全助手。 */
object GearCodec {
    private val dndSkillSuffix = Regex("([+\\-][0-9]+)$")

    fun parseKind(raw: String): BagKind = when (raw.trim().lowercase()) {
        "weapon", "武器" -> BagKind.Weapon
        "armor", "护甲", "防具", "盾牌" -> BagKind.Armor
        "consumable", "消耗品", "消耗", "药水", "弹药" -> BagKind.Consumable
        "tool", "工具", "容器", "器材" -> BagKind.Tool
        "document", "文件", "书籍", "证件", "线索" -> BagKind.Document
        "valuable", "贵重物", "财物", "宝物", "货币" -> BagKind.Valuable
        else -> BagKind.Other
    }

    private fun optDouble(v: JsonElement?): Double? = (v as? JsonPrimitive)?.let { p ->
        val raw = p.content.trim()
        if (raw.isEmpty()) null else (if (p.isString) raw.toDoubleOrNull() else p.doubleOrNull)?.takeIf { it in 0.0..9999.0 }
    }

    private fun optBool(v: JsonElement?): Boolean = (v as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true

    /** 同时兼容纯字符串数组与结构化对象数组，避免旧模板或弱模型输出失败。 */
    fun parseBagItems(v: JsonElement, key: String = "items", system: RuleSystem = RuleSystem.Coc7, limit: Int = 100): List<BagItem> {
        val arr = v.get(key) as? JsonArray ?: return emptyList()
        val raw = mutableListOf<BagItem>()
        val used = HashSet<String>()
        for (el in arr.take(limit)) {
            val item = when (el) {
                is JsonPrimitive -> {
                    val s = el.takeIf { it.isString }?.content?.trim().orEmpty()
                    if (s.isEmpty()) null
                    else {
                        val (name, count) = Backpack.parse(s)
                        if (name.isEmpty()) null
                        else {
                            val known = Backpack.known(system, name)
                            BagItem(
                                name = name.take(200),
                                count = (count ?: 1).coerceIn(1, Backpack.MAX_COUNT),
                                kind = known?.kind ?: BagKind.Other,
                                weight = known?.weight,
                            )
                        }
                    }
                }
                is JsonObject -> {
                    val nameRaw = text(el, "name", 200)
                    if (nameRaw.isEmpty()) null
                    else {
                        val (parsedName, parsedCount) = Backpack.parse(nameRaw)
                        val name = parsedName.ifEmpty { nameRaw }.take(200)
                        val count = (number(el.get("count"), "items.count") ?: parsedCount ?: 1).coerceIn(1, Backpack.MAX_COUNT)
                        val kindRaw = text(el, "kind", 30)
                        val known = Backpack.known(system, name)
                        val kind = if (kindRaw.isNotEmpty()) parseKind(kindRaw).let { if (it == BagKind.Other) known?.kind ?: BagKind.Other else it }
                        else known?.kind ?: BagKind.Other
                        val weight = optDouble(el.get("weight")) ?: known?.weight
                        val container = optBool(el.get("container")) || optBool(el.get("is_container"))
                        val cap = if (container) optDouble(el.get("capacity")) else null
                        val note = text(el, "note", 500).ifEmpty { null }
                        val effect = text(el, "effect", 500).ifEmpty { null }
                        val equipped = optBool(el.get("equipped"))
                        BagItem(
                            name = name,
                            count = count,
                            kind = kind,
                            note = note,
                            effect = effect,
                            weight = weight,
                            equipped = equipped,
                            container = container,
                            capacity = cap,
                        )
                    }
                }
                else -> null
            } ?: continue
            var id = item.name
            if (!used.add(id)) {
                var n = 2
                while (!used.add("${item.name}#$n")) n++
                id = "${item.name}#$n"
            }
            raw += item.copy(id = id)
        }
        return raw
    }

    /** 规范化武器所使用的技能或属性名称（保留如 +1 / +2 魔法或精良武器加值）。 */
    fun normalizeWeaponSkill(system: RuleSystem, raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return when (system) {
            RuleSystem.Coc7 -> Skills.BRAWL
            RuleSystem.Dnd5e -> "力量"
            RuleSystem.Cpred -> "斗殴"
            RuleSystem.Custom -> ""
        }
        if (system == RuleSystem.Coc7) return Skills.normalize(t).take(40).ifEmpty { Skills.BRAWL }
        if (system == RuleSystem.Custom) return t.take(40)
        val compact = Dice.halfWidth(t).replace(" ", "")
        val suffix = dndSkillSuffix.find(compact)?.value.orEmpty()
        val base = compact.removeSuffix(suffix)
        val normalized = if (system == RuleSystem.Dnd5e && (base == "灵巧" || base.equals("FINESSE", true))) "灵巧"
        else RpgRules.canonical(system, base)
        return (normalized + suffix).take(40)
    }

    /** 解析武器列表：同时支持内置武器名字符串与完整属性对象。 */
    fun parseWeapons(v: JsonElement, system: RuleSystem, key: String = "weapons", limit: Int = 30): List<Weapon> {
        val arr = v.get(key) as? JsonArray ?: return emptyList()
        val catalog = if (system == RuleSystem.Dnd5e || system == RuleSystem.Cpred) RpgSystem.of(system).weapons.associateBy { it.name } else emptyMap()
        return arr.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> {
                    val name = el.takeIf { it.isString }?.content?.trim().orEmpty()
                    if (name.isEmpty()) null
                    else catalog[name]?.let { Weapon(it.name, it.skill, it.damage, it.range) }
                        ?: Weapon(name.take(60), normalizeWeaponSkill(system, ""), "", "")
                }
                is JsonObject -> {
                    val name = text(el, "name", 60)
                    if (name.isEmpty()) null
                    else {
                        val template = catalog[name]
                        val skillRaw = text(el, "skill", 40)
                        val dmg = text(el, "damage", 60).ifEmpty { template?.damage.orEmpty() }
                        val range = text(el, "range", 30).ifEmpty { template?.range.orEmpty() }
                        val attacks = text(el, "attacks", 20).ifEmpty { "1" }
                        val ammo = text(el, "ammo", 20)
                        val mal = text(el, "malfunction", 10)
                        val note = text(el, "note", 500).ifEmpty { null }
                        val skill = if (skillRaw.isNotEmpty()) normalizeWeaponSkill(system, skillRaw)
                        else template?.skill ?: normalizeWeaponSkill(system, "")
                        Weapon(name, skill, dmg, range, attacks, ammo, mal, note)
                    }
                }
                else -> null
            }
        }.take(limit)
    }

    /** 把多个背包来源合并（去重按名称），优先保留带详细说明/功能的一项。 */
    fun mergeBag(base: List<BagItem>, extra: List<BagItem>): List<BagItem> {
        val result = base.toMutableList()
        val usedIds = result.mapTo(HashSet()) { it.id }
        for (x in extra) {
            val idx = result.indexOfFirst { it.name == x.name }
            if (idx >= 0) {
                val old = result[idx]
                result[idx] = old.copy(
                    kind = if (old.kind != BagKind.Other) old.kind else x.kind,
                    weight = old.weight ?: x.weight,
                    note = old.note ?: x.note,
                    effect = old.effect ?: x.effect,
                    equipped = old.equipped || x.equipped,
                    container = old.container || x.container,
                    capacity = old.capacity ?: x.capacity,
                )
            } else if (result.size < Backpack.MAX_ENTRIES) {
                var id = x.name
                if (!usedIds.add(id)) {
                    var n = 2
                    while (!usedIds.add("${x.name}#$n")) n++
                    id = "${x.name}#$n"
                }
                result += x.copy(id = id)
            }
        }
        return result
    }

    /** AI 一键补全已有角色卡的物品分类/重量/描述/功能，以及武器缺失属性与说明。 */
    suspend fun enrichCardGear(ask: Ask, card: Character): Character {
        val items = card.held
        if (items.isEmpty() && card.weapons.isEmpty()) throw CocException("这张卡目前没有物品或武器")
        val unit = Backpack.unit(card.system)
        val prompt = buildString {
            appendLine("规则：${RpgSystem.label(card.system)}；角色：${card.name}（${card.occupation}，时代：${card.era.ifEmpty { "默认" }}）")
            if (items.isNotEmpty()) {
                appendLine("现有物品：")
                for (x in items) {
                    appendLine("- ${x.name} ×${x.count}（分类=${x.kind.name}，重=${x.weight ?: "未填"}，描述=${x.note.orEmpty()}，功能=${x.effect.orEmpty()}）")
                }
            }
            if (card.weapons.isNotEmpty()) {
                appendLine("现有武器：")
                for (w in card.weapons) {
                    appendLine("- ${w.name}（技能/属性=${w.skill}，伤害=${w.damage}，射程=${w.range}，次数=${w.attacks}，弹药=${w.ammo}，故障=${w.malfunction}，说明=${w.note.orEmpty()}）")
                }
            }
            appendLine()
            appendLine("请为每件物品补全 kind（weapon/armor/consumable/tool/document/valuable/other）、weight（单件${unit}，数字）、equipped（true/false）、container（true/false）、note（外观/来历简述）、effect（具体功能与规则效果）。")
            appendLine("为每件武器核对并补全 skill、damage、range、attacks、ammo、malfunction、note（特性与说明）。已有合理信息请保留，不要删除条目。")
            appendLine("""输出格式：{"items":[{"name":"","count":1,"kind":"tool","weight":0.5,"equipped":false,"container":false,"note":"","effect":""}],"weapons":[{"name":"","skill":"","damage":"","range":"","attacks":"1","ammo":"","malfunction":"","note":""}]}""")
        }
        return askJson(
            ask,
            "你是跑团装备整理助手，负责按当前规则补全物品与武器的结构化分类、重量、描述、功能和武器属性。只输出 JSON。",
            prompt,
        ) { v ->
            val parsedItems = parseBagItems(v, "items", card.system)
            val parsedWeapons = parseWeapons(v, card.system, "weapons")
            val nextBag = items.map { old ->
                val hit = parsedItems.find { it.name == old.name } ?: return@map old
                old.copy(
                    kind = if (old.kind != BagKind.Other) old.kind else hit.kind,
                    weight = old.weight ?: hit.weight,
                    note = old.note?.takeIf { it.isNotBlank() } ?: hit.note,
                    effect = old.effect?.takeIf { it.isNotBlank() } ?: hit.effect,
                    equipped = old.equipped || hit.equipped,
                    container = old.container || hit.container,
                    capacity = old.capacity ?: hit.capacity,
                )
            }
            val nextWeapons = card.weapons.map { old ->
                val hit = parsedWeapons.find { it.name == old.name } ?: return@map old
                old.copy(
                    skill = old.skill.ifBlank { hit.skill },
                    damage = old.damage.ifBlank { hit.damage },
                    range = old.range.ifBlank { hit.range },
                    attacks = old.attacks.ifBlank { hit.attacks.ifBlank { "1" } },
                    ammo = old.ammo.ifBlank { hit.ammo },
                    malfunction = old.malfunction.ifBlank { hit.malfunction },
                    note = old.note?.takeIf { it.isNotBlank() } ?: hit.note,
                )
            }
            card.setBag(nextBag).copy(weapons = nextWeapons).validated()
        }
    }
}
