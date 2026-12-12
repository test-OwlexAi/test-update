package com.owlex.ai.ui.screens

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.owlex.ai.AppLog
import com.owlex.ai.llm.ChatController
import com.owlex.ai.llm.Gemini
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import com.owlex.ai.ui.theme.softShadow
import kotlinx.coroutines.delay
import java.io.File
import kotlin.random.Random
import kotlin.math.sin
import kotlin.math.PI
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import com.owlex.ai.llm.Attachments
import androidx.compose.ui.graphics.Path
import androidx.compose.runtime.snapshotFlow
import androidx.compose.animation.core.LinearEasing
import android.widget.Toast
import android.view.textclassifier.TextLanguage
import android.view.textclassifier.TextClassificationManager
import java.util.Locale

private const val TAG = "Voice"

// ---------------------------------------------------------------------------------------
// Recording a voice message
// ---------------------------------------------------------------------------------------

/** Records the microphone to an AAC file, and tells how loud it is right now. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    var file: File? = null
        private set

    /** [echoFree] records as a call does, so what the phone itself plays is mostly not heard. */
    fun start(target: File, echoFree: Boolean = false): Boolean = try {
        file = target
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        r.setAudioSource(if (echoFree) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioChannels(1)
        r.setAudioSamplingRate(16_000)
        r.setAudioEncodingBitRate(48_000)
        r.setOutputFile(target.path)
        r.prepare()
        r.start()
        recorder = r
        true
    } catch (e: Exception) {
        AppLog.w(TAG, "Could not start recording: ${e.message}")
        release()
        false
    }

    /** How loud the voice is, 0 to 1. */
    fun level(): Float {
        val amplitude = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
        // A soft curve, so a normal voice fills the bars without shouting.
        return (kotlin.math.sqrt(amplitude / 32767f) * 1.6f).coerceIn(0f, 1f)
    }

    /** Ends the recording; the file, or null if nothing usable was recorded. */
    fun stop(): File? {
        val r = recorder ?: return file?.takeIf { it.length() > 0 }
        recorder = null
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        return file?.takeIf { ok && it.length() > 0 }
    }

    fun release() {
        runCatching { recorder?.stop() }
        recorder?.release()
        recorder = null
    }
}

/**
 * The input bar while recording, as in the reference: x to throw it away, bars that move
 * with the voice, the square to stop (then "Aa" writes it down instead of sending it), and
 * the clay arrow to send it as a voice message.
 */
@Composable
fun RecordingBar(
    levels: List<Float>,
    recording: Boolean,
    working: Boolean,
    onCancel: () -> Unit,
    onStop: () -> Unit,
    onToText: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier
            .fillMaxWidth()
            .softShadow(RoundedCornerShape(50), 8.dp)
            .clip(RoundedCornerShape(50))
            .background(OwlexColors.Surface)
            .border(OwlexSize.Hairline, OwlexColors.Border, RoundedCornerShape(50))
            .padding(OwlexSpace.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoundAction("Throw away", onCancel, OwlexColors.Fill) {
            Icon(Iconsax.Add, null, Modifier.size(20.dp).rotate45(), tint = OwlexColors.TextPrimary)
        }
        Waveform(levels, Modifier.weight(1f).height(40.dp).padding(horizontal = OwlexSpace.sm))
        if (working) {
            Box(Modifier.size(OwlexSize.SendButton), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), color = OwlexColors.TextSecondary, strokeWidth = 2.dp)
            }
        } else if (recording) {
            RoundAction("Stop recording", onStop, OwlexColors.Fill) {
                Box(Modifier.size(14.dp).clip(RoundedCornerShape(3.dp)).background(OwlexColors.TextPrimary))
            }
        } else {
            RoundAction("Write it down instead", onToText, OwlexColors.Fill) {
                Text("Aa", style = OwlexType.Bar, color = OwlexColors.TextPrimary)
            }
        }
        Spacer(Modifier.width(OwlexSpace.xs))
        RoundAction("Send voice message", { if (!working) onSend() }, OwlexColors.Accent) {
            Icon(Iconsax.ArrowUp, null, Modifier.size(20.dp), tint = OwlexColors.OnAccent)
        }
    }
}

private fun Modifier.rotate45(): Modifier = this.rotate(45f)

@Composable
private fun RoundAction(description: String, onClick: () -> Unit, container: Color, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(OwlexSize.SendButton)
            .clip(CircleShape)
            .background(container)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) { content() }
}

