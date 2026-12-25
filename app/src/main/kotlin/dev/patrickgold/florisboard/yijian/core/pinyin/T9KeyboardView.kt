/*
 * Copyright (C) 2026 The yijian Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.yijian.core.pinyin

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.window.Popup
import dev.patrickgold.florisboard.ime.editor.ImeOptions
import dev.patrickgold.florisboard.ime.keyboard.FlorisImeSizing
import dev.patrickgold.florisboard.ime.keyboard3.ImeActions
import dev.patrickgold.florisboard.ime.keyboard3.ImeIcons
import dev.patrickgold.florisboard.ime.keyboard3.LocalImeController
import dev.patrickgold.florisboard.ime.keyboard3.interaction.InteractionKind
import dev.patrickgold.florisboard.ime.keyboard3.interaction.LocalInteractionController
import dev.patrickgold.florisboard.ime.keyboard3.ui.Icon3
import dev.patrickgold.florisboard.ime.theme.FlorisImeUi
import dev.patrickgold.florisboard.ime.theme.ImeUiAttrs
import dev.patrickgold.florisboard.ime.theme.putAttr
import dev.patrickgold.florisboard.ime.window.LocalWindowController
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.florisboard.lib.snygg.SnyggQueryAttributes
import org.florisboard.lib.snygg.SnyggSelector
import org.florisboard.lib.snygg.ui.SnyggBox
import org.florisboard.lib.snygg.ui.SnyggText
import org.k3lp.lib.text.K3Descriptor
import org.k3lp.lib.text.asK3String
import kotlin.math.abs

private val QUICK_ZH_PUNCTUATIONS = listOf(
    "，", "。", "？", "！", "、", "：", "；", "“", "”", "…", "~", "（", "）", "—",
)

private val NUMERIC_SIDE_SYMBOLS = listOf(
    "+", "-", "*", "/", "=", ":", "%", "@", "#", "_", "(", ")",
)

private val SYMBOLS_COMMON = listOf(
    "，", "。", "？", "！", "、", "：",
    "；", "“", "”", "‘", "’", "…",
    "（", "）", "《", "》", "【", "】",
    "—", "～", "·", "￥", "@", "#",
    "%", "&", "*", "+", "-", "=",
    "/", "\\", "|", "^", "`", "_",
)

private val SYMBOLS_ENGLISH = listOf(
    ",", ".", "?", "!", ":", ";",
    "'", "\"", "(", ")", "[", "]",
    "{", "}", "<", ">", "@", "#",
    "$", "%", "^", "&", "*", "-",
    "_", "+", "=", "/", "\\", "|",
    "~", "`", "...", "--", "->", "=>",
)

private val SYMBOLS_MATH = listOf(
    "+", "-", "×", "÷", "=", "≠",
    "≈", "≤", "≥", "±", "%", "‰",
    "°", "℃", "℉", "∞", "√", "∑",
    "π", "α", "β", "γ", "Δ", "Ω",
    "²", "³", "½", "¼", "¾", "€",
    "£", "$", "¥", "→", "←", "↑",
)

private val SYMBOLS_EMOJI = listOf(
    "😀", "😂", "🥹", "😊", "🥰", "😍",
    "🤔", "😅", "😭", "😮", "😎", "🥳",
    "👍", "👎", "👏", "🙏", "🤝", "👌",
    "❤️", "🔥", "✨", "🎉", "💯", "🌹",
    "☕", "🍵", "🍜", "🎂", "🌟", "🌈",
    "(^_^)", "(T_T)", "(>_<)", "(*_*)", "(-_-;)", "ヽ(^o^)丿",
)

private val T9_KEY_SPECS = listOf(
    T9KeySpec('1', "@#.", "分词", listOf("1", "@", ".", "/", "_")),
    T9KeySpec('2', "ABC", "ABC", listOf("2", "a", "b", "c")),
    T9KeySpec('3', "DEF", "DEF", listOf("3", "d", "e", "f")),
    T9KeySpec('4', "GHI", "GHI", listOf("4", "g", "h", "i")),
    T9KeySpec('5', "JKL", "JKL", listOf("5", "j", "k", "l")),
    T9KeySpec('6', "MNO", "MNO", listOf("6", "m", "n", "o")),
    T9KeySpec('7', "PQRS", "PQRS", listOf("7", "p", "q", "r", "s")),
    T9KeySpec('8', "TUV", "TUV", listOf("8", "t", "u", "v")),
    T9KeySpec('9', "WXYZ", "WXYZ", listOf("9", "w", "x", "y", "z")),
)

private data class T9KeySpec(
    val digit: Char,
    val idleLabel: String,
    val composingLabel: String,
    val longPressOptions: List<String>,
)

/**
 * Doubao / Sogou-style 9-key (T9) Chinese keyboard.
 *
 * Geometry matches FlorisBoard's 4-row keyboard height exactly (`keyboardRowBaseHeight * 4`)
 * and renders every key via Snygg tokens so it adapts natively to Day, Night, Pure Night,
 * Borderless, and Material You themes.
 */
