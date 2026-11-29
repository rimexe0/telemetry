package cyou.rime.telemetry.collector.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cyou.rime.telemetry.collector.CellState

// The app's parts, on Material 3's components. The look comes from the theme
// (Theme.kt): with the panel's look they are square, monospace and outlined
// in the text colour; with Material You they keep their own defaults. Only
// what the theme can't reach (button and segment corners, the panel's
// uppercase labels) is set here, by [isPanel].

val Mono = FontFamily.Monospace

/** Where short notices go: the screen's snackbar, when it has one. */
val LocalNotices = staticCompositionLocalOf<SnackbarHostState?> { null }

/** Body text, 16sp unless said otherwise, in the theme's body type. */
@Composable
fun PText(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface, size: TextUnit = 16.sp, weight: FontWeight? = null, maxLines: Int = Int.MAX_VALUE) {
    Text(text, modifier, color = color, style = MaterialTheme.typography.bodyLarge.copy(fontSize = size, lineHeight = size * 1.35f, fontWeight = weight),
        maxLines = maxLines, overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis)
}

/** A small muted line. */
@Composable
fun Small(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) = PText(text, modifier, color = color, size = 12.5.sp)

/**
 * A page: a top bar with its title (the panel's, over a 2dp rule; Material
 * You's medium bar that folds as the page scrolls), and the content scrolling
 * under it with the side gutter. [onBack] adds the back arrow.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPage(
    title: String,
    modifier: Modifier = Modifier,
    note: String = "",
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val panel = isPanel()
    val behavior = if (panel) TopAppBarDefaults.pinnedScrollBehavior() else TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navigation: @Composable () -> Unit = {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
    }
    val trailing: @Composable RowScope.() -> Unit = {
        if (note.isNotEmpty()) Small(note, Modifier.padding(horizontal = 8.dp))
        actions()
    }
    Scaffold(
        Modifier.fillMaxSize().nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            if (panel) Column {
                val colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background, scrolledContainerColor = MaterialTheme.colorScheme.background)
                TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge) }, navigationIcon = navigation, actions = trailing, colors = colors, scrollBehavior = behavior)
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 2.dp, color = MaterialTheme.colorScheme.onSurface)
            } else MediumTopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = navigation, actions = trailing, scrollBehavior = behavior)
        },
        bottomBar = bottomBar,
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(
            modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 24.dp),
            content = content,
        )
    }
}

/**
 * A card: the panel's square box with a 1dp rule in the text colour, or
 * Material You's filled card. [label] heads it (in small capitals with the
 * panel's look), with [note], or a small [action], on the right.
 */
@Composable
fun PanelCard(label: String, note: String = "", action: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val panel = isPanel()
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (label.isNotEmpty() || note.isNotEmpty() || action != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (panel) label.uppercase() else label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    if (action != null) action() else if (note.isNotEmpty()) Small(note)
                }
            }
            content()
        }
    }
    val modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
    if (panel) OutlinedCard(modifier, colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface), content = body)
    else Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), content = body)
}

