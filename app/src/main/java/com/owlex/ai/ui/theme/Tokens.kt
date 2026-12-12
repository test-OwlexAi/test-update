package com.owlex.ai.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.owlex.ai.R

/*
 * OwlexAi design tokens, taken from the reference screens (a warm, paper-like chat app):
 * off-white pages, a slightly darker side drawer, white cards with hairline borders, grey
 * pills, a black "New chat" capsule and a clay-orange send button. Every screen and
 * component reads from here; nothing hard-codes a color or a size of its own.
 */

/** The colors that change between light and dark mode. */
@Immutable
data class OwlexPalette(
    val isDark: Boolean,
    /** The page behind everything. */
    val background: Color,
    /** The side drawer, a shade darker than the page. */
    val drawer: Color,
    /** Cards, the composer, sheets' groups, menus. */
    val surface: Color,
    /** Grey circles and pills: the + button, the model pill, code. */
    val fill: Color,
    /** The selected row in the drawer. */
    val fillSelected: Color,
    /** Hairlines around white surfaces. */
    val border: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val textPlaceholder: Color,
    val textHint: Color,
    val icon: Color,
    val iconMuted: Color,
    /** The black capsule ("New chat"), white in dark mode. */
    val primary: Color,
    val onPrimary: Color,
    /** Clay orange: the send button. */
    val accent: Color,
    val onAccent: Color,
    /** The blue check of the picked model. */
    val check: Color,
    /** Small labels such as "Free". */
    val badge: Color,
    /** The user's message bubble. */
    val userBubble: Color,
    val menu: Color,
    val scrim: Color
)

val LightPalette = OwlexPalette(
    isDark = false,
    background = Color(0xFFF8F8F6),
    drawer = Color(0xFFF3F3EF),
    surface = Color(0xFFFFFFFF),
    fill = Color(0xFFF0EFEA),
    fillSelected = Color(0xFFDEDEDA),
    border = Color(0xFFE8E7E3),
    divider = Color(0xFFE5E4DF),
    textPrimary = Color(0xFF141413),
    textSecondary = Color(0xFF6B6B66),
    textTertiary = Color(0xFF8C8B86),
    textPlaceholder = Color(0xFF9A9993),
    textHint = Color(0xFF9A9993),
    icon = Color(0xFF141413),
    iconMuted = Color(0xFF6B6B66),
    primary = Color(0xFF121212),
    onPrimary = Color(0xFFFFFFFF),
    accent = Color(0xFFC96442),
    onAccent = Color(0xFFFFFFFF),
    check = Color(0xFF3266D4),
    badge = Color(0xFFEDEDE9),
    userBubble = Color(0xFFF0EFEA),
    menu = Color(0xFFFFFFFF),
    scrim = Color(0x66000000)
)

val DarkPalette = OwlexPalette(
    isDark = true,
    background = Color(0xFF262624),
    drawer = Color(0xFF1F1E1D),
    surface = Color(0xFF30302E),
    fill = Color(0xFF3A3A37),
    fillSelected = Color(0xFF454542),
    border = Color(0xFF3D3D3A),
    divider = Color(0xFF3A3936),
    textPrimary = Color(0xFFECECE9),
    textSecondary = Color(0xFFA6A59F),
    textTertiary = Color(0xFF8A8984),
    textPlaceholder = Color(0xFF7E7D78),
    textHint = Color(0xFF7E7D78),
    icon = Color(0xFFECECE9),
    iconMuted = Color(0xFFA6A59F),
    primary = Color(0xFFECECE9),
    onPrimary = Color(0xFF141413),
    accent = Color(0xFFD97757),
    onAccent = Color(0xFFFFFFFF),
    check = Color(0xFF6A9BF4),
    badge = Color(0xFF3A3A37),
    userBubble = Color(0xFF141413),
    menu = Color(0xFF30302E),
    scrim = Color(0x99000000)
)

val LocalOwlexPalette = staticCompositionLocalOf { LightPalette }

object OwlexColors {
    val Background: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.background
    val Drawer: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.drawer
    val Surface: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.surface
    val Fill: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.fill
    val FillSelected: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.fillSelected
    val Border: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.border
    val Divider: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.divider

    val TextPrimary: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.textPrimary
    val TextSecondary: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.textSecondary
    val TextTertiary: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.textTertiary
    val TextPlaceholder: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.textPlaceholder
    val TextHint: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.textHint
    val Icon: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.icon
    val IconMuted: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.iconMuted