@Composable
fun T9KeyboardView(
    modifier: Modifier = Modifier,
) {
    val imeController = LocalImeController.current
    val windowController = LocalWindowController.current
    val interactionController = LocalInteractionController.current

    val density = LocalDensity.current
    val imeState by imeController.activeState.collectAsState()
    val windowSpec by windowController.activeWindowSpec.collectAsState()
    val touchModelOptions by imeController.activeTouchModelOptions.collectAsState()
    val subMode by imeController.pinyin.subMode.collectAsState()

    val rowBaseHeight = FlorisImeSizing.keyboardRowBaseHeight
    val keyMarginH = windowSpec.keyMarginH
    val keyMarginV = windowSpec.keyMarginV
    val showTranslationKey = touchModelOptions.showTranslationKey
    val isIncognito = imeState.flags.isIncognitoMode
    val enterLabel = remember(imeState.editor.info) {
        val info = imeState.editor.info
        if (info.imeOptions.flagNoEnterAction || info.inputAttributes.flagTextMultiLine) {
            "换行"
        } else {
            when (info.imeOptions.action) {
                ImeOptions.Action.SEND -> "发送"
                ImeOptions.Action.SEARCH -> "搜索"
                ImeOptions.Action.GO -> "前往"
                ImeOptions.Action.DONE -> "完成"
                ImeOptions.Action.NEXT -> "下一项"
                ImeOptions.Action.PREVIOUS -> "上一项"
                else -> "换行"
            }
        }
    }

    val emitDirect: (String) -> Unit = { text ->
        imeController.updateStateBlocking {
            imeController.pinyin.clearPredictions()
            emitTextDirect(text.asK3String())
        }
    }
    val emitBackspace: () -> Unit = {
        imeController.updateStateBlocking { emitBackspace() }
    }
    val emitEnter: () -> Unit = {
        imeController.updateStateBlocking { emitEnter() }
    }
    val emitSpace: () -> Unit = {
        imeController.updateStateBlocking {
            if (!imeController.pinyin.onSpace(this, isIncognito)) {
                imeController.pinyin.clearPredictions()
                emitTextDirect(" ".asK3String())
            }
        }
    }
    val toggleEnglish: () -> Unit = {
        imeController.updateStateBlocking {
            emitDescriptor(ImeActions.TogglePinyin)
        }
    }

    // Match ImeKeyboardBox.kt's exact rounded pixel height so Row 4 sits on the identical Y pixels.
    Box(
        modifier = modifier
            .fillMaxWidth()
            .layout { measurable, constraints ->
                val effConstraints = Constraints.fixed(
                    width = constraints.maxWidth,
                    height = with(density) { (rowBaseHeight * 4).roundToPx() },
                )
                val placeable = measurable.measure(effConstraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
    ) {
        when (subMode) {
            T9SubMode.PINYIN -> T9MainGrid(
                keyMarginH = keyMarginH,
                keyMarginV = keyMarginV,
                showTranslationKey = showTranslationKey,
                enterLabel = enterLabel,
                onDirectText = emitDirect,
                onBackspace = emitBackspace,
                onEnter = emitEnter,
                onSpace = emitSpace,
                onToggleEnglish = toggleEnglish,
                onFeedback = { kind -> interactionController.performFeedback(kind) },
            )

            T9SubMode.NUMERIC -> T9NumericGrid(
                keyMarginH = keyMarginH,
                keyMarginV = keyMarginV,
                enterLabel = enterLabel,
                onDirectText = emitDirect,
                onBackspace = emitBackspace,
                onEnter = emitEnter,
                onFeedback = { kind -> interactionController.performFeedback(kind) },
            )

            T9SubMode.SYMBOLS -> T9SymbolPanel(
                keyMarginH = keyMarginH,
                keyMarginV = keyMarginV,
                onCommitSymbol = { sym ->
                    imeController.recordRecentSymbol(sym)
                    imeController.emitSmartPunctuation(sym)
                    if (!imeController.pinyin.symbolLock.value) {
                        imeController.pinyin.setSubMode(T9SubMode.PINYIN)
                    }
                },
                onBackspace = emitBackspace,
                onFeedback = { kind -> interactionController.performFeedback(kind) },
            )

            T9SubMode.CANDIDATES_EXPANDED -> T9ExpandedCandidatesPanel(
                keyMarginH = keyMarginH,
                keyMarginV = keyMarginV,
                isIncognito = isIncognito,
                onBackspace = emitBackspace,
                onFeedback = { kind -> interactionController.performFeedback(kind) },
            )
        }
    }
}

/**
 * Places a T9 key using the EXACT same normalized-fraction + pixel-rounding formula as
 * `ImeKeyboardBox.kt` so shared bottom-row keys align to 0.0 px between QWERTY and 9-key.
 */
private fun Modifier.t9KeyBounds(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    keyMarginHPx: Float,
    keyMarginVPx: Float,
): Modifier = this.layout { measurable, constraints ->
    val effWidth = (constraints.maxWidth * w - 2f * keyMarginHPx).fastRoundToInt().coerceAtLeast(1)
    val effHeight = (constraints.maxHeight * h - 2f * keyMarginVPx).fastRoundToInt().coerceAtLeast(1)
    val placeable = measurable.measure(Constraints.fixed(effWidth, effHeight))
    val offset = IntOffset(
        x = (constraints.maxWidth * x + keyMarginHPx).fastRoundToInt(),
        y = (constraints.maxHeight * y + keyMarginVPx).fastRoundToInt(),
    )
    layout(placeable.width, placeable.height) { placeable.place(offset) }
}

/**
 * Main 9-key (T9) layout with a 100% pixel-aligned Row 4 matching QWERTY (`qwertz.xml`):
 * - Rows 1–3 (`y = 0.00..0.75`):
 *   - Left sidebar (`x = 0.00..0.16`): dynamic punctuation (idle) ↔ ranked pinyin syllables (composing)
 *   - Center 3×3 (`x = 0.16..0.85`): 1(分词/@#.) 2(ABC) 3(DEF) / 4(GHI) 5(JKL) 6(MNO) / 7(PQRS) 8(TUV) 9(WXYZ)
 *   - Right col (`x = 0.85..1.00`): R1=⌫, R2=重输/，, R3=英文(composing)/26键(idle)
 * - Row 4 (`y = 0.75..1.00`) — exact 10-unit fractions matching `qwertz.xml`:
 *   - `符` [0.00, 0.10] | `123` [0.10, 0.20] | `中/英` [0.20, 0.31] |
 *     `空格` [0.31, 0.65 or 0.775] | `。` [0.65, 0.75 or 0.775, 0.875] |
 *     `换行` [0.75, 0.875 or 0.875, 1.00] | `译` [0.875, 1.00] (when enabled)
 */
@Composable
private fun T9MainGrid(
    keyMarginH: Dp,
    keyMarginV: Dp,
    showTranslationKey: Boolean,
    enterLabel: String,
    onDirectText: (String) -> Unit,
    onBackspace: () -> Unit,
    onEnter: () -> Unit,
    onSpace: () -> Unit,
    onToggleEnglish: () -> Unit,
    onFeedback: (InteractionKind) -> Unit,
) {
    val density = LocalDensity.current
    val imeController = LocalImeController.current
    val rawDigits by imeController.pinyin.rawDigits.collectAsState()
    val leadingSyllables by imeController.pinyin.leadingSyllables.collectAsState()
    val pinnedSyllables by imeController.pinyin.pinnedSyllables.collectAsState()
    val isRecording = imeController.recorder.isRecording
    val isComposing = rawDigits.isNotEmpty()

    val keyMarginHPx = with(density) { keyMarginH.toPx() }
    val keyMarginVPx = with(density) { keyMarginV.toPx() }

    val primaryAttrs: SnyggQueryAttributes = remember {
        buildMap { putAttr(ImeUiAttrs.Output, ImeActions.Translate) }
    }
    val enterAttrs: SnyggQueryAttributes = remember {
        buildMap { putAttr(ImeUiAttrs.Output, ImeActions.Enter) }
    }

    val spaceW = if (showTranslationKey) 0.340f else 0.465f
    val periodX = 0.310f + spaceW
    val enterX = periodX + 0.100f

    Box(modifier = Modifier.fillMaxSize()) {
        // Left dynamic sidebar (Rows 1–3): smart punctuation (idle) or ranked pinyin syllables (composing)
        T9LeftSidebar(
            modifier = Modifier.t9KeyBounds(0.000f, 0.000f, 0.160f, 0.750f, keyMarginHPx, keyMarginVPx),
            isComposing = isComposing,
            syllables = leadingSyllables,
            hasPinned = pinnedSyllables.isNotEmpty(),
            onPickSyllable = { syl ->
                onFeedback(InteractionKind.KeyPress)
                imeController.pinyin.onPinSyllable(syl)
            },
            onResetPins = {
                onFeedback(InteractionKind.KeyPress)
                imeController.pinyin.onUnpinFrom(0)
            },
            onPickPunctuation = { punct ->
                onFeedback(InteractionKind.KeyPress)
                imeController.emitSmartPunctuation(punct)
            },
        )

        // Center 3×3 T9 keys (Rows 1–3, x = 0.160..0.850)
        for (rowIdx in 0..2) {
            for (colIdx in 0..2) {
                val spec = T9_KEY_SPECS[rowIdx * 3 + colIdx]
                T9DigitKey(
                    spec = spec,
                    isComposing = isComposing,
                    modifier = Modifier.t9KeyBounds(
                        x = 0.160f + colIdx * 0.230f,
                        y = rowIdx * 0.250f,
                        w = 0.230f,
                        h = 0.250f,
                        keyMarginHPx = keyMarginHPx,
                        keyMarginVPx = keyMarginVPx,
                    ),
                    onTap = {
                        if (spec.digit == '1') {
                            if (!imeController.pinyin.onT9Separator()) {
                                imeController.pinyin.setSubMode(T9SubMode.SYMBOLS)
                            }
                        } else {
                            imeController.pinyin.onT9Digit(spec.digit)
                        }
                    },
                    onDirectOutput = { text ->
                        if (isComposing) {
                            imeController.updateStateBlocking {
                                imeController.pinyin.onSpace(this, state.flags.isIncognitoMode)
                                emitTextDirect(text.asK3String())
                            }
                        } else {
                            onDirectText(text)
                        }
                    },
                    onFeedback = onFeedback,
                )
            }
        }

        // Right Column (Rows 1–3, x = 0.850..1.000 — exact same width 1.5 as QWERTY Backspace)
        T9BackspaceKey(
            modifier = Modifier.t9KeyBounds(0.850f, 0.000f, 0.150f, 0.250f, keyMarginHPx, keyMarginVPx),
            onBackspace = onBackspace,
            onSwipeLeftClear = {
                if (isComposing) {
                    imeController.pinyin.clear()
                } else {
                    imeController.deleteSentenceOrWordWithUndo()
                }
            },
            onFeedback = onFeedback,
        )

        T9ActionKey(
            label = if (isComposing) "重输" else "，",
            modifier = Modifier.t9KeyBounds(0.850f, 0.250f, 0.150f, 0.250f, keyMarginHPx, keyMarginVPx),
            isFunctional = true,
            fontSize = if (isComposing) 15.sp else 20.sp,
            onClick = {
                onFeedback(InteractionKind.KeyPress)
                if (isComposing) {
                    imeController.pinyin.clear()
                } else {
                    imeController.emitSmartPunctuation("，")
                }
            },
        )

        T9ActionKey(
            label = if (isComposing) "英文" else "26键",
            modifier = Modifier.t9KeyBounds(0.850f, 0.500f, 0.150f, 0.250f, keyMarginHPx, keyMarginVPx),
            isFunctional = true,
            fontSize = 15.sp,
            onClick = {
                onFeedback(InteractionKind.KeyPress)
                if (isComposing) {
                    onEnter()
                } else {
                    imeController.switchInputMode(chinese = true, useT9 = false)
                }
            },
        )

        // Row 4 (y = 0.750..1.000): PIXEL-, ICON-, AND FONT-ALIGNED with QWERTY (`qwertz.xml`)!
        T9ActionKey(
            label = "符",
            modifier = Modifier.t9KeyBounds(0.000f, 0.750f, 0.100f, 0.250f, keyMarginHPx, keyMarginVPx),
            isFunctional = true,
            fontSize = 15.sp,
            onClick = {
                onFeedback(InteractionKind.KeyPress)
                imeController.pinyin.setSubMode(T9SubMode.SYMBOLS)
            },
        )

        T9ActionKey(
            label = "123",
            modifier = Modifier.t9KeyBounds(0.100f, 0.750f, 0.100f, 0.250f, keyMarginHPx, keyMarginVPx),
            isFunctional = true,
            fontSize = 14.sp,
            onClick = {
                onFeedback(InteractionKind.KeyPress)
                imeController.pinyin.setSubMode(T9SubMode.NUMERIC)
            },
        )

        T9LangSwitchKey(
            modifier = Modifier.t9KeyBounds(0.200f, 0.750f, 0.110f, 0.250f, keyMarginHPx, keyMarginVPx),
            onTapToggle = {
                onFeedback(InteractionKind.KeyPress)
                onToggleEnglish()
            },
            onPickMode = { chinese, useT9 ->
                onFeedback(InteractionKind.KeyPress)
                imeController.switchInputMode(chinese = chinese, useT9 = useT9)
            },
            onFeedback = onFeedback,
        )

        T9SpaceKey(
            modifier = Modifier.t9KeyBounds(0.310f, 0.750f, spaceW, 0.250f, keyMarginHPx, keyMarginVPx),
            isComposing = isComposing,
            isRecording = isRecording,
            onTap = {
                onFeedback(InteractionKind.KeyPress)
                onSpace()
            },
            onCursorGlide = { steps ->
                onFeedback(InteractionKind.GestureSwipe)
                imeController.moveCursorBySteps(steps)
            },
            onVoiceStart = {
                onFeedback(InteractionKind.LongPress)
                imeController.voiceStart()
            },
            onVoiceRelease = { action ->
                when (action) {
                    VoiceReleaseAction.CANCEL -> imeController.voiceCancel()
                    VoiceReleaseAction.TRANSLATE -> imeController.voiceStopAndTranslate()
                    VoiceReleaseAction.DIRECT -> imeController.voiceStopDirect()
                }
            },
        )

        T9ActionKey(
            label = "。",
            modifier = Modifier.t9KeyBounds(periodX, 0.750f, 0.100f, 0.250f, keyMarginHPx, keyMarginVPx),
            isFunctional = true,
            fontSize = 20.sp,
            onClick = {
                onFeedback(InteractionKind.KeyPress)
                if (isComposing) {
                    imeController.updateStateBlocking {
                        imeController.pinyin.onSpace(this, state.flags.isIncognitoMode)
                    }
                    imeController.emitSmartPunctuation("。")
                } else {
                    imeController.emitSmartPunctuation("。")
                }
            },
        )

        T9ActionKey(
            label = enterLabel,
            modifier = Modifier.t9KeyBounds(enterX, 0.750f, 0.125f, 0.250f, keyMarginHPx, keyMarginVPx),
            attributes = enterAttrs,
            isFunctional = false,
            iconDescriptor = ImeIcons.Enter,
            onClick = {
                onFeedback(InteractionKind.KeyPress)
                onEnter()
            },
        )

        if (showTranslationKey) {
            T9ActionKey(
                label = "译",
                modifier = Modifier.t9KeyBounds(0.875f, 0.750f, 0.125f, 0.250f, keyMarginHPx, keyMarginVPx),
                attributes = primaryAttrs,
                isFunctional = false,
                iconDescriptor = ImeIcons.Translate,
                onClick = {
                    onFeedback(InteractionKind.KeyPress)
                    imeController.triggerTranslate()
                },
            )
        }
    }
}

private val T9CompactTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.Both,
    ),
)

