package com.aicoc.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aicoc.core.Character
import com.aicoc.core.engine.CardPatchResult
import com.aicoc.core.engine.CardPatcher
import com.aicoc.core.engine.PatchLock
import com.aicoc.core.engine.Role

/** 已有角色卡的 AI 局部修改页：稀疏补丁 + 硬锁开关 + 差异预览，应用后仍需手动保存。 */
class CardPatchScreen(
    app: AppModel,
    private val current: Character,
    private val onApply: (Character) -> Unit,
) : Screen(app) {
    override val title = "AI 修改：${current.name}"
    private var instruction by mutableStateOf("")
    private val locks = mutableStateListOf<PatchLock>()
    private var preview by mutableStateOf<CardPatchResult?>(null)

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Content(pad: PaddingValues) = Body(pad, 12.dp) {
        item("input") {
            Panel("修改要求") {
                Muted("只输出需要改动的字段，未提及的属性、技能与背景保持不变。结果会先预览差异，应用后仍需点右上角“保存”才写入存档。")
                Field("想怎么改", instruction, placeholder = "例如：把背景改成上海报社记者，加摄影 55 和左轮手枪，其他不动", max = 1500, lines = 3) { instruction = it }
                Strong("硬锁定（代码层拦截，模型改了也会跳过）")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (lock in PatchLock.entries) {
                        val on = lock in locks
                        FilterChip(
                            selected = on,
                            onClick = { if (on) locks.remove(lock) else locks.add(lock) },
                            label = { Text(lock.label) },
                        )
                    }
                }
                Btn("生成修改预览", Look.Primary, Icons.Sparkle, Modifier.fillMaxWidth(), "AI 正在生成补丁…") {
                    preview = CardPatcher.patch({ services.chat(Role.Kp, it) }, current, instruction, locks.toSet())
                }
            }
        }
        val res = preview
        if (res != null) {
            item("summary") {
                Panel("变更预览") {
                    Text(res.summary, style = MaterialTheme.typography.titleMediumEmphasized)
                    if (res.warnings.isNotEmpty()) {
                        Note {
                            for (w in res.warnings) Text("• $w", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (res.changes.isEmpty()) {
                        Muted("没有产生实际字段变化。")
                    } else {
                        SelectionContainer {
                            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (ch in res.changes) {
                                    Tile {
                                        Strong(ch.label)
                                        Muted("旧：${ch.before}")
                                        Text("新：${ch.after}", style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                    Buttons {
                        if (res.changes.isNotEmpty()) {
                            PlainBtn("应用到编辑区", Look.Primary, icon = Icons.Save) {
                                onApply(res.updated)
                                app.say("已应用 ${res.changes.size} 项修改，请核对后点“保存”")
                                app.close(this@CardPatchScreen)
                            }
                        }
                        PlainBtn("丢弃预览") { preview = null }
                    }
                }
            }
        }
    }
}
