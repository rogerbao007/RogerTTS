package app.rogertts.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's iOS-style component set (Apple HIG inset-grouped rhythm). Every screen composes
 * these, never raw Material controls, so the look is defined once here and changes in one place.
 */

/** One page: grouped canvas, iOS header (large title or back chevron + centered title), scrolling body. */
/**
 * One page: grouped canvas, iOS header, body. [scrollable] is false for pages that scroll their
 * own list (a LazyColumn cannot live inside a verticalScroll without measuring everything first).
 */
@Composable
fun IosPage(
    title: String,
    onBack: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    Column(Modifier.fillMaxSize().background(c.canvas)) {
        if (onBack == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp)
                    .heightIn(min = 44.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Text(text = title, style = t.largeTitle, color = c.text)
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(44.dp)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onBack)
                        .align(Alignment.CenterStart),
                    contentAlignment = Alignment.Center,
                ) {
                    IosChevron(ChevronDir.Left, color = c.accent, size = 18.dp)
                }
                Text(
                    text = title,
                    style = t.title,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 44.dp),
                )
                if (action != null) {
                    Box(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) { action() }
                }
            }
        }
        if (scrollable) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(top = 4.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        } else {
            // Same paddings, but the page supplies its own scrolling child (it takes the height).
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

/** An inset-grouped card: layer colour, 12 dp corners, no stroke. */
@Composable
fun IosCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalIosColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Ios.radiusCard))
            .background(c.layer),
        content = content,
    )
}

/** Hairline separator, inset from the leading edge like an iOS list row. */
@Composable
fun IosDivider(startIndent: Dp = 16.dp) {
    val c = LocalIosColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = startIndent)
            .height(0.5.dp)
            .background(c.strokeSubtle),
    )
}

/** Small grey group heading above a card (iOS section header). */
@Composable
fun IosSectionHeader(text: String) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    Text(
        text = text,
        style = t.bodySmall,
        color = c.textSecondary,
        modifier = Modifier.padding(start = 16.dp, top = 8.dp),
    )
}

/** Grey footnote under a card (iOS section footer). */
@Composable
fun IosSectionFooter(text: String, modifier: Modifier = Modifier) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    Text(
        text = text,
        style = t.bodySmall,
        color = c.textSecondary,
        modifier = modifier.padding(horizontal = 16.dp),
    )
}

/** Text: body style and label colour unless told otherwise. */
@Composable
fun IosText(
    text: String,
    style: androidx.compose.ui.text.TextStyle = LocalIosType.current.body,
    color: Color = LocalIosColors.current.text,
    modifier: Modifier = Modifier,
) {
    Text(text = text, style = style, color = color, modifier = modifier)
}

/** Secondary explanatory text (iOS footnote). */
@Composable
fun IosHint(text: String, modifier: Modifier = Modifier) {
    IosSectionFooter(text, modifier)
}

enum class IosButtonKind { Accent, Default, Subtle, Danger }

/** iOS-style capsule button: no Material ripple and no 48 dp minimum box. */
@Composable
fun IosButton(
    text: String,
    onClick: () -> Unit,
    kind: IosButtonKind = IosButtonKind.Accent,
    enabled: Boolean = true,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    val bg = when (kind) {
        IosButtonKind.Accent -> c.accent
        IosButtonKind.Default -> c.brandSubtle
        IosButtonKind.Subtle -> Color.Transparent
        IosButtonKind.Danger -> Color.Transparent
    }
    val fg = when (kind) {
        IosButtonKind.Accent -> c.onBrand
        IosButtonKind.Default -> c.accent
        IosButtonKind.Subtle -> c.accent
        IosButtonKind.Danger -> c.danger
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bgNow = when {
        !enabled -> if (kind == IosButtonKind.Accent) c.fill else Color.Transparent
        pressed -> if (kind == IosButtonKind.Accent) c.brandHover else c.fill
        else -> bg
    }
    Box(
        modifier = modifier
            .heightIn(min = if (compact) 30.dp else Ios.buttonHeight)
            .clip(RoundedCornerShape(Ios.radiusPill))
            .background(bgNow)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = if (compact) 10.dp else 16.dp, vertical = if (compact) 4.dp else 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            // A constant instead of bodySmall.copy() per button: the voice list alone draws ~700.
            style = if (compact) t.bodySmallStrong else t.bodyStrong,
            color = if (enabled) fg else c.textTertiary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Navigation-bar text button: 17 sp semibold tint, no background. */
@Composable
fun IosBarButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(Ios.radiusPill))
            .background(if (pressed) c.fill else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = t.title,
            color = if (enabled) c.accent else c.textTertiary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * An iOS list row. [onClick] makes the whole row tappable and adds a trailing chevron;
 * [trailing] replaces the chevron; [leading] sits left of the texts (a radio, a checkbox).
 * [value] is the current value right-aligned before the chevron (Value + disclosure).
 */
@Composable
fun IosListItem(
    title: String,
    subtitle: String? = null,
    subtitleColor: Color? = null,
    titleColor: Color? = null,
    value: String? = null,
    valueColor: Color? = null,
    selected: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg = when {
        selected -> c.brandSubtle
        pressed && onClick != null -> c.fill
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .background(bg)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = t.body,
                color = titleColor ?: if (selected) c.onBrandSubtle else c.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = t.bodySmall,
                    color = subtitleColor ?: if (selected) c.onBrandSubtle else c.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                value,
                style = t.body,
                color = valueColor ?: c.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = 168.dp),
            )
        }
        if (trailing != null) {
            trailing()
        } else if (onClick != null) {
            Spacer(Modifier.width(4.dp))
            IosChevron(ChevronDir.Right, color = c.textTertiary)
        }
    }
}

