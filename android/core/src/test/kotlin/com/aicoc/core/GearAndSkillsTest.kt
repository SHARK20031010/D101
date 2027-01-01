package com.aicoc.core

import com.aicoc.core.engine.AiCardOptions
import com.aicoc.core.engine.AiLibrary
import com.aicoc.core.engine.CardPatcher
import com.aicoc.core.engine.GearCodec
import com.aicoc.core.engine.Prompts
import com.aicoc.core.llm.ChatRequest
import com.aicoc.core.llm.ChatResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GearAndSkillsTest {
    private fun script(vararg replies: String): Pair<suspend (ChatRequest) -> ChatResult, List<ChatRequest>> {
        val seen = mutableListOf<ChatRequest>()
        return Pair({ r: ChatRequest -> ChatResult(replies[seen.size]).also { seen += r } }, seen)
    }

    @Test fun skillCatalogCoversAllBuiltinSkills() {
        for (name in Skills.all) {
            val info = SkillCatalog.info(RuleSystem.Coc7, name)
            assertNotNull("CoC7 缺少描述: $name", info)
            assertTrue("CoC7 描述为空: $name", info!!.desc.isNotBlank())
        }
        for (name in GameData.rules.specialBase.keys) {
            assertNotNull("CoC7 专精缺少描述: $name", SkillCatalog.info(RuleSystem.Coc7, name))
        }
        for (s in listOf(RuleSystem.Dnd5e, RuleSystem.Cpred)) {
            for (name in RpgSystem.of(s).skills.keys) {
                val info = SkillCatalog.info(s, name)
                assertNotNull("$s 缺少描述: $name", info)
                assertTrue("$s 描述为空: $name", info!!.desc.isNotBlank())
            }
        }
        assertTrue(SkillCatalog.presets(RuleSystem.Coc7, "技艺").any { it.name == "技艺:摄影" && it.attr == "INT" })
        assertTrue(SkillCatalog.presets(RuleSystem.Dnd5e, "工具").any { it.name == "盗贼工具" && it.attr == "敏捷" })
    }

    @Test fun customSpecialtyBindsAttributeInRpgAndBaseInCoc() {
        val dnd = RpgChargen.build(RpgChargen.suggest(RuleSystem.Dnd5e, "游荡者", "人类")).let { c ->
            c.copy(
                rpg = c.rpg!!.copy(skills = c.rpg.skills + ("盗贼工具" to 1)),
                skillMeta = mapOf("盗贼工具" to SkillMeta(attr = "敏捷", note = "撬锁与拆陷阱")),
            )
        }
        val dexMod = RpgRules.mod(dnd.rpg!!.stats.getValue("敏捷"))
        val resolved = RpgRules.resolve(dnd, "盗贼工具")
        assertEquals(dexMod + 2, resolved.modifier)
        assertTrue(resolved.parts.contains("敏捷"))
        assertEquals("敏捷", SkillCatalog.category(dnd, "盗贼工具"))
        assertEquals("撬锁与拆陷阱", SkillCatalog.desc(dnd, "盗贼工具"))

        val cp = RpgChargen.build(RpgChargen.suggest(RuleSystem.Cpred, "技师", "东亚")).let { c ->
            c.copy(
                rpg = c.rpg!!.copy(skills = c.rpg.skills + ("无人机改装" to 3)),
                skillMeta = mapOf("无人机改装" to SkillMeta(attr = "技术", note = "定制侦察机")),
            )
        }
        assertEquals(cp.rpg!!.stats.getValue("技术") + 3, RpgRules.resolve(cp, "无人机改装").modifier)

        val coc = Character.create("沈墨").copy(
            skillMeta = mapOf("学识:炼金" to SkillMeta(attr = "EDU", note = "古代手稿", base = 15)),
        )
        assertEquals(15, Sheet.resolve(coc, "学识:炼金").value)
        val prompt = Prompts.characterSheet(coc.copy(weapons = listOf(Weapon("镀银短剑", "格斗:剑", "1D6+DB", note = "对灵体有效"))))
        assertTrue("对灵体有效" in prompt)
        assertTrue("学识:炼金" in prompt && "绑定EDU" in prompt)
        coc.validated()
    }

    @Test fun aiCoc7GeneratesWeaponsAndStructuredBag() = runBlocking {
        val step1 = """{
            "name":"陆沉","age":34,"gender":"男","occupation":"警探","residence":"上海","birthplace":"南京",
            "backstory":"退役巡捕，带着旧配枪追查连环失踪案。",
            "items":[{"name":"怀表","count":1,"kind":"tool","weight":0.2,"equipped":true,"note":"铜壳刻有缩写","effect":"夜间发光看时"}],
            "weapons":[{"name":"柯尔特.38左轮","skill":"手枪","damage":"1D10","range":"15米","attacks":"1(3)","ammo":"6","malfunction":"100","note":"警队旧配枪，保养良好"}]
        }"""
        val step2 = """{"occupation":{"侦查":40,"聆听":40,"射击:手枪":40},"interest":{"心理学":30}}"""
        val (ask, seen) = script(step1, step2, step2, step2)
        val (card, _) = AiLibrary.createCard(ask, AiCardOptions("配左轮的老警探"))
        card.validated()
        assertEquals("柯尔特.38左轮", card.weapons.single().name)
        assertEquals("射击:手枪", card.weapons.single().skill)
        assertEquals("1D10", card.weapons.single().damage)
        assertEquals("6", card.weapons.single().ammo)
        assertEquals("100", card.weapons.single().malfunction)
        assertEquals("警队旧配枪，保养良好", card.weapons.single().note)

        val watch = card.held.single()
        assertEquals(BagKind.Tool, watch.kind)
        assertEquals("铜壳刻有缩写", watch.note)
        assertEquals("夜间发光看时", watch.effect)
        assertTrue(watch.equipped)
        assertTrue("［夜间发光看时］" in Backpack.describe(card.held))
        assertTrue("柯尔特.38左轮" in seen[1].messages.last().toString())
    }

    @Test fun aiRpgAllowsCustomWeaponsMatchingConcept() = runBlocking {
        val who = """{
            "name":"艾琳","age":26,"gender":"女","class":"游荡者","origin":"人类",
            "backstory":"持有月光长剑的遗迹盗贼。",
            "items":[{"name":"盗贼工具","count":1,"kind":"tool","weight":1,"equipped":false,"note":"皮革卷包","effect":"检定撬锁与拆陷阱"}]
        }"""
        val alloc = """{
            "stats":{"力量":8,"敏捷":15,"体质":13,"智力":12,"感知":10,"魅力":14},
            "skills":{"隐匿":1,"巧手":1,"察觉":1,"欺瞒":1},
            "weapons":[{"name":"月光长剑+1","skill":"灵巧+1","damage":"1D8","range":"近战","note":"剑身散发微光，视为魔法武器"}],
            "armor":"皮甲",
            "features":"偷袭 2D6"
        }"""
        val (card, _) = AiLibrary.createCard(script(who, alloc).first, AiCardOptions("使用月光长剑+1的游荡者", system = RuleSystem.Dnd5e, level = 3))
        card.validated()
        val w = card.weapons.single()
        assertEquals("月光长剑+1", w.name)
        assertEquals("灵巧+1", w.skill)
        assertEquals("1D8", w.damage)
        assertEquals("剑身散发微光，视为魔法武器", w.note)
        assertEquals(BagKind.Armor, card.held.first { it.name == "皮甲" }.kind)
        assertTrue(card.held.first { it.name == "皮甲" }.equipped)
        assertEquals("检定撬锁与拆陷阱", card.held.first { it.name == "盗贼工具" }.effect)
    }

    @Test fun enrichGearAndPatchBagPreserveExistingFields() = runBlocking {
        val base = Character.create("周宁").setBag(
            listOf(BagItem("手电筒", "手电筒", 1, equipped = true)),
        ).copy(weapons = listOf(Weapon("消防斧", "格斗:斧", "1D8+2+DB")))
        val enriched = GearCodec.enrichCardGear(
            ask = {
                ChatResult("""{"items":[{"name":"手电筒","count":1,"kind":"tool","weight":0.4,"note":"铁壳手电","effect":"照明 12 米"}],"weapons":[{"name":"消防斧","skill":"格斗:斧","damage":"1D8+2+DB","range":"近战","attacks":"1","note":"适合破门"}]}""")
            },
            card = base,
        )
        assertEquals(BagKind.Tool, enriched.held.single().kind)
        assertEquals("照明 12 米", enriched.held.single().effect)
        assertEquals("适合破门", enriched.weapons.single().note)

        val patched = CardPatcher.patch(
            ask = {
                ChatResult("""{"bag_update":[{"name":"手电筒","effect":"强光照明 20 米"}],"bag_add":[{"name":"绳索","count":1,"kind":"tool","weight":1.5,"effect":"承重 120 千克"}],"summary":"升级手电并补绳索"}""")
            },
            card = enriched,
            instruction = "升级手电并加绳索",
        )
        val torch = patched.updated.held.first { it.name == "手电筒" }
        assertTrue("未在 bag_update 指定 equipped 时必须保持已装备", torch.equipped)
        assertEquals("强光照明 20 米", torch.effect)
        assertEquals("铁壳手电", torch.note)
        assertEquals("承重 120 千克", patched.updated.held.first { it.name == "绳索" }.effect)
    }
}
