package org.audiofonyx.app

import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

// These names win over the Material ones inside the package, so every button
// has the same corners without repeating the shape at each call.
internal val ButtonShape = RoundedCornerShape(14.dp)

@Composable
internal fun Button(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = ButtonShape,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.Button(onClick, modifier, enabled, shape, colors,
    contentPadding = contentPadding, content = content)

@Composable
internal fun FilledTonalButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = ButtonShape,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.Button(onClick, modifier, enabled, shape,
    ButtonDefaults.buttonColors(strongCard(), MaterialTheme.colorScheme.onSurface),
    contentPadding = contentPadding, content = content)

/** The quiet button. It has a surface like the rest, not an outline. */
@Composable
internal fun OutlinedButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) = FilledTonalButton(onClick, modifier, enabled, content = content)

@Composable
internal fun TextButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.TextButton(onClick, modifier, enabled, ButtonShape, content = content)

@Composable
internal fun isDarkTheme() = MaterialTheme.colorScheme.surface.luminance() < .5f

/** Translucent, so the colour of the cover behind the page reaches the cards. */
@Composable
internal fun card() = if (isDarkTheme()) Color.White.copy(alpha = .075f) else MaterialTheme.colorScheme.surfaceContainer

@Composable
internal fun strongCard() =
    if (isDarkTheme()) Color.White.copy(alpha = .13f) else MaterialTheme.colorScheme.surfaceContainerHigh

internal val CoverShape = RoundedCornerShape(16.dp)
/** Round above, over the cover; nearly square below, so it does not bite the text. */
internal val SmallTileShape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 4.dp)
internal val TileShape = RoundedCornerShape(22.dp)
internal val SheetShape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
private val InnerShape = RoundedCornerShape(6.dp)

/** Rows joined into one block: round outside, tight between them. */
@Composable
internal fun RowGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp).clip(TileShape),
        verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
}

@Composable
internal fun Modifier.groupedRow(): Modifier = fillMaxWidth().clip(InnerShape).background(card())

@Composable
internal fun IconTile(icon: Int) {
    Surface(shape = RoundedCornerShape(13.dp), color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Icon(painterResource(icon), null, Modifier.padding(9.dp).size(20.dp))
    }
}

@Composable
internal fun MenuRow(icon: Int, title: String, detail: String? = null, action: () -> Unit) {
    Row(Modifier.groupedRow().clickable(role = Role.Button, onClick = action).heightIn(min = 58.dp)
        .padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        IconTile(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Chevron()
    }
}

@Composable
internal fun Chevron() {
    val turn = if (androidx.compose.ui.platform.LocalLayoutDirection.current ==
        androidx.compose.ui.unit.LayoutDirection.Rtl) 90f else -90f
    Icon(painterResource(R.drawable.ic_collapse), null, Modifier.size(18.dp).rotate(turn),
        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f))
}

internal class TabItem<T>(val value: T, val label: String, val icon: Int)

/**
 * Sections as one connected group across the page. When the labels of a language
 * do not fit side by side they take a second row: the group never scrolls.
 */
