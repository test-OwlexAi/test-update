package com.owlex.ai.ui.screens

import android.app.Activity
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.ui.theme.Iconsax

private val Black = Color(0xFF000000)
private val TextColor = Color(0xFFE6E6E6)
private val Dim = Color(0xFF8A8A8A)
private val PromptColor = Color(0xFF6CCB7A)
private val Bar = Color(0xFF151515)
private val Clay = Color(0xFFD97757)
private val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = TextColor)
private val Sans = TextStyle(fontFamily = FontFamily.SansSerif)

/** A green dot that fades in and out: Owly is using a terminal. */
@Composable
fun BlinkingDot(modifier: Modifier = Modifier, color: Color = Color(0xFF34C759)) {
    val alpha by rememberInfiniteTransition(label = "blink").animateFloat(
        initialValue = 1f, targetValue = 0.15f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "alpha"
    )
    Box(modifier.size(8.dp).alpha(alpha).clip(CircleShape).background(color))
}

/**
 * The terminal Owly works in, locked while it works: every command it runs and what it
 * prints, live. Nothing can be typed; once Owly is done, the real terminal opens from here.
 */
@Composable
fun ModelTerminalScreen(envKey: String, onBack: () -> Unit, onOpenTerminal: (LinuxEnv.Env) -> Unit) {
    val terms by LinuxEnv.modelTerms.collectAsState()
    val term = terms[envKey]

    // White status bar icons on the black page.
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val wasLight = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            if (wasLight != null) {
                controller.isAppearanceLightStatusBars = wasLight
                controller.isAppearanceLightNavigationBars = wasLight
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Black).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(Iconsax.ArrowLeft, "Back", Modifier.size(22.dp), tint = TextColor)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text("Owly's terminal", style = Sans, color = TextColor, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(term?.env?.label ?: "Linux", style = Sans, color = Dim, fontSize = 12.sp)
            }
            if (term?.running == true) {
                BlinkingDot()
                Spacer(Modifier.width(16.dp))
            }
        }

        val running = term?.running == true
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Bar)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (running) "🔒" else "✓", fontSize = 14.sp, color = if (running) TextColor else PromptColor)
            Spacer(Modifier.width(10.dp))
            Text(
                if (running) "Owly is working in this terminal. You can watch; typing is locked until it finishes."
                else "Owly is not running anything now.",
                Modifier.weight(1f), style = Sans, color = TextColor, fontSize = 13.sp
            )
            if (!running && term != null) {
                Spacer(Modifier.width(10.dp))
                Text(
                    "Open terminal",
                    Modifier.clip(RoundedCornerShape(50)).background(Clay).clickable { onOpenTerminal(term.env) }.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = Sans, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold
                )
            }
        }

        val text = buildAnnotatedString {
            val history = term?.history.orEmpty()
            history.lineSequence().forEach { line ->
                val at = line.indexOf("# ")
                if (line.startsWith("root@") && at > 0) {
                    withStyle(SpanStyle(color = PromptColor)) { append(line.substring(0, at + 2)) }
                    append(line.substring(at + 2))
                } else if (line.startsWith("[exit code") || line == "[stopped]") {
                    withStyle(SpanStyle(color = Clay)) { append(line) }
                } else append(line)
                append('\n')
            }
            if (term?.command != null) {
                withStyle(SpanStyle(color = PromptColor)) { append("root@${term.env.distro.id}:${LinuxEnv.shortCwd(term.cwd)}# ") }
                append(term.command.trimEnd())
                append('\n')
                if (term.live.isNotEmpty()) { append(term.live.trimEnd()); append("\n") }
                withStyle(SpanStyle(color = Dim)) { append("▌") }
            }
            if (term == null || (term.history.isEmpty() && term.command == null)) {
                withStyle(SpanStyle(color = Dim)) { append("Owly has not run any command here yet.") }
            }
        }
        val scroll = rememberScrollState()
        LaunchedEffect(text.length) { scroll.animateScrollTo(scroll.maxValue) }
        SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
            Text(
                text,
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                style = Mono
            )
        }
    }
}
