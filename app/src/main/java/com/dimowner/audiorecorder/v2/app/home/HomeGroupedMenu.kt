package com.dimowner.audiorecorder.v2.app.home

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.DropDownMenuItem

internal data class HomeMenuEntry(
    val item: DropDownMenuItem<HomeDropDownMenuItemId>,
    val children: List<HomeMenuEntry> = emptyList(),
    val dividerBefore: Boolean = false,
)

/** Keep the existing action IDs and availability policy; only the presentation is grouped. */
internal fun groupedHomeMenu(items: List<DropDownMenuItem<HomeDropDownMenuItemId>>): List<HomeMenuEntry> {
    val byId = items.associateBy { it.id }
    fun children(vararg ids: HomeDropDownMenuItemId) = ids.mapNotNull { byId[it]?.let(::HomeMenuEntry) }
    return buildList {
        for (id in listOf(HomeDropDownMenuItemId.IMPORT, HomeDropDownMenuItemId.RECOGNIZE, HomeDropDownMenuItemId.SKIP_SILENCE))
            byId[id]?.let { add(HomeMenuEntry(it)) }
        val share = children(HomeDropDownMenuItemId.SHARE, HomeDropDownMenuItemId.SHARE_FRAGMENT, HomeDropDownMenuItemId.SHARE_TEXT)
            .map { entry -> if (entry.item.id == HomeDropDownMenuItemId.SHARE)
                entry.copy(item = entry.item.copy(textResId = R.string.share_entire_record)) else entry }
        if (share.isNotEmpty()) add(HomeMenuEntry(
            DropDownMenuItem(HomeDropDownMenuItemId.SHARE, R.string.share, R.drawable.ic_share), share))
        val record = children(HomeDropDownMenuItemId.OPEN_WITH, HomeDropDownMenuItemId.RENAME,
            HomeDropDownMenuItemId.DESCRIPTION, HomeDropDownMenuItemId.INFORMATION,
            HomeDropDownMenuItemId.FLAG_FILE, HomeDropDownMenuItemId.DELETE)
        if (record.isNotEmpty()) add(HomeMenuEntry(
            DropDownMenuItem(HomeDropDownMenuItemId.INFORMATION, R.string.player_menu_record, R.drawable.ic_description), record))
        byId[HomeDropDownMenuItemId.SETTINGS]?.let { add(HomeMenuEntry(it, dividerBefore = true)) }
    }
}

