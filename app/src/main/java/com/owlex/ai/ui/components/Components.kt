package com.owlex.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import com.owlex.ai.ui.theme.softShadow

// ---------------------------------------------------------------------------------------
// Buttons
// ---------------------------------------------------------------------------------------

/** How a round icon button looks. */
enum class IconStyle {
    /** Just the icon, as in the top bar. */
    Plain,
    /** A grey circle, as the composer's + button. */
    Filled,
    /** A white circle with a soft shadow, as the drawer's search button. */
    Raised
}

/** A 44 dp round button holding one icon. */
@Composable
fun RoundIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: IconStyle = IconStyle.Plain,
    size: Dp = OwlexSize.RoundButton,
    tint: Color = OwlexColors.Icon,
    enabled: Boolean = true
) {
    Box(
        modifier
            .size(size)
            .then(if (style == IconStyle.Raised) Modifier.softShadow(CircleShape, 6.dp) else Modifier)
            .clip(CircleShape)
            .then(
                when (style) {
                    IconStyle.Plain -> Modifier
                    IconStyle.Filled -> Modifier.background(OwlexColors.Fill)
                    IconStyle.Raised -> Modifier.background(OwlexColors.Surface).border(OwlexSize.Hairline, OwlexColors.Border, CircleShape)
                }
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription, Modifier.size(OwlexSize.RoundButtonIcon), tint = if (enabled) tint else tint.copy(alpha = 0.35f))
    }
}

/** Three dots standing up: the "more" button of the top bar. */
@Composable
fun MoreButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(OwlexSize.RoundButton).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            repeat(3) { Box(Modifier.size(4.5.dp).clip(CircleShape).background(OwlexColors.Icon)) }
        }
    }
}

/** Top bar of an inner page: back button, centered title, optional action. */
@Composable
fun ScreenTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    action: ImageVector? = null,
    actionDescription: String? = null,
    onAction: () -> Unit = {}
) {
    TopBar(
        title = title,
        modifier = modifier,
        leading = { RoundIconButton(Iconsax.ArrowLeft, "Back", onClick = onBack) },
        trailing = {
            if (action != null) RoundIconButton(action, actionDescription, onClick = onAction)
            else Spacer(Modifier.size(OwlexSize.RoundButton))
        }
    )
}

/** The bar on top of every page: a button each side, a title and grey subtitle between. */
@Composable
fun TopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onTitleClick: (() -> Unit)? = null,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier.fillMaxWidth().height(OwlexSize.TopBar).padding(horizontal = OwlexSpace.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        leading()
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = OwlexSpace.xs)
                .clip(OwlexRadius.SmallShape)
                .then(if (onTitleClick != null) Modifier.clickable(onClick = onTitleClick) else Modifier)
                .padding(vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(title, style = OwlexType.TopTitle, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, style = OwlexType.TopSubtitle, color = OwlexColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing()
    }
}

/** The black capsule. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .height(OwlexSize.PrimaryButton)
            .clip(OwlexRadius.PillShape)
            .background(if (enabled) OwlexColors.Primary else OwlexColors.Primary.copy(alpha = 0.3f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = OwlexSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = OwlexColors.OnPrimary)
            Spacer(Modifier.width(OwlexSpace.xs))
        }
        Text(text, style = OwlexType.Button, color = OwlexColors.OnPrimary, maxLines = 1, softWrap = false)
    }
}

/** A white capsule with a hairline: the quiet partner of [PrimaryButton]. */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .height(OwlexSize.PrimaryButton)
            .clip(OwlexRadius.PillShape)
            .background(OwlexColors.Surface)
            .border(OwlexSize.Hairline, OwlexColors.Border, OwlexRadius.PillShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = OwlexSpace.sm),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = OwlexType.Button, color = if (enabled) OwlexColors.TextPrimary else OwlexColors.TextPlaceholder, maxLines = 1, softWrap = false)
    }
}

/** A small grey pill; black when selected. */
@Composable
fun Chip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false) {
    Box(
        modifier
            .height(36.dp)
            .clip(OwlexRadius.PillShape)
            .background(if (selected) OwlexColors.Primary else OwlexColors.Fill)
            .clickable(onClick = onClick)
            .padding(horizontal = OwlexSpace.md),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = OwlexType.CardTitle, color = if (selected) OwlexColors.OnPrimary else OwlexColors.TextPrimary)
    }
}

/** A small grey label such as "Free" or "Best". */
@Composable
fun Badge(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.clip(RoundedSmall).background(OwlexColors.Badge).padding(horizontal = 7.dp, vertical = 2.dp),
        style = OwlexType.Badge,
        color = OwlexColors.TextSecondary
    )
}

private val RoundedSmall = RoundedCornerShape(6.dp)

// ---------------------------------------------------------------------------------------
// Text
// ---------------------------------------------------------------------------------------

/** A centered grey helper line. */
@Composable
fun HintText(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.fillMaxWidth(), style = OwlexType.Hint, color = OwlexColors.TextHint, textAlign = TextAlign.Center)
}

/** A grey section label, such as "Recents" in the drawer. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(start = OwlexSpace.xxs, bottom = OwlexSpace.xs), style = OwlexType.Label, color = OwlexColors.TextTertiary)
}

// ---------------------------------------------------------------------------------------
// Grouped lists
// ---------------------------------------------------------------------------------------

/** A white rounded card holding rows, as in the model sheet and Settings. */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(OwlexRadius.CardShape)
            .background(OwlexColors.Surface)
            .border(OwlexSize.Hairline, OwlexColors.Border, OwlexRadius.CardShape),
        content = content
    )
}