/** iOS switch: 51 x 31 dp track, 27 dp white knob, accent fill when on, grey fill when off. */
@Composable
fun IosSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val c = LocalIosColors.current
    val track by animateColorAsState(if (checked) c.accent else c.fill, label = "track")
    val thumbX by animateDpAsState(if (checked) 22.dp else 2.dp, label = "thumb")
    Box(
        modifier = Modifier
            .size(width = 51.dp, height = 31.dp)
            .clip(RoundedCornerShape(Ios.radiusPill))
            .background(track)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .padding(start = thumbX)
                .size(27.dp)
                .shadow(1.5.dp, CircleShape, clip = false)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

@Composable
fun IosSwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = t.body, color = c.text)
            Text(desc, style = t.bodySmall, color = c.textSecondary)
        }
        Spacer(Modifier.width(12.dp))
        IosSwitch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun IosSliderRow(
    label: String,
    value: Int,
    valueText: @Composable (Int) -> String,
    range: ClosedFloatingPointRange<Float>,
    onCommit: (Int) -> Unit,
) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    // Dragging a slider fires onValueChange every frame; persisting each of those would rewrite
    // SharedPreferences dozens of times per second. So the drag only moves a local value and
    // [onCommit] writes the setting once, on release.
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(value.toFloat()) }
    // Follow the committed setting whenever it changes, but never mid-drag (the drag owns the value
    // then), so releasing does not flash the old number for a frame before the write lands.
    LaunchedEffect(value) { if (!dragging) dragValue = value.toFloat() }
    val shown = dragValue
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = t.body, color = c.text, modifier = Modifier.weight(1f))
            Text(valueText(shown.toInt()), style = t.body, color = c.textSecondary)
        }
        Slider(
            value = shown,
            onValueChange = {
                dragging = true
                dragValue = it
            },
            onValueChangeFinished = {
                dragging = false
                onCommit(dragValue.toInt())
            },
            valueRange = range,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .layout { measurable, constraints ->
                    // Let the thumb hang out at both ends so the 4 dp track lines up with the text edges.
                    val extra = 12.dp.roundToPx()
                    val w = constraints.maxWidth + extra * 2
                    val placeable = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
                    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
                },
            thumb = {
                Box(
                    Modifier
                        .size(24.dp)
                        .shadow(2.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .background(Color.White),
                )
            },
            track = { state ->
                val fraction = ((state.value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    val r = CornerRadius(size.height / 2, size.height / 2)
                    drawRoundRect(color = c.fill, cornerRadius = r, size = size)
                    drawRoundRect(color = c.accent, cornerRadius = r, size = Size(size.width * fraction, size.height))
                }
            },
            colors = SliderDefaults.colors(
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

/**
 * The float-valued twin of [IosSliderRow] (the per-voice tune page's temperature, top-p,
 * loudness...). Same drag/persist-on-release rules: dragging only moves a local value and
 * [onCommit] writes the setting once, on release, so a drag never rewrites the tune file
 * dozens of times a second. The caller rounds [onCommit]'s value to its own step.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun IosFloatSliderRow(
    label: String,
    value: Float,
    valueText: @Composable (Float) -> String,
    range: ClosedFloatingPointRange<Float>,
    onCommit: (Float) -> Unit,
) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(value) }
    LaunchedEffect(value) { if (!dragging) dragValue = value }
    val shown = dragValue
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = t.body, color = c.text, modifier = Modifier.weight(1f))
            Text(valueText(shown), style = t.body, color = c.textSecondary)
        }
        Slider(
            value = shown,
            onValueChange = {
                dragging = true
                dragValue = it
            },
            onValueChangeFinished = {
                dragging = false
                onCommit(dragValue)
            },
            valueRange = range,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .layout { measurable, constraints ->
                    val extra = 12.dp.roundToPx()
                    val w = constraints.maxWidth + extra * 2
                    val placeable = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
                    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
                },
            thumb = {
                Box(
                    Modifier
                        .size(24.dp)
                        .shadow(2.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .background(Color.White),
                )
            },
            track = { state ->
                val fraction = ((state.value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    val r = CornerRadius(size.height / 2, size.height / 2)
                    drawRoundRect(color = c.fill, cornerRadius = r, size = size)
                    drawRoundRect(color = c.accent, cornerRadius = r, size = Size(size.width * fraction, size.height))
                }
            },
            colors = SliderDefaults.colors(
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

/** iOS-style search field: 10 dp corners, filled, optional label, clear button when non-empty. */
@Composable
fun IosTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String = "",
    placeholder: String = "",
    modifier: Modifier = Modifier,
) {
    val c = LocalIosColors.current
    val t = LocalIosType.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Ios.radiusControl)
    Column(modifier.fillMaxWidth()) {
        if (label.isNotEmpty()) {
            Text(
                label,
                style = t.bodySmall,
                color = c.textSecondary,
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = t.body.copy(color = c.text),
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            decorationBox = { inner ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(c.fill, shape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) Text(placeholder, style = t.body, color = c.textTertiary)
                        inner()
                    }
                    if (value.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(c.strokeSubtle)
                                .clickable { onValueChange("") },
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(Modifier.size(9.dp)) {
                                val w = size.width
                                drawLine(c.text, Offset(w * 0.1f, 0.1f * w), Offset(w * 0.9f, w * 0.9f), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                                drawLine(c.text, Offset(w * 0.9f, 0.1f * w), Offset(w * 0.1f, w * 0.9f), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                            }
                        }
                    }
                }
            },
        )
    }
}

/** Radio: 22 dp ring, accent dot when selected. */
@Composable
fun IosRadioButton(selected: Boolean, onClick: () -> Unit) {
    val c = LocalIosColors.current
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .border(1.5.dp, if (selected) c.accent else c.textTertiary, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(12.dp).clip(CircleShape).background(c.accent))
    }
}

/** Checkbox: 22 dp rounded square, accent fill with a white tick when checked. */
@Composable
fun IosCheckbox(checked: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    val c = LocalIosColors.current
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(shape)
            .background(if (checked) c.accent else Color.Transparent)
            .border(1.5.dp, if (checked) c.accent else if (enabled) c.textTertiary else c.disabled, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Canvas(Modifier.size(12.dp)) {
                val tick = Path()
                tick.moveTo(size.width * 0.08f, size.height * 0.55f)
                tick.lineTo(size.width * 0.40f, size.height * 0.86f)
                tick.lineTo(size.width * 0.94f, size.height * 0.16f)
                drawPath(
                    tick,
                    Color.White,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}

/** A small status pill. */
@Composable
fun IosBadge(
    text: String,
    color: Color = LocalIosColors.current.brandSubtle,
    contentColor: Color = LocalIosColors.current.onBrandSubtle,
) {
    val t = LocalIosType.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(Ios.radiusPill))
            .background(color)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, style = t.bodySmall, color = contentColor, textAlign = TextAlign.Center, maxLines = 1)
    }
}

/** A pixel-block history chart: one square column per value (0..1), [rows] square cells each. */
@Composable
fun IosPixelChart(
    values: List<Float>,
    columns: Int = 24,
    rows: Int = 10,
    modifier: Modifier = Modifier,
    color: Color = LocalIosColors.current.accent,
    empty: Color = LocalIosColors.current.strokeSubtle,
) {
    val gap = 2.dp
    Canvas(
        modifier.fillMaxWidth().layout { measurable, constraints ->
            val w = constraints.maxWidth
            val g = gap.roundToPx()
            val cell = (w - g * (columns - 1)) / columns
            val h = cell * rows + g * (rows - 1)
            val placeable = measurable.measure(Constraints.fixed(w, h))
            layout(w, h) { placeable.place(0, 0) }
        },
    ) {
        val g = gap.toPx()
        val cell = (size.height - g * (rows - 1)) / rows
        for (c in 0 until columns) {
            val v = values.getOrNull(values.size - columns + c) ?: 0f
            val lit = (v.coerceIn(0f, 1f) * rows + 0.5f).toInt()
            for (r in 0 until rows) {
                drawRect(
                    color = if (r < lit) color else empty,
                    topLeft = Offset(
                        c * (cell + g),
                        size.height - (r + 1) * cell - r * g,
                    ),
                    size = Size(cell, cell),
                )
            }
        }
    }
}

enum class ChevronDir { Left, Right, Down }

/** iOS-style chevron: a 1.8 dp stroked path. */
@Composable
fun IosChevron(dir: ChevronDir, color: Color, size: Dp = 14.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path()
        when (dir) {
            ChevronDir.Left -> {
                path.moveTo(w * 0.70f, h * 0.20f)
                path.lineTo(w * 0.30f, h * 0.5f)
                path.lineTo(w * 0.70f, h * 0.80f)
            }
            ChevronDir.Right -> {
                path.moveTo(w * 0.30f, h * 0.20f)
                path.lineTo(w * 0.70f, h * 0.5f)
                path.lineTo(w * 0.30f, h * 0.80f)
            }
            ChevronDir.Down -> {
                path.moveTo(w * 0.20f, h * 0.30f)
                path.lineTo(w * 0.5f, h * 0.70f)
                path.lineTo(w * 0.80f, h * 0.30f)
            }
        }
        drawPath(
            path,
            color = color,
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
