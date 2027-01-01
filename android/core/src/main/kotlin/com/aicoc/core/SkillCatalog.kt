package com.aicoc.core

import kotlinx.serialization.Serializable

/** 自定义或补充技能/专精的绑定属性与描述（与旧存档兼容）。 */
@Serializable
data class SkillMeta(
    /** 绑定的属性名：CoC7 用 STR/CON/SIZ/DEX/APP/INT/POW/EDU；RPG 用属性中文名 */
    val attr: String = "",
    val note: String = "",
    /** CoC7 自定义专精初始值；为空时按规则默认 */
    val base: Int? = null,
)

data class SkillInfo(val cat: String, val desc: String)

data class SkillPreset(val name: String, val group: String = "", val attr: String = "", val desc: String = "")

/** 全量技能与专精的分类、描述与属性绑定目录（数据来自 skill-desc.json）。 */
object SkillCatalog {
    @Serializable
    private data class RawEntry(val cat: String = "其他", val desc: String = "")

    private val table: Map<String, Map<String, SkillInfo>> by lazy {
        val root = json.decodeFromString<Map<String, Map<String, RawEntry>>>(GameData.text("skill-desc.json"))
        root.mapValues { (_, entries) -> entries.mapValues { (_, v) -> SkillInfo(v.cat, v.desc) } }
    }

    private fun keyOf(system: RuleSystem): String = when (system) {
        RuleSystem.Coc7 -> "coc7"
        RuleSystem.Dnd5e -> "dnd5e"
        RuleSystem.Cpred -> "cpred"
        RuleSystem.Custom -> "custom"
    }

    fun info(system: RuleSystem, name: String): SkillInfo? {
        val m = table[keyOf(system)] ?: return null
        return m[name] ?: m[name.substringBefore(':')]
    }

    fun category(c: Character, name: String): String {
        val custom = c.skillMeta?.get(name)
        if (custom != null && custom.attr.isNotBlank() && c.system != RuleSystem.Coc7) return custom.attr
        return info(c.system, name)?.cat ?: if (name in (c.skillMeta?.keys.orEmpty())) "自定义" else "其他"
    }

    fun boundAttr(c: Character, name: String): String {
        val custom = c.skillMeta?.get(name)?.attr.orEmpty().trim()
        if (custom.isNotEmpty()) return custom
        return when (c.system) {
            RuleSystem.Coc7 -> when {
                name == "闪避" -> "DEX"
                name == "母语" -> "EDU"
                else -> ""
            }
            RuleSystem.Dnd5e, RuleSystem.Cpred -> {
                val def = RpgSystem.of(c.system)
                (def.skills[name] ?: def.skills[name.substringBefore(':')]).let { it?.stat.orEmpty() }
            }
            RuleSystem.Custom -> ""
        }
    }

    fun desc(c: Character, name: String): String {
        val custom = c.skillMeta?.get(name)?.note.orEmpty().trim()
        if (custom.isNotEmpty()) return custom
        return info(c.system, name)?.desc.orEmpty()
    }

    /** 按规则返回全量已知技能名（含 CoC7 专精基准项）。 */
    fun allNames(c: Character): List<String> = when (c.system) {
        RuleSystem.Coc7 -> (Skills.all + GameData.rules.specialBase.keys + c.skills.keys + c.skillMeta?.keys.orEmpty()).distinct()
        RuleSystem.Dnd5e, RuleSystem.Cpred -> (RpgSystem.of(c.system).skills.keys + c.rpg?.skills?.keys.orEmpty() + c.skillMeta?.keys.orEmpty()).distinct()
        RuleSystem.Custom -> (c.rpg?.skills?.keys.orEmpty() + c.skillMeta?.keys.orEmpty()).distinct()
    }

    /** CoC7 可选专精大类。 */
    fun cocGroups(): List<String> = GameData.rules.skillGroups.keys.toList()

    /** RPG 专精/熟练项的常用分类前缀。 */
    fun rpgGroups(system: RuleSystem): List<String> = when (system) {
        RuleSystem.Dnd5e -> listOf("工具", "语言", "游戏", "乐器", "载具", "武器", "自定义")
        RuleSystem.Cpred -> listOf("语言", "本地专家", "科学", "武术", "演奏乐器", "自定义")
        else -> listOf("自定义")
    }