@Composable
internal fun <T> ConnectedTabs(items: List<TabItem<T>>, selected: T, enabled: Boolean = true, select: (T) -> Unit) {
    val style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val natural = remember(items.map { it.label }, style, density) {
        items.map { item ->
            with(density) { measurer.measure(item.label, style, maxLines = 1).size.width.toDp() } + 16.dp
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 14.dp).selectableGroup()) {
        val full = maxWidth
        val gap = 3.dp
        fun fits(from: Int, to: Int) =
            natural.subList(from, to).fold(gap * (to - from - 1)) { sum, width -> sum + width } <= full
        val perRow = if (items.size < 3 || fits(0, items.size)) items.size else (items.size + 1) / 2
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            items.indices.chunked(perRow).forEach { row ->
                val spare = (row.fold(full - gap * (row.size - 1)) { left, index -> left - natural[index] })
                    .coerceAtLeast(0.dp)
                val grow = row.map { index ->
                    animateFloatAsState(if (items[index].value == selected) 1.4f else 1f, motion(250), label = "tab").value
                }
                val total = grow.sum()
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEachIndexed { position, index ->
                        val item = items[index]
                        ConnectedTab(item.label, item.icon, item.value == selected, enabled, style,
                            first = position == 0, last = position == row.lastIndex,
                            Modifier.width(if (spare == 0.dp) (full - gap * (row.size - 1)) / row.size
                            else natural[index] + spare * (grow[position] / total))) { select(item.value) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectedTab(
    label: String, icon: Int, selected: Boolean, enabled: Boolean, style: androidx.compose.ui.text.TextStyle,
    first: Boolean, last: Boolean, modifier: Modifier, select: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val start by animateDpAsState(if (selected || first) 20.dp else 7.dp, motion(250), label = "start")
    val end by animateDpAsState(if (selected || last) 20.dp else 7.dp, motion(250), label = "end")
    val background by animateColorAsState(if (selected) colors.primary else card(), motion(250), label = "fill")
    val ink = if (selected) colors.onPrimary else colors.onSurfaceVariant
    Column(modifier.clip(RoundedCornerShape(start, end, end, start)).background(background)
        .selectable(selected, enabled = enabled, role = Role.Tab, onClick = select).padding(top = 9.dp, bottom = 8.dp, start = 4.dp, end = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = ink)
        Text(label, style = style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One button that opens its choices, for short lists that used to be a row of chips. */
@Composable
internal fun <T> ChoiceButton(
    current: String, choices: List<Pair<T, String>>, description: String? = null, enabled: Boolean = true, pick: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton(onClick = { open = true }, enabled = enabled,
            modifier = if (description == null) Modifier else Modifier.semantics { contentDescription = description },
            contentPadding = PaddingValues(start = 14.dp, end = 10.dp)) {
            Text(current, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(6.dp))
            Icon(painterResource(R.drawable.ic_collapse), null, Modifier.size(18.dp))
        }
        DropdownMenu(open, onDismissRequest = { open = false }, shape = ButtonShape) {
            choices.forEach { (value, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; pick(value) })
            }
        }
    }
}

@Composable
internal fun PageHeading(title: String, action: String? = null, open: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (open != null && action != null) TextButton(onClick = open) { Text(action) }
    }
}

@Composable
internal fun RoundPlay(size: Dp, enabled: Boolean, description: String, playing: Boolean = false, action: () -> Unit) {
    androidx.compose.material3.FilledIconButton(onClick = action, enabled = enabled, shape = CircleShape,
        modifier = Modifier.size(size).semantics { contentDescription = description }) {
        Icon(painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play), null, Modifier.size(size * .46f))
    }
}

/** How far a record or an episode has been heard, in the style of the player bar. */
@Composable
internal fun ThickProgress(fraction: Float, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val heard = fraction.coerceIn(.01f, .99f)
    Row(modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.weight(heard).height(14.dp).background(colors.primary, RoundedCornerShape(9.dp, 3.dp, 3.dp, 9.dp)))
        Box(Modifier.size(4.dp, 38.dp).background(colors.primary, RoundedCornerShape(3.dp)))
        Box(Modifier.weight(1f - heard).height(14.dp).background(strongCard(), RoundedCornerShape(3.dp, 9.dp, 9.dp, 3.dp)))
    }
}

/** Lets a picture reach both edges of a page that has side margins. */
internal fun Modifier.fullBleed(margin: Dp) = layout { measurable, constraints ->
    val extra = (margin * 2).roundToPx()
    val placeable = measurable.measure(constraints.copy(
        minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
}

internal val PageMargin = 16.dp

/** The height a list may take before it scrolls by itself. */
internal val LocalPageHeight = compositionLocalOf { 480.dp }

/** What the open page asks of the shared header. */
internal class PageHeader(val title: String?, val backLabel: String?, val cover: Boolean, val back: (() -> Unit)?)

internal class PageStage {
    var header by mutableStateOf<PageHeader?>(null)
}

internal val LocalPageStage = compositionLocalOf<PageStage?> { null }

/** Declares a page inside a section: its title, its way back and whether a cover fills the top. */
@Composable
internal fun PageFrame(title: String?, backLabel: String?, cover: Boolean = false, back: (() -> Unit)?) {
    val stage = LocalPageStage.current ?: return
    val leave by rememberUpdatedState(back)
    val header = remember(stage, title, backLabel, cover, back != null) {
        PageHeader(title, backLabel, cover, if (back == null) null else ({ leave?.invoke() }))
    }
    DisposableEffect(header) {
        stage.header = header
        onDispose { if (stage.header === header) stage.header = null }
    }
}

/**
 * Scrolls the page before the list inside it, so what sits above a long list
 * leaves the screen first and the list then uses all of it.
 */
internal class PageFirstScroll(private val page: ScrollState) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (available.y < 0) Offset(0f, -page.dispatchRawDelta(-available.y)) else Offset.Zero
}

@Composable
internal fun dockFade() = MaterialTheme.colorScheme.surface.copy(alpha = .92f)

/** White status icons while a cover is behind them, whatever the theme. */
@Composable
internal fun StatusBarIcons(overCover: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val dark = isDarkTheme()
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !dark && !overCover
    }
}

/** The one field to look for something inside a page. */
@Composable
internal fun FindField(
    query: String, label: String, change: (String) -> Unit, modifier: Modifier = Modifier, search: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    androidx.compose.material3.TextField(
        value = query, onValueChange = change, singleLine = true, shape = RoundedCornerShape(18.dp),
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp).semantics { contentDescription = label },
        placeholder = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp)) },
        trailingIcon = if (query.isEmpty()) null else ({
            PlayerAction(R.drawable.ic_clear, uiText(R.string.ui_clear_search)) { change("") }
        }),
        keyboardOptions = KeyboardOptions(imeAction = if (search == null) ImeAction.Done else ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search?.invoke() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = strongCard(), unfocusedContainerColor = card(),
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            unfocusedPlaceholderColor = colors.onSurfaceVariant, focusedPlaceholderColor = colors.onSurfaceVariant,
        ),
    )
}