/** Rounded bars, the newest on the right; tall in the middle of the row, as in the reference. */
@Composable
private fun Waveform(levels: List<Float>, modifier: Modifier = Modifier) {
    val color = OwlexColors.TextPrimary
    Canvas(modifier) {
        val barWidth = 3.5.dp.toPx()
        val gap = 3.dp.toPx()
        val count = ((size.width + gap) / (barWidth + gap)).toInt().coerceAtLeast(1)
        val shown = levels.takeLast(count)
        val start = size.width - shown.size * (barWidth + gap) + gap
        val minH = 5.dp.toPx()
        shown.forEachIndexed { i, level ->
            val h = minH + (size.height - minH) * level
            val x = start + i * (barWidth + gap)
            drawRoundRect(
                color, Offset(x, (size.height - h) / 2), Size(barWidth, h),
                CornerRadius(barWidth / 2, barWidth / 2)
            )
        }
    }
}

/** Keeps [levels] filled while [recorder] records: one new bar about every 70 ms. */
@Composable
fun RecordingLevels(recorder: VoiceRecorder, recording: Boolean, onLevel: (Float) -> Unit) {
    LaunchedEffect(recording) {
        while (recording) {
            onLevel(recorder.level())
            delay(70)
        }
    }
}

// ---------------------------------------------------------------------------------------
// Playing a voice message
// ---------------------------------------------------------------------------------------

/** Plays one recording at a time; playing another (or the same again) stops the first. */
object VoicePlayer {
    private var player: MediaPlayer? = null
    var playing by mutableStateOf<String?>(null)
        private set

    fun toggle(path: String) {
        val was = playing
        stop()
        if (was == path) return
        runCatching {
            player = MediaPlayer().apply {
                setDataSource(path)
                setOnCompletionListener { stop() }
                prepare()
                start()
            }
            playing = path
        }.onFailure { AppLog.w(TAG, "Could not play a voice message: ${it.message}"); stop() }
    }

    fun stop() {
        runCatching { player?.stop() }
        player?.release()
        player = null
        playing = null
    }
}

// ---------------------------------------------------------------------------------------
// Live voice chat
// ---------------------------------------------------------------------------------------