    /** 常用专精下拉预设（含默认绑定属性与说明）。 */
    fun presets(system: RuleSystem, group: String): List<SkillPreset> = when (system) {
        RuleSystem.Coc7 -> when (group) {
            "技艺" -> listOf(
                SkillPreset("技艺:摄影", group, "INT", "拍摄、构图、暗房冲印与识别照片篡改。"),
                SkillPreset("技艺:绘画", group, "DEX", "素描、油画、临摹指纹或还原人物肖像。"),
                SkillPreset("技艺:表演", group, "APP", "舞台演出、假扮神态与情绪感染力。"),
                SkillPreset("技艺:文学", group, "EDU", "写作、文风辨伪、书信起草与史料修辞。"),
                SkillPreset("技艺:音乐", group, "INT", "演奏乐器、识谱辨音与音乐史鉴赏。"),
                SkillPreset("技艺:烹饪", group, "INT", "料理、辨识食材变质与察觉异常气味。"),
                SkillPreset("技艺:技术制图", group, "EDU", "绘制与判读建筑蓝图、机械图纸与平面结构。"),
                SkillPreset("技艺:书法", group, "DEX", "辨识笔迹、临摹字迹与传统文书缮写。"),
                SkillPreset("技艺:耕作", group, "STR", "农耕、判断作物病害与农村劳作常识。"),
            )
            "科学" -> listOf(
                SkillPreset("科学:化学", group, "EDU", "分析试剂、毒药、火药与未知残留物成分。"),
                SkillPreset("科学:生物学", group, "EDU", "解剖分析、辨识异常生物样本与生理结构。"),
                SkillPreset("科学:物理学", group, "EDU", "力学、电磁、光学与异常能量现象推演。"),
                SkillPreset("科学:药学", group, "EDU", "配制、鉴别药物剂量与毒理反应。"),
                SkillPreset("科学:工程学", group, "EDU", "评估桥梁、楼宇、机关承重与结构弱点。"),
                SkillPreset("科学:地质学", group, "EDU", "判断岩层、矿脉、洞穴走向与地壳异常。"),
                SkillPreset("科学:天文学", group, "EDU", "星象观测、历法推算与夜空异常定位。"),
                SkillPreset("科学:数学", group, "EDU", "推导、密码分析、弹道或几何异象计算。"),
                SkillPreset("科学:法医学", group, "EDU", "现场取证、死亡时间推断与伤痕分析。"),
                SkillPreset("科学:密码学", group, "INT", "分析加密文本、密文频率与隐藏信息。"),
            )
            "外语" -> listOf(
                SkillPreset("外语:英语", group, "EDU", "英语听说读写与文献翻译。"),
                SkillPreset("外语:法语", group, "EDU", "法语听说读写与文献翻译。"),
                SkillPreset("外语:德语", group, "EDU", "德语听说读写与学术文献翻译。"),
                SkillPreset("外语:日语", group, "EDU", "日语听说读写与地方资料翻译。"),
                SkillPreset("外语:拉丁语", group, "EDU", "阅读中世纪典籍、教会文书与古代碑铭。"),
                SkillPreset("外语:俄语", group, "EDU", "俄语听说读写与文件翻译。"),
                SkillPreset("外语:西班牙语", group, "EDU", "西班牙语听说读写与航海资料翻译。"),
                SkillPreset("外语:阿拉伯语", group, "EDU", "阿拉伯语听说读写与古老文献研读。"),
                SkillPreset("外语:古希腊语", group, "EDU", "释读古希腊神话残卷与石刻。"),
            )
            "生存" -> listOf(
                SkillPreset("生存:森林", group, "INT", "林地辨向、搭庇护所、寻水觅食。"),
                SkillPreset("生存:海洋", group, "INT", "海上求生、判断风浪潮汐与救生艇操舵。"),
                SkillPreset("生存:荒漠", group, "INT", "防脱水、寻绿洲与应对沙暴酷热。"),
                SkillPreset("生存:雪原", group, "INT", "防冻伤、辨认冰缝与雪地扎营。"),
                SkillPreset("生存:山地", group, "INT", "高原行进、避落石与陡坡露营。"),
                SkillPreset("生存:城市", group, "INT", "街巷隐匿、寻找廉价食宿与地下渠道。"),
            )
            "驾驶" -> listOf(
                SkillPreset("驾驶:船", group, "DEX", "操控帆船、汽艇或大型船只避礁泊岸。"),
                SkillPreset("驾驶:飞行器", group, "DEX", "驾驶固定翼飞机、水上飞机或飞艇。"),
                SkillPreset("驾驶:摩托车", group, "DEX", "骑乘摩托车追逐、压弯与复杂路面通行。"),
            )
            "学识" -> listOf(
                SkillPreset("学识:民俗学", group, "EDU", "掌握地方传说、忌讳仪式与口述史。"),
                SkillPreset("学识:炼金术", group, "EDU", "解读古代炼金手稿与象征符号。"),
                SkillPreset("学识:梦境学识", group, "POW", "辨识异梦征兆与潜意识幻象规律。"),
                SkillPreset("学识:死灵学", group, "EDU", "了解各时代葬俗、遗物与禁忌文献。"),
            )
            "格斗" -> listOf(
                SkillPreset("格斗:剑", group, "DEX", "刺剑、佩剑、长剑或军刀的劈砍与格挡。"),
                SkillPreset("格斗:斧", group, "STR", "手斧、消防斧或战斧的近身劈击。"),
                SkillPreset("格斗:矛", group, "DEX", "长矛、鱼叉或刺刀的远距突刺与拒敌。"),
                SkillPreset("格斗:鞭", group, "DEX", "长鞭挥击、缴械或缠绕目标肢体。"),
                SkillPreset("格斗:链锯", group, "STR", "操控链锯作为近战或破拆武器。"),
                SkillPreset("格斗:连枷", group, "STR", "使用双节棍、流星锤等软兵器的甩击。"),
                SkillPreset("格斗:绞索", group, "DEX", "用绳索、钢丝从后方实施勒颈压制。"),
            )
            "射击" -> listOf(
                SkillPreset("射击:冲锋枪", group, "DEX", "控制冲锋枪的点射、连发与后坐力。"),
                SkillPreset("射击:机枪", group, "DEX", "操控轻重机枪进行火力压制与扫射。"),
                SkillPreset("射击:弓", group, "DEX", "使用长弓、反曲弓或弩进行无声远程射击。"),
                SkillPreset("射击:重武器", group, "DEX", "使用火箭筒、反坦克枪等重型单兵武器。"),
                SkillPreset("射击:火焰喷射器", group, "DEX", "操作火焰喷射器喷射燃烧射流并防止反噬。"),
            )
            else -> emptyList()
        }
        RuleSystem.Dnd5e -> when (group) {
            "工具" -> listOf(
                SkillPreset("盗贼工具", group, "敏捷", "撬锁、拆除陷阱与精密破坏锁具。"),
                SkillPreset("草药工具", group, "感知", "辨识草药、配制治疗药水与抗毒剂。"),
                SkillPreset("炼金工具", group, "智力", "调配炼金火、强酸、烟雾与化学试剂。"),
                SkillPreset("铁匠工具", group, "力量", "锻造、修补金属武器与护甲。"),
                SkillPreset("易容工具", group, "魅力", "伪装外貌、年龄、种族特征与伤口。"),
                SkillPreset("毒药工具", group, "智力", "提取、辨识与安全涂抹各类毒药。"),
                SkillPreset("修补工具", group, "智力", "修理日常器具、发条机关与破损装备。"),
                SkillPreset("制图工具", group, "感知", "绘制地形图、地下城平面与测算距离。"),
            )
            "语言" -> listOf(
                SkillPreset("语言:精灵语", group, "智力", "流畅听说读写精灵语与古代诗歌。"),
                SkillPreset("语言:矮人语", group, "智力", "读写矮人如尼铭文与矿业记录。"),
                SkillPreset("语言:龙语", group, "智力", "奥术典籍与巨龙常用的古老语言。"),
                SkillPreset("语言:深渊语", group, "智力", "恶魔使用的混乱语言。"),
                SkillPreset("语言:炼狱语", group, "智力", "魔鬼契约与九层地狱通用语。"),
                SkillPreset("语言:盗贼黑话", group, "智力", "地下行会暗语、手势与标记暗号。"),
            )
            "游戏" -> listOf(
                SkillPreset("赌具:扑克/纸牌", group, "感知", "参与牌局、识破老千与观察对手心理。"),
                SkillPreset("赌具:骰子", group, "敏捷", "掷骰赌局与手法控制。"),
                SkillPreset("赌具:龙棋", group, "智力", "策略棋局、博弈推理与结交名士。"),
            )
            "乐器" -> listOf(
                SkillPreset("乐器:鲁特琴", group, "魅力", "宫廷与酒馆常见的弦乐演奏。"),
                SkillPreset("乐器:长笛", group, "魅力", "轻盈便携的管乐演奏。"),
                SkillPreset("乐器:战鼓", group, "魅力", "行军鼓点与仪式伴奏。"),
            )
            "载具" -> listOf(
                SkillPreset("载具:陆地", group, "敏捷", "驾驶马车、战车或驮兽车队。"),
                SkillPreset("载具:水运", group, "感知", "操控帆船、桨船与河道驳船。"),
            )
            else -> emptyList()
        }
        RuleSystem.Cpred -> when (group) {
            "语言" -> listOf(
                SkillPreset("语言:日语", group, "智力", "街头、荒坂体系与霓虹标识常见语言。"),
                SkillPreset("语言:英语", group, "智力", "夜之城通用商业与网络语言。"),
                SkillPreset("语言:西班牙语", group, "智力", "帮派与海伍德地区常用语言。"),
                SkillPreset("语言:俄语", group, "智力", "黑市军火与东欧势力常用语言。"),
                SkillPreset("语言:粤语", group, "智力", "唐人街与远东货运网络常用语言。"),
            )
            "本地专家" -> listOf(
                SkillPreset("本地专家:市中心", group, "智力", "熟悉公司广场、行政设施与安保巡逻。"),
                SkillPreset("本地专家:沃森区", group, "智力", "熟悉北区工业巷弄、小诊所与地下交易。"),
                SkillPreset("本地专家:海伍德", group, "智力", "熟悉本地帮派地盘、安全屋与消息源。"),
                SkillPreset("本地专家:太平洋区", group, "智力", "熟悉废弃度假区与无人管控地带。"),
            )
            "科学" -> listOf(
                SkillPreset("科学:化学", group, "智力", "毒品、炸药成分与生化污染分析。"),
                SkillPreset("科学:生物", group, "智力", "基因改造、生物芯片与毒理分析。"),
                SkillPreset("科学:物理", group, "智力", "电磁、辐射与武器弹道工程推演。"),
            )
            "武术" -> listOf(
                SkillPreset("武术:合气道", group, "灵巧", "偏重借力反制、缴械与防守摔投。"),
                SkillPreset("武术:空手道", group, "灵巧", "强力击打与碎甲爆发连击。"),
                SkillPreset("武术:跆拳道", group, "灵巧", "高速踢击与灵活位移。"),
            )
            else -> emptyList()
        }
        RuleSystem.Custom -> emptyList()
    }