    val Primary: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.primary
    val OnPrimary: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.onPrimary
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.accent
    val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.onAccent
    val Check: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.check
    val Badge: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.badge
    val UserBubble: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.userBubble
    val Menu: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.menu
    val Scrim: Color @Composable @ReadOnlyComposable get() = LocalOwlexPalette.current.scrim

    /** The round avatar at the bottom of the drawer. */
    val Avatar = Color(0xFF6D5FDB)
    /** Links in replies. */
    val Blue = Color(0xFF3266D4)
    val Success = Color(0xFF2E9E5B)
    val Error = Color(0xFFD64545)
}

object OwlexSpace {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 48.dp
}

object OwlexSize {
    val RoundButton = 44.dp          // top bar circles, drawer search
    val RoundButtonIcon = 22.dp
    val TopBar = 56.dp
    val DrawerWidth = 304.dp
    val DrawerRow = 52.dp            // "Chats", "Projects"… pills in the drawer
    val DrawerIcon = 22.dp
    val ListRow = 60.dp              // rows in grouped cards
    val ComposerAction = 40.dp       // + and send circles
    val SendButton = 40.dp
    val ModelPill = 36.dp
    val NewChatPill = 48.dp
    val Avatar = 40.dp
    val PrimaryButton = 52.dp
    val SheetHandle = 36.dp
    val EdgeFade = 24.dp             // fog at the top and bottom of scrolling areas
    val Hairline = 1.dp
}

object OwlexRadius {
    val Bubble = 20.dp
    val Card = 20.dp                 // grouped list cards
    val Composer = 28.dp
    val Sheet = 28.dp
    val Menu = 16.dp
    val Drawer = 32.dp               // right corners of the drawer
    val Small = 10.dp                // code, file boxes

    val BubbleShape: Shape = RoundedCornerShape(Bubble)
    val CardShape: Shape = RoundedCornerShape(Card)
    val TileShape: Shape = RoundedCornerShape(Card)
    val ComposerShape: Shape = RoundedCornerShape(Composer)
    val SheetShape: Shape = RoundedCornerShape(topStart = Sheet, topEnd = Sheet)
    val MenuShape: Shape = RoundedCornerShape(Menu)
    val DrawerShape: Shape = RoundedCornerShape(topEnd = Drawer, bottomEnd = Drawer)
    val SmallShape: Shape = RoundedCornerShape(Small)
    val PillShape: Shape = RoundedCornerShape(50)
    val Circle: Shape = CircleShape
}

object OwlexType {
    // Comic Neue: the free (OFL) remake of Comic Sans MS. Medium falls back to Regular and
    // SemiBold to Bold.
    val Family = FontFamily(
        Font(R.font.comic_neue_regular, FontWeight.Normal),
        Font(R.font.comic_neue_bold, FontWeight.Bold)
    )

    /** "OwlexAi" at the top of the drawer, in a serif like the reference. */
    val Wordmark = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.3).sp)
    val Display = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.3).sp)
    val Title = TextStyle(fontFamily = Family, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp)
    val Greeting = TextStyle(fontFamily = Family, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 24.sp)
    val GreetingSub = TextStyle(fontFamily = Family, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 24.sp)
    val Tile = TextStyle(fontFamily = Family, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 22.sp)
    val Button = TextStyle(fontFamily = Family, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp)
    /** Centered title of the top bar. */
    val TopTitle = TextStyle(fontFamily = Family, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 22.sp)
    /** The grey line under it. */
    val TopSubtitle = TextStyle(fontFamily = Family, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 16.sp)
    /** Drawer rows and list titles. */
    val Row = TextStyle(fontFamily = Family, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 22.sp)
    val CardTitle = TextStyle(fontFamily = Family, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 21.sp)
    /** Messages and replies. */
    val Body = TextStyle(fontFamily = Family, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp)
    val Bar = TextStyle(fontFamily = Family, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 22.sp)
    val Hint = TextStyle(fontFamily = Family, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 19.sp)
    /** Section labels such as "Recents". */
    val Label = TextStyle(fontFamily = Family, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 18.sp)
    val Badge = TextStyle(fontFamily = Family, fontWeight = FontWeight.Bold, fontSize = 12.sp, lineHeight = 16.sp)
    val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
}

/** The soft shadow under the composer, the drawer's search circle and menus. */
fun Modifier.softShadow(shape: Shape, elevation: Dp = 10.dp): Modifier = shadow(
    elevation = elevation,
    shape = shape,
    clip = false,
    ambientColor = Color.Black.copy(alpha = 0.04f),
    spotColor = Color.Black.copy(alpha = 0.10f)
)
