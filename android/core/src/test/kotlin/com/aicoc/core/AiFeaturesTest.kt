package com.aicoc.core

import com.aicoc.core.engine.AiAuthor
import com.aicoc.core.engine.Book
import com.aicoc.core.engine.BookKind
import com.aicoc.core.engine.BookRole
import com.aicoc.core.engine.CardPatcher
import com.aicoc.core.engine.LibrarySearch
import com.aicoc.core.engine.PatchLock
import com.aicoc.core.importer.LoreEntry
import com.aicoc.core.llm.ChatResult
import com.aicoc.core.net.OnlineSearchClient
import com.aicoc.core.net.OnlineSource
import com.aicoc.core.net.WebSearchConfig
import com.aicoc.core.play.Prefs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiFeaturesTest {
    @Test fun cardPatchCoc7PreservesUntouchedAndEnforcesLocks() = runBlocking {
        val base = Character.create("林远", Attrs(50, 60, 55, 65, 50, 70, 60, 75), 29, mapOf("侦查" to 60, "图书馆" to 55)).copy(
            occupation = "记者",
            backstory = "原背景",
            items = listOf("笔记本"),
            weapons = listOf(Weapon("短刀", "格斗:斗殴", "1D4+DB")),
        )
        val res = CardPatcher.patch(
            ask = {
                ChatResult(
                    """{"set":{"occupation":"摄影师","backstory":"被锁定的新背景"},"attrs_set":{"STR":80},"skills_set":{"技艺:摄影":55,"侦查":70},"weapons_add":[{"name":"左轮","skill":"射击:手枪","damage":"1D10"}],"items_add":["相机"],"summary":"转向摄影调查"}""",
                )
            },
            card = base,
            instruction = "加上摄影和左轮，锁定属性和背景",
            locks = setOf(PatchLock.Stats, PatchLock.Backstory),
        )
        assertEquals("摄影师", res.updated.occupation)
        // 硬锁生效：属性与背景必须原样不变
        assertEquals(50, res.updated.attrs.STR)
        assertEquals("原背景", res.updated.backstory)
        // 未触碰字段保持原值
        assertEquals(55, res.updated.skills["图书馆"])
        // 允许的变更已生效
        assertEquals(55, res.updated.skills["技艺:摄影"])
        assertEquals(70, res.updated.skills["侦查"])
        assertTrue(res.updated.weapons.any { it.name == "左轮" })
        assertTrue(res.updated.weapons.any { it.name == "短刀" })
        assertTrue(res.updated.items.containsAll(listOf("笔记本", "相机")))
        assertTrue(res.warnings.any { "属性" in it })
        assertTrue(res.warnings.any { "背景" in it })
        assertTrue(res.changes.any { it.label == "职业" && it.before == "记者" && it.after == "摄影师" })
    }

    @Test fun cardPatchRpgSupportsStatsSkillsAndResources() = runBlocking {
        val base = RpgChargen.blank(RuleSystem.Custom, "阿衡").let {
            it.copy(rpg = it.rpg!!.copy(stats = mapOf("体魄" to 2), skills = mapOf("潜行" to 1)))
        }
        val res = CardPatcher.patch(
            ask = {
                ChatResult(
                    """{"set":{"origin":"海港水手","features":"熟悉潮汐"},"stats_set":{"体魄":3},"skills_set":{"航海":2},"resources_set":[{"name":"体力","max":4,"rest":"short"}],"summary":"强化航海背景"}""",
                )
            },
            card = base,
            instruction = "改成海港水手",
        )
        assertEquals("海港水手", res.updated.rpg!!.origin)
        assertEquals(3, res.updated.rpg!!.stats["体魄"])
        assertEquals(1, res.updated.rpg!!.skills["潜行"])
        assertEquals(2, res.updated.rpg!!.skills["航海"])
        assertEquals(4, res.updated.rpg!!.resources.single().max)
        assertEquals(4, res.updated.rpg!!.resources.single().cur)
    }

    @Test fun cardPatchCoversAllFieldsAndPartialUpdates() = runBlocking {
        val base = Character.create("沈墨", Attrs(55, 60, 60, 65, 50, 70, 55, 70), 31, mapOf("技艺:古籍" to 55)).copy(
            playerName = "旧玩家",
            carryMax = 25.0,
            weapons = listOf(Weapon("柯尔特左轮", "射击:手枪", "1D10", "15码", "1(3)", "6", "100", "刻字枪柄")),
            bag = listOf(
                BagItem("背包", "背包", 1, BagKind.Tool, container = true, capacity = 15.0),
                BagItem("怀表", "怀表", 1, BagKind.Valuable, note = "银壳", effect = "精准计时"),
            ),
            items = listOf("背包", "怀表"),
            persona = Persona("家人", "不骗朋友", "语速慢", "寻找兄长"),
            skillMeta = mapOf("技艺:古籍" to SkillMeta(attr = "EDU", note = "辨识古书", base = 5)),
        )
        val res = CardPatcher.patch(
            ask = {
                ChatResult(
                    """{"set":{"playerName":"SHARK","carryMax":40,"hp":10,"hpMax":15,"mp":9,"mpMax":14,"san":48},"persona":{"voice":""},"skill_meta_set":{"技艺:古籍":{"note":"辨识古籍与手稿","attr":"INT"},"技艺:潜水":{"attr":"STR","base":1,"note":"水下作业"}},"weapons_update":[{"old_name":"柯尔特左轮","rename":"改制左轮","damage":"1D10+2"}],"bag_update":[{"name":"怀表","inside":"背包","note":""}],"summary":"补全全字段局部更新"}""",
                )
            },
            card = base,
            instruction = "改玩家名、上限、专精绑定、武器伤害和物品位置",
        )
        assertEquals("SHARK", res.updated.playerName)
        assertEquals(40.0, res.updated.carryMax!!, 0.001)
        assertEquals(10, res.updated.hp)
        assertEquals(15, res.updated.hpMax)
        assertEquals(9, res.updated.mp)
        assertEquals(14, res.updated.mpMax)
        assertEquals(48, res.updated.san)
        assertEquals("", res.updated.persona!!.voice)
        assertEquals("家人", res.updated.persona!!.cares)
        assertEquals("INT", res.updated.skillMeta!!["技艺:古籍"]!!.attr)
        assertEquals(5, res.updated.skillMeta!!["技艺:古籍"]!!.base)
        assertEquals("辨识古籍与手稿", res.updated.skillMeta!!["技艺:古籍"]!!.note)
        assertEquals("STR", res.updated.skillMeta!!["技艺:潜水"]!!.attr)
        val gun = res.updated.weapons.single()
        assertEquals("改制左轮", gun.name)
        assertEquals("1D10+2", gun.damage)
        assertEquals("15码", gun.range)
        assertEquals("6", gun.ammo)
        assertEquals("刻字枪柄", gun.note)
        val watch = res.updated.held.first { it.name == "怀表" }
        assertEquals("背包", watch.inside)
        assertEquals(null, watch.note)
        assertEquals("精准计时", watch.effect)

        val dnd = RpgChargen.blank(RuleSystem.Dnd5e, "埃文").let {
            it.copy(
                backstory = "原背景",
                rpg = it.rpg!!.copy(
                    saves = listOf("力量"),
                    features = "原法术",
                    resources = listOf(RpgResource("一环法术位", 4, 4, RestKind.Long)),
                ),
            )
        }
        val dndRes = CardPatcher.patch(
            ask = {
                ChatResult(
                    """{"set":{"backstory":"新背景","features":"被锁法术"},"saves_add":["体质"],"saves_remove":["力量"],"resources_set":[{"name":"一环法术位","cur":2}]}""",
                )
            },
            card = dnd,
            instruction = "改豁免和背景，锁法术",
            locks = setOf(PatchLock.Features),
        )
        assertEquals("新背景", dndRes.updated.backstory)
        assertEquals("原法术", dndRes.updated.rpg!!.features)
        assertEquals(listOf("体质"), dndRes.updated.rpg!!.saves)
        assertEquals(2, dndRes.updated.rpg!!.resources.single().cur)
        assertEquals(4, dndRes.updated.rpg!!.resources.single().max)
        assertEquals(RestKind.Long, dndRes.updated.rpg!!.resources.single().rest)
        assertTrue(dndRes.warnings.any { "能力与法术" in it })
    }

    @Test fun aiAuthorBuildsModuleLorebookAndRulebook() = runBlocking {
        var step = 0
        val outline = AiAuthor.draftModuleOutline(
            ask = {
                ChatResult("""{"title":"寒潮灯塔","hook":"邮轮失联","truth":"旧日低语","scenes":[{"name":"码头","note":"问船夫"},{"name":"塔顶","note":"断电真相"}],"npcs":[{"name":"老周","note":"守塔人"}],"clues":[{"name":"日志","note":"撕掉两页"}]}""")
            },
            topic = "海港灯塔失踪案",
        )
        assertEquals(2, outline.scenes.size)
        val mod = AiAuthor.expandModule(
            ask = { ChatResult("""{"body":"第${++step}场正文内容。"}""") },
            outline = outline,
        )
        assertEquals(BookRole.Module, mod.role)
        assertEquals(2, mod.index!!.scenes.size)
        assertTrue("第1场正文内容。" in mod.text && "第2场正文内容。" in mod.text)

        val lore = AiAuthor.createLorebook(
            ask = { ChatResult("""{"title":"暗巷档案","entries":[{"title":"药坊","keys":["药坊","黑市"],"content":"午夜开门的旧铺子"}]}""") },
            topic = "民国暗巷",
        )
        assertEquals(BookKind.Lorebook, lore.kind)
        assertEquals(1, lore.entries.size)
        assertEquals(listOf("药坊", "黑市"), lore.entries[0].keys)

        val rules = AiAuthor.createRuleBook(
            ask = { ChatResult("""{"title":"极简2D6","sheet":{"dice":"2D6","low":false,"target":8,"hp":10,"stats":{"体魄":1},"skills":{"观察":1},"resources":[{"name":"运气","max":2,"rest":"long"}],"summary":"双骰加值过8"},"text":"## 核心检定\n掷2D6加属性达到8成功。"}""") },
            topic = "极简2D6规则",
        )
        assertEquals(BookRole.Rules, rules.role)
        assertNotNull(rules.sheet)
        assertEquals("2D6", rules.sheet!!.dice)
        assertEquals(8, rules.sheet!!.target)
    }

    @Test fun librarySearchFindsTitleChunkAndLoreEntry() {
        val mod = Book("b1", BookRole.Module, BookKind.Text, "寒潮灯塔", "## 码头\n守塔人老周在雾夜留下黄铜钥匙。")
        val story = Book("b2", BookRole.Story, BookKind.Lorebook, "港口志", entries = listOf(LoreEntry("e1", "黑礁灯塔", listOf("灯塔", "黑礁"), content = "建于1908年的孤岛灯塔。")))
        val hits = LibrarySearch.search(listOf(mod, story), "灯塔")
        assertTrue(hits.any { it.bookId == "b1" && it.heading == "标题命中" })
        assertTrue(hits.any { it.bookId == "b2" && it.heading == "黑礁灯塔" })
    }

    @Test fun onlineSearchParsersAndConfigWork() {
        val wiki = OnlineSearchClient.parseMediaWiki("""{"query":{"search":[{"title":"克苏鲁神话","snippet":"<span>洛夫克拉夫特</span>"}]}}""", OnlineSource.WikiZh, "zh")
        assertEquals("克苏鲁神话", wiki.single().title)
        assertEquals("洛夫克拉夫特", wiki.single().snippet)

        val extract = OnlineSearchClient.parseWikiExtract("""{"query":{"pages":{"1":{"extract":"完整词条正文"}}}}""")
        assertEquals("完整词条正文", extract)

        val open5e = OnlineSearchClient.parseOpen5e("""{"results":[{"name":"Fireball","route":"/v1/spells/","text":"A bright streak","document__title":"SRD"}]}""")
        assertEquals("Fireball", open5e.single().title)
        assertTrue(open5e.single().detail.contains("A bright streak"))

        val open5eV2 = OnlineSearchClient.parseOpen5e("""{"results":[{"object_pk":"srd-2024_fireball","object_name":"Fireball","object_model":"Spell","route":"v2/spells/","document":{"name":"SRD 5.2"},"text":"A fiery explosion."}]}""")
        assertEquals("Fireball", open5eV2.single().title)
        assertEquals("https://api.open5e.com/v2/spells/srd-2024_fireball/", open5eV2.single().url)
        assertTrue(open5eV2.single().snippet.contains("SRD 5.2"))
        assertTrue(OnlineSearchClient.open5eSearchUrl("fireball").contains("/v2/search/?query=fireball"))
        assertTrue(OnlineSearchClient.wikiExtractUrl("zh", "克苏鲁神话").contains("redirects=1&variant=zh-cn"))

        val srd = OnlineSearchClient.parseDnd5eList("""{"results":[{"name":"Goblin","url":"/api/2014/monsters/goblin"}]}""", "monsters")
        assertEquals("https://www.dnd5eapi.co/api/2014/monsters/goblin", srd.single().url)

        val ddg = OnlineSearchClient.parseDdg("""{"Heading":"Cthulhu","AbstractText":"Cosmic entity","AbstractURL":"https://example.com","RelatedTopics":[{"Text":"R'lyeh - Sunken city","FirstURL":"https://example.com/rlyeh"}]}""")
        assertEquals(2, ddg.size)

        val sx = OnlineSearchClient.parseSearxng("""{"results":[{"title":"结果1","content":"摘要1","url":"https://a.test"}]}""")
        assertEquals("结果1", sx.single().title)

        val tv = OnlineSearchClient.parseTavily("""{"results":[{"title":"Tav1","content":"Body1","url":"https://b.test"}]}""")
        assertEquals("Tav1", tv.single().title)

        val sp = OnlineSearchClient.parseSerper("""{"organic":[{"title":"Serp1","snippet":"Snip1","link":"https://c.test"}]}""")
        assertEquals("Serp1", sp.single().title)

        val bc = OnlineSearchClient.parseBocha("""{"data":{"webPages":{"value":[{"name":"博查1","summary":"中文摘要","url":"https://d.test"}]}}}""")
        assertEquals("博查1", bc.single().title)

        val book = OnlineSearchClient.toBook(open5e.single(), BookRole.Rules)
        assertEquals(RuleSystem.Dnd5e, book.system)
        assertFalse(WebSearchConfig().ready)
        assertTrue(WebSearchConfig(provider = "searxng", baseUrl = "https://sx.local").ready)
        assertTrue(WebSearchConfig(provider = "tavily", apiKey = "k").ready)
        assertEquals("", json.decodeFromString<Prefs>("{}").searchProvider)
    }
}