/** What a reply sounds like: without code, Markdown marks or links. */
private fun speakable(text: String): String = text
    .replace(Regex("```[\\s\\S]*?```"), " ")
    .replace(Regex("`([^`]*)`"), "$1")
    .replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1")
    .replace(Regex("[*_#>|]+"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

/** The language a reply is written in, so it is read out in that language. */
private suspend fun languageOf(context: Context, text: String): Locale = withContext(Dispatchers.Default) {
    if (Build.VERSION.SDK_INT >= 29) {
        runCatching {
            val classifier = context.getSystemService(TextClassificationManager::class.java).textClassifier
            val found = classifier.detectLanguage(TextLanguage.Request.Builder(text.take(600)).build())
            if (found.localeHypothesisCount > 0 && found.getConfidenceScore(found.getLocale(0)) > 0.5f)
                return@withContext Locale.forLanguageTag(found.getLocale(0).toLanguageTag())
        }
    }
    // By the letters it is written with.
    when {
        text.any { it in '؀'..'ۿ' } -> Locale("ar")
        text.any { it in 'Ѐ'..'ӿ' } -> Locale("ru")
        text.any { it in '֐'..'׿' } -> Locale("he")
        text.any { it in '぀'..'ヿ' } -> Locale.JAPANESE
        text.any { it in '가'..'힯' } -> Locale.KOREAN
        text.any { it in '一'..'鿿' } -> Locale.CHINESE
        text.any { it in 'ऀ'..'ॿ' } -> Locale("hi")
        else -> Locale.getDefault()
    }
}

private enum class LivePhase { Listening, Thinking, Speaking, Paused }

/**
 * Talking with Owly, as in the reference: the page fades to blue at the bottom, a wave
 * that moves with the voice, a big round mic that swells with it, a speaker button (Owly
 * reads its answers aloud, or not) and a black x to leave.
 *
 * It records, and when you stop speaking sends the recording as a voice message: Gemini
 * writes it down in whatever language it is spoken in, Owly answers, the answer is read
 * out in its own language, and it listens again. Tapping the mic pauses or resumes.
 */
@Composable
fun LiveVoice(chat: ChatController, model: Gemini.Model?, onClose: () -> Unit) {
    val context = LocalContext.current
    val recorder = remember { VoiceRecorder(context) }
    var phase by remember { mutableStateOf(LivePhase.Listening) }
    var paused by remember { mutableStateOf(false) }
    var speakerOn by remember { mutableStateOf(true) }
    var level by remember { mutableFloatStateOf(0f) }
    var speaking by remember { mutableStateOf(false) }
    val tts = remember { arrayOfNulls<TextToSpeech>(1) }
    var ttsReady by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        tts[0] = TextToSpeech(context) { status -> ttsReady = status == TextToSpeech.SUCCESS }.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { speaking = true }
                override fun onDone(utteranceId: String?) { speaking = false; level = 0f }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { speaking = false; level = 0f }
                // Each word gives the wave a push, so it moves with what is said.
                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    level = (0.45f + Random.nextFloat() * 0.5f).coerceAtMost(1f)
                }
            })
        }
        AppLog.i(TAG, "Live voice opened")
        onDispose {
            recorder.release()
            recorder.file?.delete()
            tts[0]?.stop()
            tts[0]?.shutdown()
            AppLog.i(TAG, "Live voice closed")
        }
    }

    // Listen, send, wait for the answer, read it out (stopping as soon as you speak over
    // it), and again.
    LaunchedEffect(paused) {
        if (paused) {
            recorder.release()
            recorder.file?.delete()
            tts[0]?.stop()
            speaking = false
            level = 0f
            phase = LivePhase.Paused
            return@LaunchedEffect
        }
        var noise = 0.15f
        // Follows the voice until it has been quiet for a while; true if something was said.
        // [already] is when speech began, if it began before this (over Owly's voice).
        suspend fun hear(already: Long): Boolean {
            val began = System.currentTimeMillis()
            var spokeAt = already
            var loudAt = already
            var loudTime = if (already != 0L) 300L else 0L
            while (true) {
                delay(60)
                val l = recorder.level()
                val now = System.currentTimeMillis()
                // What counts as speech is measured against the room's own noise.
                val loud = l > maxOf(0.3f, noise + 0.18f)
                if (loud) {
                    if (spokeAt == 0L) spokeAt = now
                    loudAt = now
                    loudTime += 60
                } else noise = noise * 0.95f + l * 0.05f
                level = l
                if (spokeAt != 0L && now - loudAt > 1300) break          // finished speaking
                if (spokeAt == 0L && now - began > 15_000) break          // nothing said: start over
                if (now - began > 90_000) break                            // a long one: send it
            }
            level = 0f
            return loudTime >= 300
        }
        var interruptedAt = 0L
        while (isActive) {
            if (interruptedAt == 0L) {
                snapshotFlow { chat.busy }.first { !it }
                if (!recorder.start(Attachments.newVoiceFile(), echoFree = true)) {
                    Toast.makeText(context, "Could not use the microphone", Toast.LENGTH_SHORT).show()
                    paused = true
                    return@LaunchedEffect
                }
            }
            phase = LivePhase.Listening
            val said = hear(interruptedAt)
            interruptedAt = 0L
            val recorded = recorder.stop()
            if (!said || recorded == null) { recorded?.delete(); recorder.file?.delete(); continue }
            phase = LivePhase.Thinking
            val before = chat.messages.size
            chat.sendVoice(Attachments.voice(recorded), model)
            // Wait for the whole answer (commands included) to be done.
            snapshotFlow { Triple(chat.busy, chat.messages.size, chat.messages.lastOrNull()) }
                .first { (busy, size, last) -> !busy && size > before + 1 && last != null && !last.fromUser && !last.streaming }
            delay(250)
            snapshotFlow { chat.busy }.first { !it }
            val reply = chat.messages.lastOrNull { !it.fromUser && !it.tool && !it.note }?.text?.let(::speakable).orEmpty()
            val engine = tts[0]
            if (!speakerOn || !ttsReady || engine == null || reply.isEmpty()) continue
            val language = languageOf(context, reply)
            engine.language = if (engine.isLanguageAvailable(language) >= TextToSpeech.LANG_AVAILABLE) language else Locale.getDefault()
            AppLog.i(TAG, "Reading the answer aloud in ${engine.language}")
            phase = LivePhase.Speaking
            speaking = true
            engine.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "reply")
            // Keep listening while it reads: speaking over it stops it, and what you say
            // is the next message (the recording has your first words already).
            val listening = recorder.start(Attachments.newVoiceFile(), echoFree = true)
            var loudFor = 0L
            while (speaking) {
                delay(60)
                level *= 0.85f   // each word's push dies away before the next
                if (!listening) continue
                val l = recorder.level()
                // Louder than Owly's own voice in the mic, for a moment.
                if (l > maxOf(0.5f, noise + 0.32f)) loudFor += 60 else loudFor = maxOf(0L, loudFor - 30)
                if (loudFor >= 240) {
                    engine.stop()
                    speaking = false
                    interruptedAt = System.currentTimeMillis()
                    AppLog.i(TAG, "Stopped reading: the user spoke")
                }
            }
            if (interruptedAt == 0L && listening) { recorder.release(); recorder.file?.delete() }
        }
    }

    val swell by animateFloatAsState(
        if (phase == LivePhase.Paused) 0f else level, spring(stiffness = 300f), label = "swell"
    )
    val drift by rememberInfiniteTransition(label = "wave").animateFloat(
        0f, (2 * PI).toFloat(), infiniteRepeatable(tween(3200, easing = LinearEasing)), label = "drift"
    )
    val thinking by rememberInfiniteTransition(label = "thinking").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "thinking"
    )
    val energy = if (phase == LivePhase.Thinking) 0.12f * thinking else swell

    Box(Modifier.fillMaxSize()) {
        BlueWave(
            energy, drift,
            Modifier
                .fillMaxWidth()
                .height(400.dp)
                .align(Alignment.BottomCenter)
                // Taps here do not reach the chat underneath.
                .clickable(interactionSource = null, indication = null) {}
        )
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = OwlexSpace.lg),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                when (phase) {
                    LivePhase.Listening -> "Listening"
                    LivePhase.Thinking -> "Owly is thinking"
                    LivePhase.Speaking -> "Owly is speaking"
                    LivePhase.Paused -> "Paused · tap to talk"
                },
                style = OwlexType.Label,
                color = Color(0xFF3A4A62)
            )
            Spacer(Modifier.height(OwlexSpace.md))
            Box(
                Modifier
                    .size(76.dp)
                    .scale(1f + 0.35f * swell)
                    .softShadow(CircleShape, 6.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (paused) 0.45f else 0.75f))
                    .clickable { paused = !paused }
                    .semantics { contentDescription = if (paused) "Listen again" else "Pause listening" },
                contentAlignment = Alignment.Center
            ) {
                Icon(Iconsax.Microphone, null, Modifier.size(30.dp), tint = Color(0xFF55647A).copy(alpha = if (paused) 0.5f else 1f))
            }
            Spacer(Modifier.height(OwlexSpace.lg))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.lg),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.6f))
                        .clickable {
                            speakerOn = !speakerOn
                            if (!speakerOn) { tts[0]?.stop(); speaking = false; level = 0f }
                        }
                        .semantics { contentDescription = if (speakerOn) "Do not read answers aloud" else "Read answers aloud" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(if (speakerOn) Iconsax.VolumeHigh else Iconsax.VolumeSlash, null, Modifier.size(24.dp), tint = Color(0xFF55647A))
                }
                Spacer(Modifier.width(OwlexSpace.md))
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF111111))
                        .clickable(onClick = onClose)
                        .semantics { contentDescription = "End voice chat" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Iconsax.Add, null, Modifier.size(26.dp).rotate45(), tint = Color.White)
                }
            }
        }
    }
}