/** A small action on a card's head: Edit, Done. */
@Composable
fun TinyAction(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, Modifier.heightIn(min = 32.dp), shape = buttonShape(), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** A word that acts; [bold] makes it the filled button of its place. */
@Composable
fun ActWord(text: String, enabled: Boolean = true, bold: Boolean = false, onClick: () -> Unit) {
    val panel = isPanel()
    when {
        bold && panel -> Button(onClick = onClick, enabled = enabled, shape = buttonShape(), modifier = Modifier.padding(vertical = 4.dp)) { Text(text) }
        // Material 3 Expressive: the corners change shape while pressed.
        bold -> Button(onClick, ButtonDefaults.shapes(), Modifier.padding(vertical = 4.dp), enabled = enabled) { Text(text) }
        panel -> TextButton(onClick = onClick, enabled = enabled, shape = buttonShape()) { Text(text) }
        else -> TextButton(onClick, ButtonDefaults.shapes(), enabled = enabled) { Text(text) }
    }
}

/** The corners of a button: square with the panel's look, the component's own otherwise. */
@Composable
fun buttonShape(): Shape = if (isPanel()) RoundedCornerShape(0.dp) else ButtonDefaults.shape

/** The one thing to do on a card: a filled button, or an outlined one when [filled] is false. */
@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val sized = modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = text }
    if (!isPanel()) {
        // Material 3 Expressive: the corners change shape while pressed.
        if (filled) Button(onClick, ButtonDefaults.shapes(), sized, enabled = enabled) { Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp)) }
        else OutlinedButton(onClick, ButtonDefaults.shapes(), sized, enabled = enabled) { Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp)) }
        return
    }
    if (filled) Button(onClick, sized, enabled = enabled, shape = buttonShape()) { Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp)) }
    else OutlinedButton(onClick, sized, enabled = enabled, shape = buttonShape(),
        border = BorderStroke(1.dp, if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)) {
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp))
    }
}

/** The shape of one segment of [count]: square with the panel's look. */
@Composable
fun segmentShape(index: Int, count: Int): Shape =
    if (isPanel()) RoundedCornerShape(0.dp) else SegmentedButtonDefaults.itemShape(index, count)

/** The panel's segments: the one in force filled with the text colour. */
@Composable
fun segmentColors(): SegmentedButtonColors = if (isPanel()) {
    val scheme = MaterialTheme.colorScheme
    SegmentedButtonDefaults.colors(
        activeContainerColor = scheme.onSurface, activeContentColor = scheme.surface, activeBorderColor = scheme.onSurface,
        inactiveContainerColor = scheme.surfaceContainerLow, inactiveContentColor = scheme.onSurface, inactiveBorderColor = scheme.onSurface,
    )
} else SegmentedButtonDefaults.colors()

/** The shapes of one button of [count] in a connected button group (Material 3 Expressive). */
@Composable
private fun connectedShapes(index: Int, count: Int): ToggleButtonShapes = when {
    count == 1 -> ToggleButtonDefaults.shapesFor(ButtonDefaults.MinHeight)
    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
    index == count - 1 -> ButtonGroupDefaults.connectedTrailingButtonShapes()
    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
}

/** With Material You: a connected button group of toggle buttons, the chosen ones filled and fully round. */
@Composable
private fun <T> ConnectedToggles(items: List<T>, on: (T) -> Boolean, label: (T) -> String, minHeight: Dp, fontSize: Float, role: Role, modifier: Modifier, onToggle: (T) -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        items.forEachIndexed { index, item ->
            ToggleButton(
                checked = on(item),
                onCheckedChange = { onToggle(item) },
                modifier = Modifier.weight(1f).heightIn(min = minHeight).semantics { this.role = role },
                shapes = connectedShapes(index, items.size),
                // The unchosen ones a step darker than the card they sit on.
                colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                Text(label(item), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge.copy(fontSize = fontSize.sp))
            }
        }
    }
}

/** One choice of a few, as segmented buttons. */
@Composable
fun <T> Segments(items: List<T>, current: T, label: (T) -> String, small: Boolean = false, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val panel = isPanel()
    if (!panel) {
        ConnectedToggles(items, { it == current }, label, if (small) 36.dp else 44.dp, if (small) 11.5f else 12.5f, Role.RadioButton, modifier) { onSelect(it) }
        return
    }
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        items.forEachIndexed { index, item ->
            SegmentedButton(
                selected = item == current,
                onClick = { onSelect(item) },
                shape = segmentShape(index, items.size),
                colors = segmentColors(),
                icon = { if (!panel) SegmentedButtonDefaults.Icon(item == current) },
                modifier = Modifier.heightIn(min = if (small) 36.dp else 44.dp),
                label = { Text(label(item), maxLines = 1, style = MaterialTheme.typography.labelLarge.copy(fontSize = if (small) 11.5.sp else 12.5.sp)) },
            )
        }
    }
}