/** Converts a physical Dp text size to Sp independent of Android's system fontScale. */
@Composable
private fun Dp.toFixedSp(): TextUnit {
    val density = LocalDensity.current
    return with(density) { (this@toFixedSp.value / fontScale).sp }
}

/**
 * Left vertical column spanning Rows 1–3:
 * shows quick punctuation when idle, and ranked valid pinyin syllables when composing.
 */
@Composable
private fun T9LeftSidebar(
    modifier: Modifier,
    isComposing: Boolean,
    syllables: List<String>,
    hasPinned: Boolean,
    onPickSyllable: (String) -> Unit,
    onResetPins: () -> Unit,
    onPickPunctuation: (String) -> Unit,
) {
    SnyggBox(
        elementName = FlorisImeUi.Key.elementName,
        selector = SnyggSelector.PRESSED,
        modifier = modifier,
    ) {
        val onSurface = LocalContentColor.current
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val rowHeight = (maxHeight / 4f).coerceAtLeast(30.dp)
            if (isComposing) {
                if (syllables.isEmpty() && hasPinned) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(onClick = onResetPins),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "重置",
                            color = onSurface.copy(alpha = 0.85f),
                            fontSize = 13.dp.toFixedSp(),
                            fontWeight = FontWeight.Medium,
                            style = T9CompactTextStyle,
                            maxLines = 1,
                        )
                    }
                } else {
                    val listState = rememberLazyListState()
                    // Always snap back to top when syllables change so top-ranked syllables
                    // (e.g. "dai", "da") are never hidden above an anchored item (like "e").
                    LaunchedEffect(syllables) {
                        listState.scrollToItem(0)
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        itemsIndexed(syllables, key = { _, s -> s }) { idx, syl ->
                            val isTop = idx == 0
                            val textSize = if (syl.length <= 4) 14.dp.toFixedSp() else 12.dp.toFixedSp()
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(rowHeight)
                                    .padding(horizontal = 3.dp, vertical = 2.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (isTop) onSurface.copy(alpha = 0.14f) else Color.Transparent,
                                    )
                                    .clickable { onPickSyllable(syl) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = syl,
                                    color = if (isTop) onSurface else onSurface.copy(alpha = 0.78f),
                                    fontSize = textSize,
                                    fontWeight = if (isTop) FontWeight.SemiBold else FontWeight.Normal,
                                    style = T9CompactTextStyle,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (!isTop) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.65f)
                                        .height(0.5.dp)
                                        .background(onSurface.copy(alpha = 0.10f)),
                                )
                            }
                        }
                    }
                }
            } else {
                val punctState = rememberLazyListState()
                LazyColumn(
                    state = punctState,
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    items(QUICK_ZH_PUNCTUATIONS, key = { it }) { punct ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowHeight)
                                .clickable { onPickPunctuation(punct) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = punct,
                                color = onSurface,
                                fontSize = 17.dp.toFixedSp(),
                                style = T9CompactTextStyle,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.65f)
                                .height(0.5.dp)
                                .background(onSurface.copy(alpha = 0.12f)),
                        )
                    }
                }
            }
        }
    }
}