    /** 根据 CoC7 / RPG 大类返回推荐默认绑定属性。 */
    fun defaultAttr(system: RuleSystem, group: String): String = when (system) {
        RuleSystem.Coc7 -> when (group) {
            "科学", "外语", "学识" -> "EDU"
            "生存" -> "INT"
            "驾驶", "格斗", "射击" -> "DEX"
            "技艺" -> "INT"
            else -> ""
        }
        RuleSystem.Dnd5e -> when (group) {
            "工具" -> "敏捷"
            "语言" -> "智力"
            "乐器" -> "魅力"
            else -> ""
        }
        RuleSystem.Cpred -> when (group) {
            "语言", "本地专家", "科学" -> "智力"
            "武术" -> "灵巧"
            "演奏乐器" -> "技术"
            else -> ""
        }
        RuleSystem.Custom -> ""
    }

    fun attrChoices(c: Character): List<Pair<String, String>> = when (c.system) {
        RuleSystem.Coc7 -> listOf("" to "不绑定") + Attr.entries.map { it.name to Rules.name(it) }
        RuleSystem.Dnd5e, RuleSystem.Cpred -> listOf("" to "默认/不绑定") + RpgSystem.of(c.system).stats.map { it to it }
        RuleSystem.Custom -> listOf("" to "不绑定") + c.rpg?.stats?.keys.orEmpty().map { it to it }
    }
}