/** One row of a [GroupCard]: an optional icon, a bold title, a grey line, and a trailing part. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    titleColor: Color = OwlexColors.TextPrimary,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = OwlexSize.ListRow)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(22.dp), tint = OwlexColors.Icon)
            Spacer(Modifier.width(OwlexSpace.sm))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = OwlexType.CardTitle, color = titleColor)
            if (!subtitle.isNullOrEmpty()) Text(subtitle, style = OwlexType.Hint, color = OwlexColors.TextTertiary)
        }
        trailing()
    }
}

/** The hairline between rows of a [GroupCard]. */
@Composable
fun RowDivider(inset: Dp = OwlexSpace.md) {
    Box(Modifier.fillMaxWidth().padding(start = inset).height(OwlexSize.Hairline).background(OwlexColors.Divider))
}

// ---------------------------------------------------------------------------------------
// Menus and dialogs
// ---------------------------------------------------------------------------------------

/** One entry of an [OwlexMenu]. */
/** An entry of a menu or sheet; [busy] marks one Owly is using now (a blinking dot). */
data class MenuEntry(val icon: ImageVector, val label: String, val danger: Boolean = false, val busy: Boolean = false, val onClick: () -> Unit)

/** The rounded white popup menu of the "more" button. */
@Composable
fun OwlexMenu(expanded: Boolean, onDismiss: () -> Unit, entries: List<MenuEntry>) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = OwlexRadius.MenuShape,
        containerColor = OwlexColors.Menu,
        tonalElevation = 0.dp,
        shadowElevation = 12.dp
    ) {
        entries.forEach { e ->
            val color = if (e.danger) OwlexColors.Error else OwlexColors.TextPrimary
            DropdownMenuItem(
                text = { Text(e.label, style = OwlexType.Bar, color = color) },
                leadingIcon = { Icon(e.icon, null, Modifier.size(20.dp), tint = color) },
                onClick = { onDismiss(); e.onClick() }
            )
        }
    }
}

/** A grey rounded text field. */
@Composable
fun TextFieldBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None
) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(OwlexRadius.SmallShape)
            .background(OwlexColors.Fill)
            .padding(horizontal = OwlexSpace.md, vertical = 12.dp)
    ) {
        if (value.isEmpty()) Text(placeholder, style = OwlexType.Bar, color = OwlexColors.TextPlaceholder)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            visualTransformation = visualTransformation,
            textStyle = OwlexType.Bar.copy(color = OwlexColors.TextPrimary),
            cursorBrush = SolidColor(OwlexColors.TextPrimary),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** A dialog in the app's style: [confirm] in bold (red when [danger]), Cancel in grey. */
@Composable
fun OwlexDialog(
    title: String,
    onDismiss: () -> Unit,
    confirm: String,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    danger: Boolean = false,
    dismissEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (dismissEnabled) onDismiss() },
        containerColor = OwlexColors.Surface,
        shape = RoundedCornerShape(OwlexRadius.Sheet),
        title = { Text(title, style = OwlexType.Title, color = OwlexColors.TextPrimary) },
        text = { Column(content = content) },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = confirmEnabled) {
                Text(
                    confirm, style = OwlexType.Button,
                    color = when {
                        !confirmEnabled -> OwlexColors.TextPlaceholder
                        danger -> OwlexColors.Error
                        else -> OwlexColors.TextPrimary
                    }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = dismissEnabled) { Text("Cancel", style = OwlexType.Bar, color = OwlexColors.TextSecondary) }
        }
    )
}

// ---------------------------------------------------------------------------------------
// Effects
// ---------------------------------------------------------------------------------------

/**
 * The fog at the top and bottom of a scrolling area, so content fades in and out instead
 * of being cut by the edge. Give the scrolling content matching padding.
 */
fun Modifier.edgeFade(top: Dp = OwlexSize.EdgeFade, bottom: Dp = OwlexSize.EdgeFade): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val t = top.toPx()
        val b = bottom.toPx()
        if (t > 0f) {
            drawRect(
                Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = 0f, endY = t),
                size = Size(size.width, t),
                blendMode = BlendMode.DstIn
            )
        }
        if (b > 0f) {
            drawRect(
                Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent, startY = size.height - b, endY = size.height),
                topLeft = Offset(0f, size.height - b),
                size = Size(size.width, b),
                blendMode = BlendMode.DstIn
            )
        }
    }

/**
 * The app as a card floating over other apps ([enabled], from Owly's chat head): the bottom
 * of the screen, rounded on top, over a light shade; a tap on the shade closes it.
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun FloatingFrame(enabled: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    if (!enabled) { content(); return }
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxSize()
            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f))
            .clickable(interactionSource = null, indication = null, onClick = onClose)
    ) {
        val shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
        androidx.compose.foundation.layout.Box(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .clip(shape)
                .background(OwlexColors.Background)
                .clickable(interactionSource = null, indication = null) {}
                // The card is not under the status bar: no room kept for it.
                .consumeWindowInsets(androidx.compose.foundation.layout.WindowInsets.statusBars)
        ) { content() }
    }
}