/** Several choices of a few, as segmented buttons; the last one on can't be switched off when [keepOne]. */
@Composable
fun <T> MultiSegments(items: List<T>, on: Set<T>, label: (T) -> String, keepOne: Boolean = true, modifier: Modifier = Modifier, onChange: (Set<T>) -> Unit) {
    if (!isPanel()) {
        ConnectedToggles(items, { it in on }, label, 36.dp, 11.5f, Role.Checkbox, modifier) { item ->
            val next = if (item in on) on - item else on + item
            if (!keepOne || next.isNotEmpty()) onChange(next)
        }
        return
    }
    MultiChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        items.forEachIndexed { index, item ->
            val active = item in on
            SegmentedButton(
                checked = active,
                onCheckedChange = {
                    val next = if (active) on - item else on + item
                    if (!keepOne || next.isNotEmpty()) onChange(next)
                },
                shape = segmentShape(index, items.size),
                colors = segmentColors(),
                icon = {},
                modifier = Modifier.heightIn(min = 36.dp),
                label = { Text(label(item), maxLines = 1, style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp)) },
            )
        }
    }
}

/** A chip that is on or off. */
@Composable
fun Chip(text: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FilterChip(
        selected = on,
        onClick = onClick,
        label = { Text(text, maxLines = 1) },
        modifier = modifier,
        colors = if (isPanel()) FilterChipDefaults.filterChipColors(selectedContainerColor = scheme.onSurface, selectedLabelColor = scheme.surface,
            containerColor = scheme.surfaceContainerLow, labelColor = scheme.onSurface) else FilterChipDefaults.filterChipColors(),
        border = if (isPanel()) FilterChipDefaults.filterChipBorder(true, on, borderColor = scheme.onSurface, selectedBorderColor = scheme.onSurface, selectedBorderWidth = 1.dp)
        else FilterChipDefaults.filterChipBorder(true, on),
    )
}

/**
 * A text field: the panel's underlined line, or Material You's outlined
 * field. [label] names it for TalkBack and shows as its placeholder.
 */
@Composable
fun LineField(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    showLabel: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
    onChange: (String) -> Unit,
) {
    val described = modifier.semantics { contentDescription = label }
    val transformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None
    val options = KeyboardOptions(keyboardType = keyboard, imeAction = imeAction)
    val actions = KeyboardActions(onDone = { onDone() }, onSearch = { onDone() }, onGo = { onDone() })
    val placeholder: @Composable () -> Unit = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    if (isPanel()) {
        val scheme = MaterialTheme.colorScheme
        TextField(value, onChange, described, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
            label = if (showLabel) placeholder else null, placeholder = if (showLabel) null else placeholder,
            visualTransformation = transformation, keyboardOptions = options, keyboardActions = actions,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, disabledContainerColor = Color.Transparent,
                focusedIndicatorColor = scheme.onSurface, unfocusedIndicatorColor = scheme.onSurface, cursorColor = scheme.onSurface,
                focusedLabelColor = scheme.onSurface,
            ))
    } else {
        OutlinedTextField(value, onChange, described, singleLine = true, label = if (showLabel) placeholder else null, placeholder = if (showLabel) null else placeholder,
            visualTransformation = transformation, keyboardOptions = options, keyboardActions = actions)
    }
}

/** A line with a switch, the whole line tapping it. */
@Composable
fun SwitchRow(label: String, on: Boolean, detail: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { PText(label, size = 15.sp) },
        supportingContent = detail?.takeIf { it.isNotBlank() }?.let { { Small(it) } },
        trailingContent = { Switch(checked = on, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.semantics { contentDescription = "$label, ${if (on) "on" else "off"}" }.clickable(enabled = enabled, role = Role.Switch) { onChange(!on) },
    )
}

/** A question before a save: why it needs a second look, and Save anyway or Cancel. */
@Composable
fun ConfirmDialog(message: String, yes: String = "Save anyway", onYes: () -> Unit, onNo: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNo,
        text = { Text(message) },
        confirmButton = { TextButton(onYes, shape = buttonShape()) { Text(yes) } },
        dismissButton = { TextButton(onNo, shape = buttonShape()) { Text("Cancel") } },
    )
}