/** Adjacent panels, like 404reader: the child never covers its selected parent group. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeGroupedMenu(items: List<DropDownMenuItem<HomeDropDownMenuItemId>>,
    expanded: Boolean, onDismiss: () -> Unit, onAction: (HomeDropDownMenuItemId) -> Unit, skipSilence: Boolean = false) {
    val entries = remember(items) { groupedHomeMenu(items) }
    var selectedGroup by remember { mutableStateOf<HomeDropDownMenuItemId?>(null) }
    LaunchedEffect(expanded) { if (!expanded) selectedGroup = null }

    val container = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val hasGroups = entries.any { it.children.isNotEmpty() }
    val width = minOf(208.dp, ((with(density) { container.width.toDp() } - 20.dp) / if (hasGroups) 2 else 1).coerceAtLeast(1.dp))
    val desiredHeight = with(density) { (container.height * .75f).toDp() }.coerceAtLeast(1.dp)
    val desiredHeightPx = with(density) { desiredHeight.roundToPx() }
    var availableHeight by remember(desiredHeightPx) { mutableIntStateOf(desiredHeightPx) }
    var opensBelow by remember { mutableStateOf(true) }
    val height = minOf(desiredHeight, with(density) { availableHeight.toDp() })
    val margin = with(density) { 8.dp.roundToPx() }
    val position = remember(margin, desiredHeightPx) {
        object : DropdownMenuPopupPositionProvider {
            override var transformOrigin by mutableStateOf(TransformOrigin.Center)

            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val above = (anchorBounds.top - margin).coerceAtLeast(0)
                val below = (windowSize.height - anchorBounds.bottom - margin).coerceAtLeast(0)
                val useBelow = below >= desiredHeightPx || below >= above
                opensBelow = useBelow
                availableHeight = (if (useBelow) below else above).coerceAtLeast(1)
                val x = if (layoutDirection == LayoutDirection.Rtl) anchorBounds.left
                    else anchorBounds.right - popupContentSize.width
                val y = if (useBelow) anchorBounds.bottom else anchorBounds.top - popupContentSize.height
                val offset = IntOffset(x.coerceIn(margin, (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)),
                    y.coerceIn(margin, (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin)))
                val bounds = IntRect(offset, popupContentSize)
                val pivotX = (maxOf(anchorBounds.left, bounds.left) + minOf(anchorBounds.right, bounds.right)) / 2f
                val pivotY = (maxOf(anchorBounds.top, bounds.top) + minOf(anchorBounds.bottom, bounds.bottom)) / 2f
                transformOrigin = TransformOrigin(
                    ((pivotX - bounds.left) / popupContentSize.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                    ((pivotY - bounds.top) / popupContentSize.height.coerceAtLeast(1)).coerceIn(0f, 1f),
                )
                return offset
            }
        }
    }
    var rootHeightPx by remember(entries, width, height) { mutableIntStateOf(0) }
    val childHeight = if (rootHeightPx > 0) minOf(height, with(density) { rootHeightPx.toDp() }) else height
    val child = entries.firstOrNull { it.item.id == selectedGroup && it.children.isNotEmpty() }
    var lastChild by remember { mutableStateOf<HomeMenuEntry?>(null) }
    LaunchedEffect(child) { if (child != null) lastChild = child }
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val childOrigin = TransformOrigin(if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0f else 1f, 1f)

    @Composable
    fun Panel(panelItems: List<HomeMenuEntry>, root: Boolean) {
        Surface(shape = MenuDefaults.shape, color = MenuDefaults.containerColor,
            shadowElevation = MenuDefaults.ShadowElevation, tonalElevation = MenuDefaults.TonalElevation,
            modifier = (if (root) Modifier.onSizeChanged { rootHeightPx = it.height } else Modifier).pointerInput(Unit) { detectTapGestures(onTap = {}) }) {
            Column(Modifier.width(width).heightIn(max = if (root) height else childHeight).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                for (entry in panelItems) {
                    if (entry.dividerBefore) HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(entry.item.textResId), maxLines = 3, overflow = TextOverflow.Ellipsis) },
                        enabled = expanded && entry.item.enabled && (root || child != null),
                        modifier = Modifier.background(if (root && entry.children.isNotEmpty() && entry.item.id == selectedGroup)
                            MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .semantics { if (entry.children.isNotEmpty()) selected = entry.item.id == selectedGroup },
                        leadingIcon = {
                            if (entry.children.isNotEmpty()) Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, Modifier.size(24.dp))
                            else if (entry.item.destructive) Icon(painterResource(entry.item.imageResId), null, modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.error)
                            else Icon(painterResource(entry.item.imageResId), null, Modifier.size(24.dp))
                        },
                        trailingIcon = if (entry.item.id == HomeDropDownMenuItemId.SKIP_SILENCE && skipSilence)
                            ({ Icon(Icons.Default.Check, null) }) else null,
                        onClick = {
                            if (entry.children.isNotEmpty()) selectedGroup = if (selectedGroup == entry.item.id) null else entry.item.id
                            else { onDismiss(); onAction(entry.item.id) }
                        },
                    )
                }
            }
        }
    }
    DropdownMenuPopup(expanded = expanded, popupPositionProvider = position, onDismissRequest = onDismiss) {
        Box(Modifier.width(if (hasGroups) width * 2 + 4.dp else width).height(height).clickable(onClick = onDismiss)) {
            Row(Modifier.align(if (opensBelow) Alignment.TopEnd else Alignment.BottomEnd),
                verticalAlignment = Alignment.Bottom) {
                if (hasGroups) {
                    Box(Modifier.width(width).heightIn(max = height)) {
                        androidx.compose.animation.AnimatedVisibility(child != null,
                            enter = fadeIn(effects) + scaleIn(spatial, initialScale = .8f, transformOrigin = childOrigin),
                            exit = fadeOut(effects) + scaleOut(spatial, targetScale = .8f, transformOrigin = childOrigin)) {
                            (child ?: lastChild)?.let { shown -> key(shown.item.id) { Panel(shown.children, false) } }
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                }
                Panel(entries, true)
            }
        }
    }
}