/**
 * A 9-key digit+letters button supporting:
 * - Tap: T9 digit (`2`–`9`) or separator (`1`)
 * - Swipe up: instant numeric digit (`1`–`9`) — signature Sogou/Doubao gesture!
 * - Long press: popup selector for exact digit or letter (`2`, `a`, `b`, `c`)
 */
@Composable
private fun T9DigitKey(
    spec: T9KeySpec,
    isComposing: Boolean,
    modifier: Modifier,
    onTap: () -> Unit,
    onDirectOutput: (String) -> Unit,
    onFeedback: (InteractionKind) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val swipeUpThresholdPx = with(density) { 26.dp.toPx() }
    val popupOptionStepPx = with(density) { 40.dp.toPx() }

    val onTapState by rememberUpdatedState(onTap)
    val onDirectState by rememberUpdatedState(onDirectOutput)
    val onFeedbackState by rememberUpdatedState(onFeedback)

    var pressed by remember { mutableStateOf(false) }
    var swipeUpActive by remember { mutableStateOf(false) }
    var longPressActive by remember { mutableStateOf(false) }
    var longPressSelectedIndex by remember { mutableIntStateOf(0) }

    Box(modifier = modifier) {
        SnyggBox(
            elementName = FlorisImeUi.Key.elementName,
            selector = if (pressed) SnyggSelector.PRESSED else SnyggSelector.NONE,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = if (pressed) 0.96f else 1f
                    scaleX = s
                    scaleY = s
                }
                .pointerInput(spec.digit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        swipeUpActive = false
                        longPressActive = false
                        longPressSelectedIndex = 0
                        onFeedbackState(InteractionKind.KeyPress)

                        val lpJob = scope.launch {
                            delay(360L)
                            if (!swipeUpActive) {
                                longPressActive = true
                                onFeedbackState(InteractionKind.LongPress)
                            }
                        }

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    lpJob.cancel()
                                    when {
                                        longPressActive -> {
                                            val chosen = spec.longPressOptions.getOrElse(longPressSelectedIndex) {
                                                spec.digit.toString()
                                            }
                                            onDirectState(chosen)
                                        }
                                        swipeUpActive -> {
                                            onDirectState(spec.digit.toString())
                                        }
                                        else -> {
                                            onTapState()
                                        }
                                    }
                                    break
                                }
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (longPressActive) {
                                    val shift = (dx / popupOptionStepPx).toInt()
                                    longPressSelectedIndex = shift.coerceIn(0, spec.longPressOptions.lastIndex)
                                } else if (dy < -swipeUpThresholdPx && abs(dy) > abs(dx)) {
                                    if (!swipeUpActive) {
                                        swipeUpActive = true
                                        lpJob.cancel()
                                    }
                                } else if (swipeUpActive && dy > -swipeUpThresholdPx * 0.5f) {
                                    swipeUpActive = false
                                }
                            }
                        } finally {
                            lpJob.cancel()
                            pressed = false
                            swipeUpActive = false
                            longPressActive = false
                        }
                    }
                },
        ) {
            val onSurface = LocalContentColor.current
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                val h = maxHeight.value
                val digitDp = (if (swipeUpActive) 11.5f else 10f).coerceAtMost(h * 0.24f).coerceAtLeast(8f).dp
                val mainTarget = if (spec.digit == '1') 14.5f else 15.5f
                val mainDp = mainTarget.coerceAtMost(h * 0.36f).coerceAtLeast(11f).dp
                val gapDp = if (h >= 44f) 2.dp else 1.dp

                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(gapDp, Alignment.CenterVertically),
                ) {
                    Text(
                        text = spec.digit.toString(),
                        color = if (swipeUpActive) onSurface else onSurface.copy(alpha = 0.45f),
                        fontSize = digitDp.toFixedSp(),
                        fontWeight = FontWeight.Normal,
                        style = T9CompactTextStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = if (spec.digit == '1') {
                            if (isComposing) spec.composingLabel else spec.idleLabel
                        } else {
                            spec.composingLabel
                        },
                        color = onSurface,
                        fontSize = mainDp.toFixedSp(),
                        fontWeight = FontWeight.Normal,
                        letterSpacing = 0.4.sp,
                        style = T9CompactTextStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Floating swipe-up digit badge or long-press character picker
        if (swipeUpActive) {
            Popup(
                alignment = Alignment.TopCenter,
                offset = IntOffset(0, with(density) { (-44).dp.roundToPx() }),
            ) {
                SnyggBox(
                    elementName = FlorisImeUi.KeyPopupBox.elementName,
                    modifier = Modifier.size(width = 44.dp, height = 40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = spec.digit.toString(),
                        color = LocalContentColor.current,
                        fontSize = 19.dp.toFixedSp(),
                        fontWeight = FontWeight.Normal,
                        style = T9CompactTextStyle,
                    )
                }
            }
        } else if (longPressActive) {
            Popup(
                alignment = Alignment.TopCenter,
                offset = IntOffset(0, with(density) { (-48).dp.roundToPx() }),
            ) {
                SnyggBox(
                    elementName = FlorisImeUi.KeyPopupBox.elementName,
                    modifier = Modifier.padding(horizontal = 4.dp),
                ) {
                    val onPopup = LocalContentColor.current
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        spec.longPressOptions.forEachIndexed { idx, opt ->
                            val selected = idx == longPressSelectedIndex
                            Box(
                                modifier = Modifier
                                    .size(width = 36.dp, height = 38.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (selected) onPopup.copy(alpha = 0.22f) else Color.Transparent,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = opt,
                                    color = onPopup,
                                    fontSize = 17.dp.toFixedSp(),
                                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                    style = T9CompactTextStyle,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Repeatable Backspace key that also supports swipe-left to clear the entire composing buffer.
 */
@Composable
private fun T9BackspaceKey(
    modifier: Modifier,
    onBackspace: () -> Unit,
    onSwipeLeftClear: () -> Unit,
    onFeedback: (InteractionKind) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val swipeLeftThresholdPx = with(density) { 36.dp.toPx() }
    val onBackspaceState by rememberUpdatedState(onBackspace)
    val onSwipeLeftState by rememberUpdatedState(onSwipeLeftClear)
    val onFeedbackState by rememberUpdatedState(onFeedback)
    var pressed by remember { mutableStateOf(false) }

    val bkspAttrs: SnyggQueryAttributes = remember {
        buildMap { putAttr(ImeUiAttrs.Output, ImeActions.Backspace) }
    }

    SnyggBox(
        elementName = FlorisImeUi.Key.elementName,
        attributes = bkspAttrs,
        selector = if (pressed) SnyggSelector.NONE else SnyggSelector.PRESSED,
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                pressed = true
                onFeedbackState(InteractionKind.KeyPress)
                var swipedClear = false
                var repeated = false

                val repeatJob = scope.launch {
                    delay(380L)
                    while (isActive && !swipedClear) {
                        repeated = true
                        onFeedbackState(InteractionKind.KeyRepeat)
                        onBackspaceState()
                        delay(55L)
                    }
                }

                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            repeatJob.cancel()
                            if (!repeated && !swipedClear) {
                                onBackspaceState()
                            }
                            break
                        }
                        val dx = change.position.x - down.position.x
                        if (!repeated && !swipedClear && dx < -swipeLeftThresholdPx) {
                            swipedClear = true
                            repeatJob.cancel()
                            onFeedbackState(InteractionKind.GestureSwipe)
                            onSwipeLeftState()
                        }
                    }
                } finally {
                    repeatJob.cancel()
                    pressed = false
                }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Icon3(
            value = ImeIcons.Backspace,
            attributes = bkspAttrs,
        )
    }
}

enum class VoiceReleaseAction {
    DIRECT,
    TRANSLATE,
    CANCEL,
}

/**
 * Language & layout switch key pixel-, font-, and style-identical to QWERTY's `中` key:
 * - Same `SnyggBox(selector = PRESSED)` + top-right 7dp green active dot + `SnyggText("中")`
 * - Tap: instant 0ms toggle between Chinese and English
 * - Long press: popup 3-mode picker (`9键` | `26键` | `英文`)
 */
@Composable
private fun T9LangSwitchKey(
    modifier: Modifier,
    onTapToggle: () -> Unit,
    onPickMode: (chinese: Boolean, useT9: Boolean) -> Unit,
    onFeedback: (InteractionKind) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val optionStepPx = with(density) { 48.dp.toPx() }
    val onTapState by rememberUpdatedState(onTapToggle)
    val onPickState by rememberUpdatedState(onPickMode)
    val onFeedbackState by rememberUpdatedState(onFeedback)

    var pressed by remember { mutableStateOf(false) }
    var longPressActive by remember { mutableStateOf(false) }
    var selectedIdx by remember { mutableIntStateOf(1) } // 0=9键, 1=26键, 2=英文
    val options = remember { listOf("9键", "26键", "英文") }
    val pinyinAttrs: SnyggQueryAttributes = remember {
        buildMap { putAttr(ImeUiAttrs.Output, ImeActions.TogglePinyin) }
    }

    Box(modifier = modifier) {
        SnyggBox(
            elementName = FlorisImeUi.Key.elementName,
            attributes = pinyinAttrs,
            selector = SnyggSelector.PRESSED,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = if (pressed) 0.96f else 1f
                    scaleX = s
                    scaleY = s
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        longPressActive = false
                        selectedIdx = 1
                        val lpJob = scope.launch {
                            delay(340L)
                            longPressActive = true
                            onFeedbackState(InteractionKind.LongPress)
                        }
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    lpJob.cancel()
                                    if (longPressActive) {
                                        when (selectedIdx) {
                                            0 -> onPickState(true, true)
                                            1 -> onPickState(true, false)
                                            else -> onPickState(false, false)
                                        }
                                    } else {
                                        onTapState()
                                    }
                                    break
                                }
                                if (longPressActive) {
                                    val dx = change.position.x - down.position.x
                                    val shift = (dx / optionStepPx).toInt()
                                    selectedIdx = (1 + shift).coerceIn(0, options.lastIndex)
                                }
                            }
                        } finally {
                            lpJob.cancel()
                            pressed = false
                            longPressActive = false
                        }
                    }
                },
        ) {
            // Identical 7dp green active dot in top-right corner as ImeKeyboardKeyBox's 中 key.
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF34C759)),
            )
            Text(
                text = "中",
                color = LocalContentColor.current,
                fontSize = 15.dp.toFixedSp(),
                fontWeight = FontWeight.Normal,
                style = T9CompactTextStyle,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (longPressActive) {
            Popup(
                alignment = Alignment.TopCenter,
                offset = IntOffset(0, with(density) { (-50).dp.roundToPx() }),
            ) {
                SnyggBox(
                    elementName = FlorisImeUi.KeyPopupBox.elementName,
                    modifier = Modifier.padding(horizontal = 4.dp),
                ) {
                    val onPopup = LocalContentColor.current
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        options.forEachIndexed { idx, label ->
                            val selected = idx == selectedIdx
                            Box(
                                modifier = Modifier
                                    .size(width = 48.dp, height = 38.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (selected) onPopup.copy(alpha = 0.22f) else Color.Transparent,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    color = onPopup,
                                    fontSize = 14.dp.toFixedSp(),
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    style = T9CompactTextStyle,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Spacebar supporting:
 * - Tap: commit top candidate when composing, or insert space when idle
 * - Horizontal glide: precision cursor trackpad (`◀ 光标 ▶`) with haptic feedback
 * - Press-and-hold: voice input with gesture routing (release=direct, swipe-up=cancel, swipe-left=translate)
 */
@Composable
private fun T9SpaceKey(
    modifier: Modifier,
    isComposing: Boolean,
    isRecording: Boolean,
    onTap: () -> Unit,
    onCursorGlide: (Int) -> Unit,
    onVoiceStart: () -> Unit,
    onVoiceRelease: (VoiceReleaseAction) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val glideStartPx = with(density) { 18.dp.toPx() }
    val glideStepPx = with(density) { 14.dp.toPx() }
    val cancelUpPx = with(density) { 42.dp.toPx() }
    val translateLeftPx = with(density) { 46.dp.toPx() }

    val onTapState by rememberUpdatedState(onTap)
    val onCursorGlideState by rememberUpdatedState(onCursorGlide)
    val onVoiceStartState by rememberUpdatedState(onVoiceStart)
    val onVoiceReleaseState by rememberUpdatedState(onVoiceRelease)

    var pressed by remember { mutableStateOf(false) }
    var cursorGliding by remember { mutableStateOf(false) }
    var voiceAction by remember { mutableStateOf(VoiceReleaseAction.DIRECT) }

    Box(modifier = modifier) {
        SnyggBox(
            elementName = FlorisImeUi.Key.elementName,
            selector = if (pressed || isRecording) SnyggSelector.PRESSED else SnyggSelector.NONE,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = if (pressed && !cursorGliding && !isRecording) 0.97f else 1f
                    scaleX = s
                    scaleY = s
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        cursorGliding = false
                        voiceAction = VoiceReleaseAction.DIRECT
                        var voiceStarted = false
                        var glideAnchorX = down.position.x
                        val voiceJob = scope.launch {
                            delay(380L)
                            if (!cursorGliding) {
                                voiceStarted = true
                                onVoiceStartState()
                            }
                        }
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    voiceJob.cancel()
                                    when {
                                        voiceStarted -> onVoiceReleaseState(voiceAction)
                                        cursorGliding -> { /* cursor already moved */ }
                                        else -> onTapState()
                                    }
                                    break
                                }
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (voiceStarted) {
                                    voiceAction = when {
                                        dy < -cancelUpPx -> VoiceReleaseAction.CANCEL
                                        dx < -translateLeftPx -> VoiceReleaseAction.TRANSLATE
                                        else -> VoiceReleaseAction.DIRECT
                                    }
                                } else {
                                    if (!cursorGliding && abs(dx) > glideStartPx && abs(dx) > abs(dy)) {
                                        cursorGliding = true
                                        voiceJob.cancel()
                                        glideAnchorX = change.position.x
                                    }
                                    if (cursorGliding) {
                                        val deltaX = change.position.x - glideAnchorX
                                        val steps = (deltaX / glideStepPx).toInt()
                                        if (steps != 0) {
                                            glideAnchorX += steps * glideStepPx
                                            onCursorGlideState(steps)
                                        }
                                    }
                                }
                            }
                        } finally {
                            voiceJob.cancel()
                            pressed = false
                            cursorGliding = false
                            voiceAction = VoiceReleaseAction.DIRECT
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val onSurface = LocalContentColor.current
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (isRecording) {
                    val label = when (voiceAction) {
                        VoiceReleaseAction.CANCEL -> "松手取消"
                        VoiceReleaseAction.TRANSLATE -> "松手翻译"
                        VoiceReleaseAction.DIRECT -> "松手直出"
                    }
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = label,
                        tint = when (voiceAction) {
                            VoiceReleaseAction.CANCEL -> Color(0xFFE53935)
                            VoiceReleaseAction.TRANSLATE -> Color(0xFF2E7D32)
                            VoiceReleaseAction.DIRECT -> Color(0xFFE53935)
                        },
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = label,
                        color = onSurface,
                        fontSize = 14.dp.toFixedSp(),
                        fontWeight = FontWeight.Normal,
                        style = T9CompactTextStyle,
                        maxLines = 1,
                    )
                } else if (cursorGliding) {
                    Text(
                        text = "◀ 光标 ▶",
                        color = onSurface,
                        fontSize = 13.dp.toFixedSp(),
                        fontWeight = FontWeight.Normal,
                        style = T9CompactTextStyle,
                        maxLines = 1,
                    )
                } else if (isComposing) {
                    Text(
                        text = "选词",
                        color = onSurface.copy(alpha = 0.85f),
                        fontSize = 14.dp.toFixedSp(),
                        fontWeight = FontWeight.Normal,
                        style = T9CompactTextStyle,
                        maxLines = 1,
                    )
                } else {
                    Text(
                        text = "空格",
                        color = onSurface.copy(alpha = 0.65f),
                        fontSize = 14.dp.toFixedSp(),
                        fontWeight = FontWeight.Normal,
                        style = T9CompactTextStyle,
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = "长按语音",
                        tint = onSurface.copy(alpha = 0.42f),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        // Floating voice gesture guide pill while holding Spacebar to speak
        if (isRecording) {
            Popup(
                alignment = Alignment.TopCenter,
                offset = IntOffset(0, with(density) { (-54).dp.roundToPx() }),
            ) {
                SnyggBox(
                    elementName = FlorisImeUi.KeyPopupBox.elementName,
                    modifier = Modifier.padding(horizontal = 4.dp),
                ) {
                    val onPopup = LocalContentColor.current
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "← 翻译",
                            color = if (voiceAction == VoiceReleaseAction.TRANSLATE) Color(0xFF4CAF50) else onPopup.copy(alpha = 0.6f),
                            fontSize = 12.dp.toFixedSp(),
                            fontWeight = if (voiceAction == VoiceReleaseAction.TRANSLATE) FontWeight.Bold else FontWeight.Normal,
                            style = T9CompactTextStyle,
                        )
                        Text(
                            text = "↑ 取消",
                            color = if (voiceAction == VoiceReleaseAction.CANCEL) Color(0xFFEF5350) else onPopup.copy(alpha = 0.6f),
                            fontSize = 12.dp.toFixedSp(),
                            fontWeight = if (voiceAction == VoiceReleaseAction.CANCEL) FontWeight.Bold else FontWeight.Normal,
                            style = T9CompactTextStyle,
                        )
                        Text(
                            text = "松手上屏",
                            color = if (voiceAction == VoiceReleaseAction.DIRECT) onPopup else onPopup.copy(alpha = 0.6f),
                            fontSize = 12.dp.toFixedSp(),
                            fontWeight = if (voiceAction == VoiceReleaseAction.DIRECT) FontWeight.Bold else FontWeight.Normal,
                            style = T9CompactTextStyle,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun T9ActionKey(
    label: String,
    modifier: Modifier,
    attributes: SnyggQueryAttributes = emptyMap(),
    isFunctional: Boolean = false,
    useSnyggText: Boolean = false,
    fontSize: TextUnit = 15.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    icon: ImageVector? = null,
    iconDescriptor: K3Descriptor? = null,
    onClick: () -> Unit,
) {
    val onClickState by rememberUpdatedState(onClick)
    var pressed by remember { mutableStateOf(false) }

    val selector = when {
        attributes.isNotEmpty() -> if (pressed) SnyggSelector.PRESSED else SnyggSelector.NONE
        isFunctional -> if (pressed) SnyggSelector.NONE else SnyggSelector.PRESSED
        else -> if (pressed) SnyggSelector.PRESSED else SnyggSelector.NONE
    }

    SnyggBox(
        elementName = FlorisImeUi.Key.elementName,
        attributes = attributes,
        selector = selector,
        modifier = modifier
            .graphicsLayer {
                val s = if (pressed) 0.96f else 1f
                scaleX = s
                scaleY = s
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    try {
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            onClickState()
                        }
                    } finally {
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            iconDescriptor != null -> {
                Icon3(
                    value = iconDescriptor,
                    attributes = attributes,
                )
            }
            icon != null -> {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = LocalContentColor.current,
                    modifier = Modifier.size(20.dp),
                )
            }
            useSnyggText -> {
                SnyggText(text = label)
            }
            else -> {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val estUnits = label.sumOf { if (it.code > 0x7F) 1.0 else 0.62 }.toFloat().coerceAtLeast(1f)
                    val widthCap = ((maxWidth.value - 2f) / estUnits).coerceAtLeast(9.5f)
                    val targetDp = fontSize.value
                        .coerceAtMost(maxHeight.value * 0.46f)
                        .coerceAtMost(widthCap)
                        .coerceAtLeast(9.5f).dp
                    Text(
                        text = label,
                        color = LocalContentColor.current,
                        fontSize = targetDp.toFixedSp(),
                        fontWeight = fontWeight,
                        style = T9CompactTextStyle,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        }
    }
}

/**
 * 123 Numeric 9-key sub-panel matching Sogou / Doubao geometry.
 */
@Composable
private fun T9NumericGrid(
    keyMarginH: Dp,
    keyMarginV: Dp,
    enterLabel: String,
    onDirectText: (String) -> Unit,
    onBackspace: () -> Unit,
    onEnter: () -> Unit,
    onFeedback: (InteractionKind) -> Unit,
) {
    val imeController = LocalImeController.current
    val primaryAttrs: SnyggQueryAttributes = remember {
        buildMap { putAttr(ImeUiAttrs.Output, ImeActions.Translate) }
    }

    Row(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(8.4f)
                .fillMaxHeight(),
        ) {
            Row(
                modifier = Modifier
                    .weight(3f)
                    .fillMaxWidth(),
            ) {
                // Left math/symbol sidebar
                SnyggBox(
                    elementName = FlorisImeUi.Key.elementName,
                    selector = SnyggSelector.PRESSED,
                    modifier = Modifier
                        .weight(1.6f)
                        .fillMaxHeight()
                        .padding(horizontal = keyMarginH, vertical = keyMarginV),
                ) {
                    val onSurface = LocalContentColor.current
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        items(NUMERIC_SIDE_SYMBOLS, key = { it }) { sym ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp)
                                    .clickable {
                                        onFeedback(InteractionKind.KeyPress)
                                        onDirectText(sym)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(text = sym, color = onSurface, fontSize = 18.sp)
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.65f)
                                    .height(0.5.dp)
                                    .background(onSurface.copy(alpha = 0.12f)),
                            )
                        }
                    }
                }

                // 3×3 digits 1..9
                Column(
                    modifier = Modifier
                        .weight(6.8f)
                        .fillMaxHeight(),
                ) {
                    val rows = listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9"),
                    )
                    for (row in rows) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            for (digit in row) {
                                T9ActionKey(
                                    label = digit,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .padding(horizontal = keyMarginH, vertical = keyMarginV),
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Medium,
                                    onClick = {
                                        onFeedback(InteractionKind.KeyPress)
                                        onDirectText(digit)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Bottom row: 返回 | 符 | 0 | .
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                T9ActionKey(
                    label = "返回",
                    modifier = Modifier
                        .weight(1.6f)
                        .fillMaxHeight()
                        .padding(horizontal = keyMarginH, vertical = keyMarginV),
                    isFunctional = true,
                    fontSize = 15.sp,
                    onClick = {
                        onFeedback(InteractionKind.KeyPress)
                        imeController.pinyin.setSubMode(T9SubMode.PINYIN)
                    },
                )
                T9ActionKey(
                    label = "符",
                    modifier = Modifier
                        .weight(1.6f)
                        .fillMaxHeight()
                        .padding(horizontal = keyMarginH, vertical = keyMarginV),
                    isFunctional = true,
                    fontSize = 16.sp,
                    onClick = {
                        onFeedback(InteractionKind.KeyPress)
                        imeController.pinyin.setSubMode(T9SubMode.SYMBOLS)
                    },
                )
                T9ActionKey(
                    label = "0",
                    modifier = Modifier
                        .weight(3.6f)
                        .fillMaxHeight()
                        .padding(horizontal = keyMarginH, vertical = keyMarginV),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    onClick = {
                        onFeedback(InteractionKind.KeyPress)
                        onDirectText("0")
                    },
                )
                T9ActionKey(
                    label = ".",
                    modifier = Modifier
                        .weight(1.6f)
                        .fillMaxHeight()
                        .padding(horizontal = keyMarginH, vertical = keyMarginV),
                    isFunctional = true,
                    fontSize = 22.sp,
                    onClick = {
                        onFeedback(InteractionKind.KeyPress)
                        onDirectText(".")
                    },
                )
            }
        }

        // Right col: ⌫, 空格, tall Enter
        Column(
            modifier = Modifier
                .weight(1.6f)
                .fillMaxHeight(),
        ) {
            T9BackspaceKey(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                onBackspace = onBackspace,
                onSwipeLeftClear = {},
                onFeedback = onFeedback,
            )
            T9ActionKey(
                label = "空格",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                isFunctional = true,
                fontSize = 14.sp,
                onClick = {
                    onFeedback(InteractionKind.KeyPress)
                    onDirectText(" ")
                },
            )
            T9ActionKey(
                label = enterLabel,
                modifier = Modifier
                    .weight(2f)
                    .fillMaxWidth()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                attributes = primaryAttrs,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                onClick = {
                    onFeedback(InteractionKind.KeyPress)
                    onEnter()
                },
            )
        }
    }
}

/**
 * Categorized Chinese/English/Math/Emoji symbol panel with optional lock toggle.
 */
@Composable
private fun T9SymbolPanel(
    keyMarginH: Dp,
    keyMarginV: Dp,
    onCommitSymbol: (String) -> Unit,
    onBackspace: () -> Unit,
    onFeedback: (InteractionKind) -> Unit,
) {
    val imeController = LocalImeController.current
    val category by imeController.pinyin.symbolCategory.collectAsState()
    val locked by imeController.pinyin.symbolLock.collectAsState()
    val recentSymbols by imeController.recentSymbols.collectAsState()

    val symbols = when (category) {
        T9SymbolCategory.RECENT -> if (recentSymbols.isNotEmpty()) recentSymbols else SYMBOLS_COMMON.take(18)
        T9SymbolCategory.COMMON -> SYMBOLS_COMMON
        T9SymbolCategory.ENGLISH -> SYMBOLS_ENGLISH
        T9SymbolCategory.MATH -> SYMBOLS_MATH
        T9SymbolCategory.EMOJI -> SYMBOLS_EMOJI
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(6),
            modifier = Modifier
                .weight(3f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = keyMarginH, vertical = keyMarginV),
            horizontalArrangement = Arrangement.spacedBy(keyMarginH * 2),
            verticalArrangement = Arrangement.spacedBy(keyMarginV * 2),
        ) {
            items(symbols) { sym ->
                SnyggBox(
                    elementName = FlorisImeUi.Key.elementName,
                    modifier = Modifier
                        .height(46.dp)
                        .clickable {
                            onFeedback(InteractionKind.KeyPress)
                            onCommitSymbol(sym)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = sym,
                        color = LocalContentColor.current,
                        fontSize = if (sym.length <= 2) 18.dp.toFixedSp() else 12.dp.toFixedSp(),
                        style = T9CompactTextStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Bottom control & category bar
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            T9ActionKey(
                label = "返回",
                modifier = Modifier
                    .weight(1.3f)
                    .fillMaxHeight()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                isFunctional = true,
                fontSize = 13.sp,
                onClick = {
                    onFeedback(InteractionKind.KeyPress)
                    imeController.pinyin.setSubMode(T9SubMode.PINYIN)
                },
            )
            for (cat in T9SymbolCategory.entries) {
                val selected = cat == category
                T9ActionKey(
                    label = cat.label,
                    modifier = Modifier
                        .weight(1.25f)
                        .fillMaxHeight()
                        .padding(horizontal = keyMarginH, vertical = keyMarginV),
                    isFunctional = !selected,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    onClick = {
                        onFeedback(InteractionKind.KeyPress)
                        imeController.pinyin.setSymbolCategory(cat)
                    },
                )
            }
            T9ActionKey(
                label = if (locked) "已锁" else "锁定",
                icon = if (locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxHeight()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                isFunctional = !locked,
                onClick = {
                    onFeedback(InteractionKind.KeyPress)
                    imeController.pinyin.toggleSymbolLock()
                },
            )
            T9BackspaceKey(
                modifier = Modifier
                    .weight(1.3f)
                    .fillMaxHeight()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                onBackspace = onBackspace,
                onSwipeLeftClear = {},
                onFeedback = onFeedback,
            )
        }
    }
}

/**
 * Full-height expandable candidate grid (`∨` panel) with live left-side pinyin filter column,
 * long-press pin/forget candidate actions, and a one-tap `单字 / 全部` toggle.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun T9ExpandedCandidatesPanel(
    keyMarginH: Dp,
    keyMarginV: Dp,
    isIncognito: Boolean,
    onBackspace: () -> Unit,
    onFeedback: (InteractionKind) -> Unit,
) {
    val imeController = LocalImeController.current
    val t9Candidates by imeController.pinyin.t9Candidates.collectAsState()
    val predictions by imeController.pinyin.predictions.collectAsState()
    val leadingSyllables by imeController.pinyin.leadingSyllables.collectAsState()
    val pinnedSyllables by imeController.pinyin.pinnedSyllables.collectAsState()
    val rawDigits by imeController.pinyin.rawDigits.collectAsState()
    val singleOnly by imeController.pinyin.singleCharFilter.collectAsState()

    val isComposing = rawDigits.isNotEmpty()
    val baseList = if (isComposing) t9Candidates else predictions
    val displayed = remember(baseList, singleOnly) {
        if (singleOnly) baseList.filter { it.word.length == 1 } else baseList
    }
    var managingCand by remember(rawDigits) { mutableStateOf<T9Candidate?>(null) }

    Row(modifier = Modifier.fillMaxSize()) {
        // Left syllable filter column stays active in expanded mode!
        if (isComposing) {
            T9LeftSidebar(
                modifier = Modifier
                    .weight(1.6f)
                    .fillMaxHeight()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                isComposing = true,
                syllables = leadingSyllables,
                hasPinned = pinnedSyllables.isNotEmpty(),
                onPickSyllable = { syl ->
                    onFeedback(InteractionKind.KeyPress)
                    imeController.pinyin.onPinSyllable(syl)
                },
                onResetPins = {
                    onFeedback(InteractionKind.KeyPress)
                    imeController.pinyin.onUnpinFrom(0)
                },
                onPickPunctuation = {},
            )
        }

        // Scrollable multi-column candidate grid + optional long-press action strip
        Column(
            modifier = Modifier
                .weight(if (isComposing) 6.8f else 8.4f)
                .fillMaxHeight(),
        ) {
            val target = managingCand
            if (target != null) {
                val onSurface = LocalContentColor.current
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .background(onSurface.copy(alpha = 0.08f))
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "「${target.word}」",
                        color = onSurface,
                        fontSize = 12.dp.toFixedSp(),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = T9CompactTextStyle,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "置顶",
                        color = onSurface,
                        fontSize = 12.dp.toFixedSp(),
                        fontWeight = FontWeight.Medium,
                        style = T9CompactTextStyle,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(onSurface.copy(alpha = 0.14f))
                            .clickable {
                                imeController.pinyin.pinCandidate(target)
                                managingCand = null
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                    Text(
                        text = "删词",
                        color = Color(0xFFD32F2F),
                        fontSize = 12.dp.toFixedSp(),
                        fontWeight = FontWeight.Medium,
                        style = T9CompactTextStyle,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFFD32F2F).copy(alpha = 0.14f))
                            .clickable {
                                imeController.pinyin.forgetCandidate(target.word)
                                managingCand = null
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 64.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(displayed) { cand ->
                    SnyggBox(
                        elementName = FlorisImeUi.Key.elementName,
                        modifier = Modifier
                            .height(46.dp)
                            .combinedClickable(
                                onClick = {
                                    managingCand = null
                                    onFeedback(InteractionKind.KeyPress)
                                    imeController.updateStateBlocking {
                                        imeController.pinyin.commitCandidate(cand, this, isIncognito)
                                    }
                                },
                                onLongClick = {
                                    onFeedback(InteractionKind.LongPress)
                                    managingCand = cand
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = cand.word,
                            color = LocalContentColor.current,
                            fontSize = if (cand.word.length <= 2) 18.dp.toFixedSp() else 15.dp.toFixedSp(),
                            style = T9CompactTextStyle,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                }
            }
        }

        // Right controls: Collapse (∧), 单字/全部, ⌫, 重输
        Column(
            modifier = Modifier
                .weight(1.6f)
                .fillMaxHeight(),
        ) {
            T9ActionKey(
                label = "收起",
                icon = Icons.Filled.KeyboardArrowUp,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                isFunctional = true,
                onClick = {
                    onFeedback(InteractionKind.KeyPress)
                    imeController.pinyin.setSubMode(T9SubMode.PINYIN)
                },
            )
            T9ActionKey(
                label = if (singleOnly) "全部" else "单字",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                isFunctional = !singleOnly,
                fontSize = 14.sp,
                fontWeight = if (singleOnly) FontWeight.Bold else FontWeight.Normal,
                onClick = {
                    onFeedback(InteractionKind.KeyPress)
                    imeController.pinyin.toggleSingleCharFilter()
                },
            )
            T9BackspaceKey(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                onBackspace = onBackspace,
                onSwipeLeftClear = { imeController.pinyin.clear() },
                onFeedback = onFeedback,
            )
            T9ActionKey(
                label = "重输",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = keyMarginH, vertical = keyMarginV),
                isFunctional = true,
                fontSize = 14.sp,
                onClick = {
                    onFeedback(InteractionKind.KeyPress)
                    imeController.pinyin.clear()
                },
            )
        }
    }
}