/** A grey bar where a line of text will go, while nothing is saved yet. */
@Composable
fun PlaceholderBar(share: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(share).height(10.dp).clip(MaterialTheme.shapes.extraSmall).background(panelColors().soft))
}

/** Grey bars where [count] lines will go: the layout of the answer, with no words. */
@Composable
fun PlaceholderLines(count: Int, modifier: Modifier = Modifier) {
    val widths = floatArrayOf(0.82f, 0.56f, 0.7f, 0.44f, 0.64f, 0.5f)
    Column(modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(count) { PlaceholderBar(widths[it % widths.size]) }
    }
}

/** A checkbox the row around it taps; it only shows the state. */
@Composable
fun SquareCheck(checked: Boolean, enabled: Boolean) {
    Checkbox(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(4.dp))
}

/** A row the whole width that can be tapped, 44dp high at least. */
fun Modifier.tapRow(label: String, enabled: Boolean = true, role: Role = Role.Button, onClick: () -> Unit): Modifier =
    this.fillMaxWidth().heightIn(min = 44.dp).semantics { contentDescription = label }.clickable(enabled = enabled, role = role, onClick = onClick)

/** Draws one habit day as the panel does: done green, missed dark, before the habit dashed, unknown hatched. */
fun DrawScope.habitCell(state: CellState, colors: PanelColors, topLeft: Offset, cell: Size, fill: Color? = null) {
    val px = 1.dp.toPx()
    when (state) {
        CellState.DONE -> drawRect(fill ?: colors.done, topLeft, cell)
        CellState.MISSED -> {
            drawRect(colors.soft, topLeft, cell)
            drawRect(colors.line, topLeft + Offset(px / 2, px / 2), Size(cell.width - px, cell.height - px), style = Stroke(px))
        }
        CellState.NONE -> drawRect(colors.line, topLeft + Offset(px / 2, px / 2), Size(cell.width - px, cell.height - px),
            style = Stroke(px, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2 * px, 2 * px))))
        CellState.UNSCHEDULED -> {
            val dot = 2.dp.toPx()
            drawRect(colors.line, topLeft + Offset(cell.width / 2 - dot / 2, cell.height / 2 - dot / 2), Size(dot, dot))
        }
        CellState.UNKNOWN -> clipRect(topLeft.x, topLeft.y, topLeft.x + cell.width, topLeft.y + cell.height) {
            val step = 4.dp.toPx()
            var x = -cell.height
            while (x < cell.width) {
                drawLine(colors.soft, Offset(topLeft.x + x, topLeft.y + cell.height), Offset(topLeft.x + x + cell.height, topLeft.y), 2.dp.toPx())
                x += step
            }
        }
        CellState.OPEN -> drawRect(colors.fg, topLeft + Offset(px / 2, px / 2), Size(cell.width - px, cell.height - px), style = Stroke(px))
    }
}

/** A thin meter, filled to [share]. */
@Composable
fun ThinBar(share: Float, label: String, color: Color = MaterialTheme.colorScheme.primary, modifier: Modifier = Modifier) {
    val panel = isPanel()
    LinearProgressIndicator(
        progress = { share.coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().height(6.dp).semantics { contentDescription = label },
        color = color,
        trackColor = panelColors().soft,
        strokeCap = if (panel) StrokeCap.Butt else StrokeCap.Round,
        gapSize = if (panel) 0.dp else 4.dp,
        drawStopIndicator = {},
    )
}

/** A thin rule between rows. */
@Composable
fun RowRule(modifier: Modifier = Modifier) = HorizontalDivider(modifier, thickness = 1.dp, color = panelColors().line)

@Composable
fun Gap(height: Dp) = Spacer(Modifier.height(height))