/**
 * The blue at the bottom of live voice: soft waves whose height and swing follow
 * [energy] (the voice, 0 to 1), drifting sideways with [drift].
 */
@Composable
private fun BlueWave(energy: Float, drift: Float, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val layers = listOf(
            Triple(0.42f, 1.0f, listOf(Color(0x00C3D5EE), Color(0x99B7CCEA), Color(0xFFA2BEE4))),
            Triple(0.55f, -1.4f, listOf(Color(0x00A9C2E6), Color(0x8C9DBAE2), Color(0xFF8DAFDC))),
            Triple(0.68f, 1.9f, listOf(Color(0x0092B2DE), Color(0x6688A9D9), Color(0xCC7FA3D6)))
        )
        layers.forEachIndexed { i, (top, speed, colors) ->
            // Louder: the wave rises and swings more.
            val base = h * (top - 0.22f * energy)
            val swing = 8.dp.toPx() + 46.dp.toPx() * energy * (1f - i * 0.2f)
            val phase = drift * speed + i
            val path = Path().apply {
                moveTo(0f, h)
                var x = 0f
                while (x <= w + 8f) {
                    val t = x / w * 2 * PI.toFloat()
                    val y = base + swing * (0.6f * sin(t * 1.3f + phase) + 0.4f * sin(t * 2.6f - phase * 1.2f))
                    lineTo(x, y)
                    x += 8f
                }
                lineTo(w, h)
                close()
            }
            drawPath(path, Brush.verticalGradient(colors, startY = base - swing, endY = h))
        }
    }
}
