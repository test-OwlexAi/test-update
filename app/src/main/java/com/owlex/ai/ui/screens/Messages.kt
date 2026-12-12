package com.owlex.ai.ui.screens

import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.horizontalScroll

import com.owlex.ai.ui.theme.Iconsax
import androidx.compose.ui.graphics.luminance
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.owlex.ai.ui.markdown.CodeColors
import com.owlex.ai.ui.markdown.CodeHighlighter
import com.owlex.ai.ui.theme.LocalOwlexPalette
import com.owlex.ai.ui.markdown.MarkdownView
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.remember
import androidx.compose.material3.Icon
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.clickable
import android.widget.Toast
import android.content.ClipboardManager
import android.content.ClipData
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.owlex.ai.llm.ChatMessage
import com.owlex.ai.ui.components.edgeFade
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import com.owlex.ai.ui.theme.OwlexRadius
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints

/** What the list shows: the user's messages, and one answer after each. */
private sealed interface Item {
    val key: Any

    class User(val message: ChatMessage) : Item { override val key: Any = message.id }

    /**
     * Everything Owly did for one message of the user's, in one place and in order: its words,
     * the commands and tools between them, notes. Its buttons come once, when it is all done.
     */
    class Answer(
        val messages: List<ChatMessage>,
        val running: Boolean,
        val isLast: Boolean,
        val canRegenerate: Boolean,
        /** The first message of this answer: writing it again starts there. */
        val answerStart: Long,
        override val key: Any
    ) : Item
}

/** Groups each answer as one: the steps stay where they happened, between its words. */
private fun rowsOf(messages: List<ChatMessage>, busy: Boolean): List<Item> {
    val out = mutableListOf<Item>()
    var i = 0
    while (i < messages.size) {
        val m = messages[i]
        if (m.fromUser) { out += Item.User(m); i++; continue }
        var end = i
        while (end < messages.size && !messages[end].fromUser) end++
        val answer = messages.subList(i, end).toList()
        val isLast = end == messages.size
        // Keyed by the user's message before it: the answer's own first message can go (an empty
        // reply is removed at the end), and the row must not be made again when it does.
        val key = "answer-" + (if (i > 0) messages[i - 1].id else answer.first().id)
        out += Item.Answer(answer, running = isLast && busy, isLast = isLast, canRegenerate = isLast && !busy && !answer.first().note,
            answerStart = answer.first().id, key = key)
        i = end
    }
    // While Owly starts, before its first message exists: its answer is already there.
    if (busy && messages.lastOrNull()?.fromUser == true) {
        out += Item.Answer(emptyList(), running = true, isLast = true, canRegenerate = false, answerStart = 0L, key = "answer-" + messages.last().id)
    }
    return out
}

/** The messages of a chat, newest at the bottom, following the reply as it is written. */
@Composable
internal fun Conversation(
    messages: List<ChatMessage>, busy: Boolean, onRegenerate: (fromId: Long) -> Unit, onOpenCode: (() -> Unit)? = null,
    onRetry: () -> Unit = {},
    onUndo: (Long) -> Unit = {},
    onAnswer: (id: Long, answer: com.owlex.ai.llm.ChatController.Answer) -> Unit = { _, _ -> },
    onAnswerQuestions: (id: Long, answers: String?) -> Unit = { _, _ -> }
) {
    val listState = rememberLazyListState()
    val last = messages.lastOrNull { it.tasks == null }
    val lastLength = (last?.text?.length ?: 0) + (last?.output?.length ?: 0)
    // Task lists show above the input, not in the conversation.
    val rows = rowsOf(messages.filter { it.tasks == null }, busy)
    var following by remember { mutableStateOf(true) }
    // Follow the reply as it grows, unless the user scrolled up to read.
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) following = false
        else if (!listState.canScrollForward) following = true
    }
    // A message of the user's goes back to following; Owly's steps do not move the page
    // while the user reads them.
    LaunchedEffect(messages.size) { if (last?.fromUser == true) following = true }
    LaunchedEffect(messages.size, lastLength, rows.size) {
        if (rows.isNotEmpty() && following) listState.scrollToItem(rows.lastIndex, Int.MAX_VALUE)
    }
    // The words of a reply come in gradually: keep the bottom in view while they do.
    LaunchedEffect(busy) {
        while (true) {
            kotlinx.coroutines.delay(if (busy) 50 else 120)
            if (following && !listState.isScrollInProgress && listState.canScrollForward) {
                val n = listState.layoutInfo.totalItemsCount
                if (n > 0) listState.scrollToItem(n - 1, Int.MAX_VALUE)
            } else if (!busy && (!following || !listState.canScrollForward)) break
        }
    }

    val scope = rememberCoroutineScope()
    val asking = messages.lastOrNull { it.permission == "ask" }
    val questioning = messages.lastOrNull { it.questions != null && it.streaming }
    CompositionLocalProvider(LocalFileActions provides remember(onUndo, onOpenCode) { FileActions(onUndo, onOpenCode) }) {
    Column(Modifier.fillMaxSize()) {
    Box(Modifier.weight(1f).fillMaxWidth()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().edgeFade(),
        contentPadding = PaddingValues(horizontal = OwlexSpace.lg, vertical = OwlexSize.EdgeFade),
        verticalArrangement = Arrangement.spacedBy(OwlexSpace.lg)
    ) {
        items(rows, key = { it.key }) { item ->
            when (item) {
                is Item.User -> UserMessage(item.message)
                is Item.Answer -> AnswerView(
                    item, onOpenCode,
                    onRegenerate = { onRegenerate(item.answerStart) },
                    onRetry = onRetry,
                    onOpened = { following = false }
                )
            }
        }
    }
    // Back down to the newest message, once scrolled away from it.
    androidx.compose.animation.AnimatedVisibility(
        visible = listState.canScrollForward && !following,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = OwlexSpace.md),
        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.8f),
        exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.8f)
    ) {
        ScrollDownButton({
            following = true
            scope.launch {
                if (rows.isNotEmpty()) {
                    listState.animateScrollToItem(rows.lastIndex)
                    listState.scrollToItem(rows.lastIndex, Int.MAX_VALUE)
                }
            }
        })
    }
    }
    // A step waiting for the user's OK, or Owly's questions: fixed just above the input, never
    // in the middle of the conversation, whatever is scrolled.
    val card = asking ?: questioning
    androidx.compose.animation.AnimatedVisibility(
        visible = card != null,
        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(expandFrom = Alignment.Bottom),
        exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically(shrinkTowards = Alignment.Bottom)
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = OwlexSpace.lg).padding(bottom = OwlexSpace.sm)
        ) {
            when {
                asking != null -> androidx.compose.runtime.key(asking.id) { PermissionCard(asking, onAnswer) }
                questioning != null -> androidx.compose.runtime.key(questioning.id) { QuestionsCard(questioning, onAnswerQuestions) }
            }
        }
    }
    }
    }
}

/**
 * A reply as shown: its words up to the first step (the ```run, ```mcp or ```ask block is drawn
 * as a step instead, and what follows it was written before its result). Task lists are left
 * out, and so is a fence still being written ("``", "```m"), so no block flashes up and goes.
 */
private fun shownText(text: String): String {
    var t = com.owlex.ai.llm.APP_ECHO.replace(TASK_LIST.replace(text, ""), "")
    val at = listOf(t.indexOf("```run"), t.indexOf("```mcp"), t.indexOf("```ask"), t.indexOf("```tasks")).filter { it >= 0 }.minOrNull()
    if (at != null) t = t.substring(0, at)
    PARTIAL_FENCE.find(t)?.let { m -> if (STEP_FENCES.any { it.startsWith(m.groupValues[2]) }) t = t.substring(0, m.range.first) }
    // What older versions put in a reply in place of a tool, and the model copied: not shown.
    return t.replace(Regex("""\[(?:called [^\]\n]{1,80}|asked the user)\]"""), "").replace(Regex("\n{3,}"), "\n\n").trimEnd()
}

/** A whole task list, as text or as a call: taken out of the words. */
private val TASK_LIST = Regex("```(?:tasks[ \\t]*\\n[\\s\\S]*?|mcp[ \\t]*\\n\\s*\\{\\s*\"tool\"\\s*:\\s*\"update_tasks\"[\\s\\S]*?)\\n?```")
/** The end of a reply that is the start of a fence: "`", "```", "```mc". */
private val PARTIAL_FENCE = Regex("(^|\\n)[ \\t]*(`{1,3}[a-z]*)$")
private val STEP_FENCES = listOf("```run", "```mcp", "```ask", "```tasks")

/** The user's message: a grey bubble on the right, at most four fifths of the width. */
@Composable
private fun UserMessage(message: ChatMessage) {
    val text = message.text
    val context = LocalContext.current
    if (message.voice) { VoiceBubble(message); return }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        // Attached pictures and documents, above the words, as square tiles.
        if (message.attachments.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs)
            ) {
                message.attachments.forEach { a -> AttachmentTile(a, 112.dp, onClick = { openAttachment(context, a) }) }
            }
            if (text.isNotEmpty()) Spacer(Modifier.height(OwlexSpace.xs))
        }
        if (text.isNotEmpty()) {
            UserBubble(text)
            Row(Modifier.offset(x = 8.dp)) {
                ReplyAction(Iconsax.Copy, "Copy") {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Message", text))
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

/** A voice message: a microphone and the words that were said. A tap plays the recording. */
@Composable
private fun VoiceBubble(message: ChatMessage) {
    val audio = message.attachments.firstOrNull()
    val playing = audio != null && VoicePlayer.playing == audio.path
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Row(
            Modifier
                .widthIn(max = maxWidth * 0.82f)
                .clip(OwlexRadius.BubbleShape)
                .background(OwlexColors.UserBubble)
                .clickable(enabled = audio != null) { audio?.let { VoicePlayer.toggle(it.path) } }
                .padding(horizontal = OwlexSpace.md, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs)
        ) {
            Icon(
                if (playing) Iconsax.VolumeHigh else Iconsax.Microphone,
                contentDescription = if (playing) "Playing" else "Voice message",
                Modifier.size(18.dp),
                tint = OwlexColors.TextPrimary
            )
            Text(
                message.status ?: message.text,
                style = OwlexType.Body,
                color = if (message.status != null) OwlexColors.TextSecondary else OwlexColors.TextPrimary
            )
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    // A long message folds to its first lines; a tap on "Show more" opens it.
    var open by rememberSaveable(text.hashCode()) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    val long = cut || open
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier
                .widthIn(max = maxWidth * 0.82f)
                .clip(OwlexRadius.BubbleShape)
                .background(OwlexColors.UserBubble)
                .animateContentSize()
                .padding(horizontal = OwlexSpace.md, vertical = 10.dp)
        ) {
            SelectionContainer {
                Text(
                    text,
                    style = OwlexType.Body,
                    color = OwlexColors.TextPrimary,
                    maxLines = if (open) Int.MAX_VALUE else USER_LINES,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!open) cut = it.hasVisualOverflow }
                )
            }
            if (long) {
                Row(
                    Modifier
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { open = !open }
                        .padding(vertical = 2.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (open) "Show less" else "Show more", style = OwlexType.Hint, color = OwlexColors.TextSecondary)
                    Spacer(Modifier.width(4.dp))
                    Icon(Iconsax.ChevronDown, null, Modifier.size(14.dp).rotate(if (open) 180f else 0f), tint = OwlexColors.TextSecondary)
                }
            }
        }
    }
}

/** How many lines of a long message of the user's show before "Show more". */
private const val USER_LINES = 8

/** A reply that asked for a step (a command, a tool, questions, the task list): its words go with the steps. */
private fun isStepReply(m: ChatMessage): Boolean =
    !m.tool && !m.note && STEP_FENCES.any { m.text.contains(it) }

/**
 * Words still being written that may turn out to be a step's few words ("I'll create the
 * file:") rather than the answer. They stay out of the page until they are clearly the answer,
 * so nothing shows and then goes: short words are said in the line above instead.
 */
private fun looksLikeAnswer(text: String): Boolean =
    text.length >= 280 || text.contains("\n\n") || text.contains("```") || text.contains("\n- ") || text.contains("\n|") || text.contains("\n#")

/**
 * Owly's answer: one line for all its work, which opens with a tap to show every step in
 * order; under it the answer's words, notes, what changed in files, and at the end, once
 * everything is done, copy and write again, or "Try again" when it stopped on a problem.
 */
@Composable
private fun AnswerView(
    item: Item.Answer,
    onOpenCode: (() -> Unit)?,
    onRegenerate: () -> Unit,
    onRetry: () -> Unit,
    onOpened: () -> Unit
) {
    val context = LocalContext.current
    val messages = item.messages
    // Words once on the page stay there, even if a step comes after them.
    val onPage = remember(item.key) { HashSet<Long>() }
    val lastStep = messages.indexOfLast { it.tool || (isStepReply(it) && it.id !in onPage) }
    val steps = if (lastStep >= 0) messages.subList(0, lastStep + 1).filter { !it.note && it.id !in onPage } else emptyList()
    val stuck = if (lastStep >= 0) messages.subList(0, lastStep + 1).filter { it.note || it.id in onPage } else emptyList()
    val after = stuck + messages.drop(lastStep + 1)
    // The newest words while they may still be a step's: said in the line, not on the page yet.
    val pending = after.lastOrNull()?.takeIf {
        item.running && it.streaming && !it.note && it.id !in onPage && !looksLikeAnswer(shownText(it.text))
    }
    val body = after.filter { it !== pending && (it.note || shownText(it.text).isNotBlank()) }
    body.forEach { if (!it.note) onPage += it.id }
    // The line is busy while Owly works on steps or thinks, not while its answer is coming.
    val writing = body.lastOrNull()?.let { it.streaming && !it.note } == true
    val working = item.running && !writing
    val said = pending?.let { shownText(it.text).lineSequence().firstOrNull { l -> l.isNotBlank() }?.trim()?.trimEnd(':', '.', '…', ' ')?.take(90)?.ifEmpty { null } }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OwlexSpace.sm)) {
        if (steps.isNotEmpty()) {
            Activity(item.key, steps, running = working, said = said, status = pending?.status, onOpenCode = onOpenCode, onOpened = onOpened)
        } else if (working) {
            Working(said ?: pending?.status ?: messages.lastOrNull { it.streaming }?.status)
        }
        body.forEach { m ->
            androidx.compose.runtime.key(m.id) {
                if (m.note) Text(m.text, Modifier.fillMaxWidth(), style = OwlexType.Body,
                    color = if (m.failed) OwlexColors.Error else OwlexColors.TextTertiary)
                else Words(m, onOpenCode)
            }
        }
        // What this answer changed in files, in one line.
        val changes = messages.filter { it.mcpTool in com.owlex.ai.llm.FileTools.CHANGES && it.exitCode == 0 && !it.undone }
        if (!item.running && changes.isNotEmpty()) {
            val files = changes.mapNotNull { it.file }.distinct().size
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Iconsax.Document, null, Modifier.size(14.dp), tint = OwlexColors.TextTertiary)
                Spacer(Modifier.width(6.dp))
                Text(if (files == 1) "Changed 1 file" else "Changed $files files", style = OwlexType.Hint, color = OwlexColors.TextSecondary)
                Spacer(Modifier.width(6.dp))
                Counts(changes.sumOf { it.added }, changes.sumOf { it.removed })
            }
        }
        // The buttons come once, when everything is done.
        if (!item.running && messages.isNotEmpty()) {
            val stopped = item.isLast && messages.last().failed
            // Tasks still to do in the newest task list: the work stopped before the end.
            val unfinished = item.isLast && remember(messages.lastOrNull { it.tasks != null }?.tasks) {
                val tasks = messages.lastOrNull { it.tasks != null }?.tasks
                runCatching {
                    val list = org.json.JSONArray(tasks)
                    (0 until list.length()).any { list.getJSONObject(it).optString("status") != "done" }
                }.getOrDefault(false)
            }
            val goOn = unfinished || (stopped && messages.last().text.startsWith("Owly paused"))
            val failed = stopped || goOn
            val words = messages.filter { !it.tool && !it.note }.joinToString("\n\n") { shownText(it.text) }.trim()
            Row(Modifier.offset(x = if (failed) 0.dp else (-8).dp), verticalAlignment = Alignment.CenterVertically) {
                if (failed) {
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(OwlexColors.Fill).clickable(onClick = onRetry)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(if (goOn) Iconsax.Play else Iconsax.Refresh, null, Modifier.size(16.dp), tint = OwlexColors.TextPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text(if (goOn) "Continue" else "Try again", style = OwlexType.Body, color = OwlexColors.TextPrimary)
                    }
                    Spacer(Modifier.width(OwlexSpace.xs))
                }
                if (words.isNotBlank()) ReplyAction(Iconsax.Copy, "Copy") {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Owly", words))
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                }
                if (item.canRegenerate && !(stopped && !goOn)) ReplyAction(Iconsax.Refresh, "Write again", onRegenerate)
            }
        }
    }
}

/** Some of Owly's words, coming in at a steady pace; a file it is writing shows as it comes. */
@Composable
private fun Words(message: ChatMessage, onOpenCode: (() -> Unit)?) {
    val shown = smoothText(message.id, shownText(message.text), message.streaming)
    val live = if (message.streaming) remember(message.text) { liveWriteOf(message.text) } else null
    if (shown.isBlank() && live == null) {
        // The words are on their way: a moment before the first letters show.
        if (message.streaming) Working(message.status)
        return
    }
    Column(Modifier.fillMaxWidth()) {
        if (shown.isNotBlank()) SelectionContainer { MarkdownView(shown) }
        if (live != null) LiveFile(message.id, live.first, live.second, message.cwd, onOpenCode)
    }
}

/** What a command does, read from its text, to show it the way it reads best. */
private sealed interface Action {
    data class WriteFile(val path: String, val content: String, val append: Boolean) : Action
    data class MakeDir(val path: String) : Action
    data object Command : Action
}

private val HEREDOC = Regex("""^\s*(?:cat|tee)\s*(>>?)?\s*([^\s<>|;&]+)\s*<<-?\s*['"]?(\w+)['"]?[ \t]*\n([\s\S]*?)\n\3\s*$""")
private val ECHO = Regex("""^\s*(?:echo|printf)\s+(['"])([\s\S]*)\1\s*(>>?)\s*([^\s<>|;&]+)\s*$""")
private val MKDIR = Regex("""^\s*mkdir\s+(?:-p\s+)?([^\s;&|]+)\s*$""")

private fun actionOf(command: String): Action {
    HEREDOC.find(command)?.let { return Action.WriteFile(it.groupValues[2], it.groupValues[4], it.groupValues[1] == ">>") }
    ECHO.find(command)?.let { return Action.WriteFile(it.groupValues[4], it.groupValues[2].replace("\\n", "\n"), it.groupValues[3] == ">>") }
    MKDIR.find(command)?.let { return Action.MakeDir(it.groupValues[1]) }
    return Action.Command
}

/** "Ran 3 commands, wrote 2 files, created a folder". */
private fun summary(tools: List<ChatMessage>): String {
    var commands = 0; var files = 0; var folders = 0
    val used = tools.mapNotNull { it.mcpTool }.filter { it !in com.owlex.ai.llm.FileTools.NAMES && it != "undo" && it != SKILL_TOOL }.map(::connectorName).distinct()
    val skills = tools.filter { it.mcpTool == SKILL_TOOL && it.exitCode == 0 }.mapNotNull { it.command }.distinct()
    val asked = tools.filter { it.questions != null }.sumOf { q -> runCatching { org.json.JSONArray(q.questions).length() }.getOrDefault(1) }
    var changed = 0; var read = 0
    tools.filter { it.mcpTool in com.owlex.ai.llm.FileTools.NAMES }.forEach { if (it.mcpTool in com.owlex.ai.llm.FileTools.CHANGES) changed++ else read++ }
    files += changed
    // Commands only: the task list's own entries are not steps.
    tools.filter { it.mcpTool == null && it.questions == null && it.command != null }.forEach {
        when (actionOf(it.command.orEmpty())) {
            is Action.WriteFile -> files++
            is Action.MakeDir -> folders++
            Action.Command -> commands++
        }
    }
    fun count(n: Int, one: String, many: String) = if (n == 1) one else "$n $many"
    val parts = buildList {
        if (commands > 0) add("ran " + count(commands, "a command", "commands"))
        if (files > 0) add("wrote " + count(files, "a file", "files"))
        if (folders > 0) add("created " + count(folders, "a folder", "folders"))
        if (read > 0) add("looked at " + count(read, "a file", "files"))
        if (skills.isNotEmpty()) add("followed " + (if (skills.size == 1) "the skill " else "the skills ") + skills.joinToString(", "))
        if (used.isNotEmpty()) add("used " + used.joinToString(", "))
        if (asked > 0) add("asked " + count(asked, "a question", "questions"))
    }
    return parts.joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { "Worked" }
}

/** One step's line while it happens: "Running `python3 app.py`", "Writing app.py". */
private fun liveLabel(step: ChatMessage): String = when {
    step.permission == "ask" -> "Waiting for your permission"
    step.questions != null -> "Waiting for your answers"
    step.tool && step.mcpTool?.endsWith(".add_connector") == true -> step.status ?: "Adding ${connectorName(step.mcpTool)}"
    step.tool && step.mcpTool in com.owlex.ai.llm.FileTools.NAMES -> "Working on ${step.file?.substringAfterLast('/') ?: "files"}"
    step.tool && step.mcpTool == SKILL_TOOL -> "Reading the skill ${step.command.orEmpty()}"
    step.tool && step.mcpTool != null -> "Using ${connectorName(step.mcpTool)}"
    step.tool -> when (val a = actionOf(step.command.orEmpty())) {
        is Action.WriteFile -> "Writing ${a.path.substringAfterLast('/')}"
        is Action.MakeDir -> "Creating ${a.path}"
        Action.Command -> "Running ${step.command.orEmpty().lineSequence().first().take(60)}"
    }
    else -> liveWriteOf(step.text)?.let { "Writing ${it.first.substringAfterLast('/')}" } ?: step.status ?: "Thinking"
}

/**
 * The work behind one answer, folded into a line: while it runs, what it is doing now;
 * afterwards, a summary. A tap opens the timeline of everything it said, ran and wrote.
 */
@Composable
private fun Activity(
    key: Any,
    steps: List<ChatMessage>,
    running: Boolean,
    said: String?,
    status: String?,
    onOpenCode: (() -> Unit)?,
    onOpened: () -> Unit = {}
) {
    var open by rememberSaveable(key.toString()) { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    val tools = steps.filter { it.tool }
    val failed = tools.count { !it.streaming && it.exitCode != null && it.exitCode != 0 }
    val current = steps.lastOrNull { it.streaming }
    // While it works: what it does now, or what it just said it will do.
    val title = if (running) current?.takeIf { it.tool || said == null }?.let(::liveLabel) ?: said ?: status ?: "Thinking" else summary(tools)

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { open = !open; if (open) onOpened() }
                .padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (running) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = OwlexColors.TextTertiary)
            } else {
                Icon(Iconsax.Terminal, null, Modifier.size(16.dp), tint = OwlexColors.TextTertiary)
            }
            Spacer(Modifier.width(OwlexSpace.xs))
            Text(
                title + if (running && !title.endsWith("…")) "…" else "",
                Modifier.weight(1f, fill = false),
                style = OwlexType.Body,
                color = OwlexColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!running && failed > 0) {
                Spacer(Modifier.width(6.dp))
                Text("$failed failed", style = OwlexType.Hint, color = OwlexColors.Error)
            }
            Spacer(Modifier.width(4.dp))
            Icon(Iconsax.ChevronDown, if (open) "Hide" else "Show", Modifier.size(16.dp).rotate(rotation), tint = OwlexColors.TextTertiary)
        }
        AnimatedVisibility(open) {
            Column(Modifier.fillMaxWidth().padding(top = OwlexSpace.xs)) {
                steps.forEachIndexed { index, step -> Step(step, isLast = index == steps.lastIndex, onOpenCode) }
            }
        }

    }
}

/** One entry of the timeline: an icon on a thin line, then the step. */
@Composable
private fun Step(step: ChatMessage, isLast: Boolean, onOpenCode: (() -> Unit)?) {
    val said = if (step.tool) "" else smoothText(step.id, shownText(step.text), step.streaming)
    val live = if (!step.tool && step.streaming) remember(step.text) { liveWriteOf(step.text) } else null
    if (!step.tool && said.isBlank() && live == null) return
    if (step.mcpTool == "undo") return
    val isFile = step.mcpTool in com.owlex.ai.llm.FileTools.NAMES
    val brand = step.mcpTool?.takeIf { !isFile && it != SKILL_TOOL }?.let(::brandOf)
    val icon = when {
        step.mcpTool == SKILL_TOOL -> Iconsax.Lamp
        brand != null -> brand.icon
        isFile -> if (step.mcpTool == com.owlex.ai.llm.FileTools.LIST || step.mcpTool == com.owlex.ai.llm.FileTools.SEARCH) Iconsax.Folder else Iconsax.Document
        step.questions != null -> Iconsax.Question
        !step.tool -> Iconsax.MessageText
        else -> when (actionOf(step.command.orEmpty())) {
            is Action.WriteFile -> Iconsax.Document
            is Action.MakeDir -> Iconsax.Folder
            Action.Command -> Iconsax.Terminal
        }
    }
    val line = OwlexColors.Border
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(22.dp).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            if (!isLast) Box(Modifier.padding(top = 22.dp).width(1.dp).fillMaxHeight().background(line))
            Box(
                Modifier.padding(top = 2.dp).size(20.dp).clip(CircleShape).background(OwlexColors.Fill),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, Modifier.size(12.dp), tint = brand?.color?.takeIf { it.luminance() in 0.12f..0.85f } ?: if (brand != null) OwlexColors.TextPrimary else OwlexColors.TextTertiary)
            }
        }
        Spacer(Modifier.width(OwlexSpace.sm))
        Column(Modifier.weight(1f).padding(bottom = OwlexSpace.md)) {
            if (step.tool) ToolStep(step)
            else {
                if (said.isNotBlank()) SelectionContainer { MarkdownView(said, color = OwlexColors.TextSecondary) }
                if (live != null) LiveFile(step.id, live.first, live.second, step.cwd, onOpenCode)
            }
        }
    }
}

/** A command in the timeline: its line, and a tap shows the file it wrote or the terminal. */
@Composable
private fun ToolStep(step: ChatMessage) {
    if (step.mcpTool in com.owlex.ai.llm.FileTools.NAMES) { FileToolStep(step); return }
    if (step.mcpTool == SKILL_TOOL) { SkillStep(step); return }
    if (step.mcpTool != null) { ConnectorStep(step); return }
    if (step.questions != null) { QuestionsStep(step); return }
    val command = step.command ?: return
    val action = remember(command) { actionOf(command) }
    val running = step.streaming
    val failed = !running && step.exitCode != null && step.exitCode != 0
    // Opens when it starts while in sight, and stays open once done: the user closes it.
    var open by rememberSaveable(step.id) { mutableStateOf(running) }
    LaunchedEffect(running) { if (running) open = true }
    val expanded = open
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = !running) { open = !open }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val (verb, target) = when (action) {
                    is Action.WriteFile -> (if (running) "Writing" else if (action.append) "Added to" else "Wrote") to action.path
                    is Action.MakeDir -> (if (running) "Creating" else "Created") to action.path
                    Action.Command -> (when { running -> "Running"; step.exitCode == null -> "Stopped"; else -> "Ran" }) to
                        command.lineSequence().first().let { if (command.contains('\n')) "$it …" else it }
                }
                Text(verb, style = OwlexType.Body, color = OwlexColors.TextSecondary)
                Spacer(Modifier.width(6.dp))
                Text(
                    target,
                    Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(6.dp))
                        .background(OwlexColors.Fill)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    style = MonoStyle.copy(fontSize = 13.sp),
                    color = if (failed) OwlexColors.Error else OwlexColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    Iconsax.ChevronDown, null,
                    Modifier.size(14.dp).rotate(if (expanded) 0f else -90f),
                    tint = OwlexColors.TextTertiary
                )
            }
            AnimatedVisibility(expanded) {
                when (action) {
                    is Action.WriteFile -> FileBox(step, action)
                    else -> Terminal(step, command, running)
                }
            }
        }
    }
}

/** A file Owly wrote: its name on top, then its content, highlighted for its language. */
@Composable
private fun FileBox(step: ChatMessage, file: Action.WriteFile) {
    val colors = if (LocalOwlexPalette.current.isDark) CodeColors.Dark else CodeColors.Light
    val language = file.path.substringAfterLast('.', "").lowercase().let {
        when (it) { "py" -> "python"; "js" -> "javascript"; "ts" -> "typescript"; "sh" -> "bash"; "kt" -> "kotlin"; "md" -> "markdown"; else -> it }
    }
    val highlighted = remember(file.content, language, colors) { CodeHighlighter.highlight(file.content, language, colors) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .padding(top = OwlexSpace.xs)
            .fillMaxWidth()
            .clip(shape)
            .background(OwlexColors.Fill)
            .border(OwlexSize.Hairline, OwlexColors.Border, shape)
    ) {
        Row(Modifier.padding(horizontal = OwlexSpace.md, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Iconsax.Document, null, Modifier.size(14.dp), tint = OwlexColors.TextTertiary)
            Spacer(Modifier.width(6.dp))
            Text(
                absolute(file.path, step.cwd), Modifier.weight(1f),
                style = MonoStyle, color = OwlexColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text("${file.content.lines().size} lines", style = OwlexType.Hint, color = OwlexColors.TextHint)
        }
        Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Border))
        SelectionContainer {
            Text(
                highlighted,
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OwlexSpace.md, vertical = 10.dp),
                style = MonoStyle
            )
        }
        val out = step.output?.takeIf { it.isNotBlank() && it != "(no output)" }
        if (out != null || (step.exitCode != null && step.exitCode != 0)) {
            Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Border))
            Text(
                out ?: "exit code ${step.exitCode}",
                Modifier.padding(horizontal = OwlexSpace.md, vertical = 8.dp),
                style = MonoStyle,
                color = if (step.exitCode != 0) OwlexColors.Error else OwlexColors.TextSecondary
            )
        }
    }
}

private fun absolute(path: String, cwd: String?): String =
    if (path.startsWith("/") || path.startsWith("~")) path else "${(cwd ?: "/root").trimEnd('/')}/$path"

/** "~/app $" for /root/app. */
private fun promptOf(cwd: String?): String {
    val dir = (cwd ?: "/root").let { if (it == "/root") "~" else if (it.startsWith("/root/")) "~/" + it.removePrefix("/root/") else it }
    return "$dir $ "
}

/** The command after a "~/ $" prompt, highlighted, then its output in grey. */
@Composable
private fun Terminal(message: ChatMessage, command: String, running: Boolean) {
    val colors = if (LocalOwlexPalette.current.isDark) CodeColors.Dark else CodeColors.Light
    val highlighted = remember(command, colors) { CodeHighlighter.highlight(command, "bash", colors) }
    val prompt = OwlexColors.TextTertiary
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .padding(top = OwlexSpace.xs)
            .fillMaxWidth()
            .clip(shape)
            .background(OwlexColors.Fill)
            .border(OwlexSize.Hairline, OwlexColors.Border, shape)
    ) {
        SelectionContainer {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = prompt)) { append(promptOf(message.cwd)) }
                    append(highlighted)
                },
                Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.md, vertical = 10.dp),
                style = MonoStyle,
                color = OwlexColors.TextPrimary
            )
        }
        Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Border))
        if (running) {
            // What it printed so far: the last lines, as they come.
            message.output?.takeIf { it.isNotBlank() }?.let { partial ->
                Text(
                    partial.lines().takeLast(14).joinToString("\n"),
                    Modifier.fillMaxWidth().padding(start = OwlexSpace.md, end = OwlexSpace.md, top = 10.dp),
                    style = MonoStyle,
                    color = OwlexColors.TextSecondary
                )
            }
            Row(Modifier.padding(horizontal = OwlexSpace.md, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = OwlexColors.TextTertiary)
                Spacer(Modifier.width(OwlexSpace.xs))
                Text("Running in ${message.distro ?: "Linux"}…", style = MonoStyle, color = OwlexColors.TextTertiary)
            }
        } else {
            SelectionContainer {
                Text(
                    message.output ?: "(stopped)",
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = OwlexSpace.md, vertical = 10.dp),
                    style = MonoStyle,
                    color = OwlexColors.TextSecondary
                )
            }
            val code = message.exitCode
            Text(
                listOfNotNull(
                    message.distro,
                    when (code) { null -> "stopped"; -1 -> "did not finish"; else -> "exit code $code" }
                ).joinToString(" · "),
                Modifier.padding(start = OwlexSpace.md, end = OwlexSpace.md, bottom = OwlexSpace.xs),
                style = OwlexType.Hint,
                color = if (code != null && code != 0) OwlexColors.Error else OwlexColors.TextHint
            )
        }
    }
}

internal val MonoStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)

@Composable
private fun ReplyAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, description, Modifier.size(18.dp), tint = OwlexColors.IconMuted)
    }
}

/** The clay star that breathes while Owly thinks, then "Thinking…". */
@Composable
private fun Working(status: String? = null) {
    val transition = rememberInfiniteTransition(label = "working")
    val scale by transition.animateFloat(
        initialValue = 0.75f, targetValue = 1.1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse"
    )
    val dots by transition.animateFloat(
        initialValue = 0f, targetValue = 4f,
        animationSpec = infiniteRepeatable(tween(1400)), label = "dots"
    )
    Row(Modifier.padding(vertical = OwlexSpace.xxs), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Iconsax.MagicStar, null,
            Modifier.size(22.dp).graphicsLayer { scaleX = scale; scaleY = scale },
            tint = OwlexColors.Accent
        )
        Spacer(Modifier.width(OwlexSpace.xs))
        Text(
            status ?: ("Thinking" + ".".repeat(dots.toInt().coerceAtMost(3))),
            style = OwlexType.Body,
            color = OwlexColors.TextTertiary
        )
    }
}


/**
 * A reply's text as it is shown. What Google sends is kept by the app as it arrives, and
 * shown from there at a steady, calm pace that does not follow the jumps of the network:
 * it starts a moment late, so it has some in hand and does not stop and start. Words keep
 * one pace (25 letters a second); only files catch up when far behind. Replies already written when they appear show whole.
 * [pace] is letters a second; files go faster than words.
 */
@Composable
private fun smoothText(id: Long, text: String, streaming: Boolean, pace: Float = 25f): String {
    val animate = remember(id) { streaming }
    if (!animate) return text
    var shown by remember(id) { mutableStateOf(Revealed.of(id)) }
    val target by androidx.compose.runtime.rememberUpdatedState(text)
    LaunchedEffect(id) {
        // A little in hand before the first letter.
        if (shown == 0) {
            while (target.isEmpty()) kotlinx.coroutines.delay(30)
            kotlinx.coroutines.delay(1200)
        }
        var last = 0L
        var carry = 0f
        var speed = pace
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                val left = target.length - shown
                if (left > 0) {
                    // Words: always the same pace, however much is waiting. A file being written
                    // (a much faster pace) may catch up when far behind.
                    val wanted = if (pace > 50f) pace + maxOf(0f, left - pace * 12f) * 0.35f else pace
                    speed += (wanted - speed) * minOf(1f, dt * 2f)
                    carry += speed * dt
                    val step = carry.toInt()
                    if (step > 0) { carry -= step; shown = minOf(target.length, shown + step); Revealed.set(id, shown) }
                } else {
                    carry = 0f
                    if (left < 0) shown = target.length
                }
            }
        }
    }
    val cut = text.take(shown.coerceAtMost(text.length)).let { c ->
        // Do not stop in the middle of a surrogate pair.
        if (c.isNotEmpty() && c.last().isHighSurrogate()) c.dropLast(1) else c
    }
    return if (cut.length < text.length || streaming) closeMarkdown(cut) else cut
}

private val FENCE_LINE = Regex("(?m)^\\s*```")
private val BULLET_STAR = Regex("(?m)^\\s*\\* ")
private val CODE_SPAN = Regex("`[^`\n]*`")

/**
 * Text cut in the middle, made to read as Markdown already: an open **bold**, *italic*,
 * ~~strike~~, `code` or code block is closed for now, and a half-typed marker at the end
 * is held back, so bold shows bold while it is typed, not only once it is done.
 */
internal fun closeMarkdown(text: String): String {
    if (FENCE_LINE.findAll(text).count() % 2 == 1) return text + (if (text.endsWith("\n")) "" else "\n") + "```"
    val s = text.trimEnd('*', '`', '~')
    val para = s.substring(s.lastIndexOf("\n\n") + 1)
    if (para.count { it == '`' } % 2 == 1) return s + "`"
    val plain = CODE_SPAN.replace(BULLET_STAR.replace(para, ""), "")
    val bold = Regex("\\*\\*").findAll(plain).count()
    val single = plain.replace("**", "").count { it == '*' }
    val strike = Regex("~~").findAll(plain).count()
    val close = StringBuilder()
    if (single % 2 == 1) close.append('*')
    if (bold % 2 == 1) close.append("**")
    if (strike % 2 == 1) close.append("~~")
    return s + close
}

/** How much of each reply has been shown, so a reply moving into the timeline goes on where it was. */
private object Revealed {
    private val shown = HashMap<Long, Int>()
    fun of(id: Long): Int = synchronized(shown) { shown[id] ?: 0 }
    fun set(id: Long, n: Int) = synchronized(shown) { if (shown.size > 200) shown.clear(); shown[id] = n }
}

/** The file Owly is writing, as it is written: its newest lines, and Code to watch it there. */
@Composable
private fun LiveFile(key: Long, path: String, written: String, cwd: String?, onOpenCode: (() -> Unit)?) {
    val content = smoothText(key.inv() xor path.hashCode().toLong(), written, true, pace = 100f)
    val colors = if (LocalOwlexPalette.current.isDark) CodeColors.Dark else CodeColors.Light
    val language = path.substringAfterLast('.', "").lowercase().let {
        when (it) { "py" -> "python"; "js" -> "javascript"; "ts" -> "typescript"; "sh" -> "bash"; "kt" -> "kotlin"; "md" -> "markdown"; else -> it }
    }
    val lines = content.count { it == '\n' } + 1
    // Only the end is drawn: highlighting a long file on every letter would be slow.
    val tail = content.lines().takeLast(14).joinToString("\n")
    val highlighted = remember(tail, language, colors) { CodeHighlighter.highlight(tail, language, colors) }
    val shape = RoundedCornerShape(12.dp)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            Modifier
                .padding(top = OwlexSpace.xs)
                .fillMaxWidth()
                .clip(shape)
                .background(OwlexColors.Fill)
                .border(OwlexSize.Hairline, OwlexColors.Border, shape)
        ) {
            Row(Modifier.padding(start = OwlexSpace.md, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = OwlexColors.TextTertiary)
                Spacer(Modifier.width(6.dp))
                Text(
                    absolute(path, cwd), Modifier.weight(1f),
                    style = MonoStyle, color = OwlexColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text("$lines lines", style = OwlexType.Hint, color = OwlexColors.TextHint)
                if (onOpenCode != null) {
                    Spacer(Modifier.width(4.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpenCode).padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Iconsax.Code, null, Modifier.size(14.dp), tint = OwlexColors.TextSecondary)
                        Spacer(Modifier.width(4.dp))
                        Text("Code", style = OwlexType.Hint, color = OwlexColors.TextSecondary)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Border))
            Text(
                highlighted + androidx.compose.ui.text.AnnotatedString("▌"),
                Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.md, vertical = 10.dp),
                style = MonoStyle
            )
        }
    }
}


/** "GitHub" for "github.search_repositories": the connector's own name. */
internal fun connectorName(fullName: String): String {
    val id = fullName.substringBefore('.')
    return com.owlex.ai.mcp.Mcp.byId(id)?.name ?: com.owlex.ai.mcp.McpCatalog.byId(id)?.name ?: id
}

private fun brandOf(fullName: String): com.owlex.ai.ui.theme.Brands.Brand {
    val id = fullName.substringBefore('.')
    val name = com.owlex.ai.mcp.Mcp.byId(id)?.brand ?: com.owlex.ai.mcp.McpCatalog.byId(id)?.brand
    return com.owlex.ai.ui.theme.Brands.byName(name) ?: com.owlex.ai.ui.theme.Brands.Mcp
}

/** What a chat lets its file steps do: put a change back, open the Code editor. */
internal class FileActions(val undo: (Long) -> Unit = {}, val openCode: (() -> Unit)? = null)
internal val LocalFileActions = androidx.compose.runtime.staticCompositionLocalOf { FileActions() }

private val AddedColor = androidx.compose.ui.graphics.Color(0xFF2EA043)
private val RemovedColor = androidx.compose.ui.graphics.Color(0xFFE5534B)

/** "+12 −3" in green and red. */
@Composable
private fun Counts(added: Int, removed: Int) {
    Text("+$added", style = MonoStyle.copy(fontSize = 12.sp), color = AddedColor)
    Spacer(Modifier.width(4.dp))
    Text("−$removed", style = MonoStyle.copy(fontSize = 12.sp), color = RemovedColor)
}

/**
 * One of Owly's file tools in the timeline: "Edited app.py +12 −3". A tap opens what changed,
 * line by line in red and green with the line numbers, and a change can be undone.
 */
@Composable
private fun FileToolStep(step: ChatMessage) {
    val tool = step.mcpTool.orEmpty()
    val running = step.streaming
    val failed = !running && step.exitCode != null && step.exitCode != 0
    val change = tool in com.owlex.ai.llm.FileTools.CHANGES
    val actions = LocalFileActions.current
    var open by rememberSaveable(step.id) { mutableStateOf(false) }
    val path = step.file.orEmpty()
    val verb = when (tool) {
        com.owlex.ai.llm.FileTools.READ -> if (running) "Reading" else "Read"
        com.owlex.ai.llm.FileTools.WRITE -> if (running) "Writing" else if (!failed && step.removed == 0 && step.output?.startsWith("Created") == true) "Created" else "Wrote"
        com.owlex.ai.llm.FileTools.EDIT -> if (running) "Editing" else "Edited"
        com.owlex.ai.llm.FileTools.LIST -> if (running) "Listing" else "Listed"
        else -> if (running) "Searching" else "Searched"
    }
    val target = when (tool) {
        com.owlex.ai.llm.FileTools.SEARCH -> runCatching { org.json.JSONObject(step.command.orEmpty()).optString("pattern") }.getOrNull()?.ifEmpty { null } ?: "files"
        else -> path.substringAfterLast('/').ifEmpty { path.ifEmpty { "." } }
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = !running) { open = !open }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(verb, style = OwlexType.Body, color = OwlexColors.TextSecondary)
                Spacer(Modifier.width(6.dp))
                Text(
                    target,
                    Modifier.weight(1f, fill = false).clip(RoundedCornerShape(6.dp)).background(OwlexColors.Fill).padding(horizontal = 6.dp, vertical = 1.dp),
                    style = MonoStyle.copy(fontSize = 13.sp),
                    color = if (failed) OwlexColors.Error else OwlexColors.TextPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (change && !running && !failed) {
                    Spacer(Modifier.width(6.dp))
                    Counts(step.added, step.removed)
                }
                if (step.undone) {
                    Spacer(Modifier.width(6.dp))
                    Text("undone", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                }
                Spacer(Modifier.width(4.dp))
                Icon(Iconsax.ChevronDown, null, Modifier.size(14.dp).rotate(if (open) 0f else -90f), tint = OwlexColors.TextTertiary)
            }
            AnimatedVisibility(open) {
                Column(Modifier.fillMaxWidth().padding(top = OwlexSpace.xs)) {
                    val versions = remember(step.id, open) { if (change && !failed) com.owlex.ai.llm.FileTools.versions(step.id) else null }
                    if (versions != null) {
                        DiffView(path, versions.first.orEmpty(), versions.second)
                        Row(Modifier.padding(top = OwlexSpace.xs), horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs)) {
                            if (!step.undone) SmallPill(Iconsax.Refresh, "Undo") { actions.undo(step.id) }
                            actions.openCode?.let { SmallPill(Iconsax.Code, "Open in Code", it) }
                        }
                    } else {
                        Text(
                            step.output.orEmpty().take(6000),
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(OwlexColors.Fill).padding(OwlexSpace.sm),
                            style = MonoStyle, color = if (failed) OwlexColors.Error else OwlexColors.TextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallPill(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(OwlexColors.Fill).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(14.dp), tint = OwlexColors.TextPrimary)
        Spacer(Modifier.width(4.dp))
        Text(label, style = OwlexType.Hint, color = OwlexColors.TextPrimary)
    }
}

/** A change, line by line: removed lines in red, added in green, with their numbers; long unchanged parts fold. */
@Composable
private fun DiffView(path: String, before: String, after: String) {
    val lines = remember(before, after) { com.owlex.ai.llm.Diff.lines(before, after) }
    // Only the changed lines and three around each.
    val keep = remember(lines) {
        val near = BooleanArray(lines.size)
        lines.forEachIndexed { i, l -> if (l.kind != com.owlex.ai.llm.Diff.Kind.Same) for (k in maxOf(0, i - 3)..minOf(lines.lastIndex, i + 3)) near[k] = true }
        near
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(OwlexColors.Fill)) {
        Text(path, Modifier.padding(horizontal = OwlexSpace.sm, vertical = 6.dp), style = MonoStyle.copy(fontSize = 12.sp), color = OwlexColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            var shown = 0
            var gap = false
            for (i in lines.indices) {
                if (!keep[i]) { gap = true; continue }
                if (shown >= 400) { Text("  …", style = MonoStyle, color = OwlexColors.TextTertiary); break }
                if (gap) { Text("  ⋯", style = MonoStyle, color = OwlexColors.TextTertiary); gap = false }
                val l = lines[i]
                val (sign, bg, fg) = when (l.kind) {
                    com.owlex.ai.llm.Diff.Kind.Added -> Triple("+", AddedColor.copy(alpha = 0.16f), OwlexColors.TextPrimary)
                    com.owlex.ai.llm.Diff.Kind.Removed -> Triple("−", RemovedColor.copy(alpha = 0.16f), OwlexColors.TextPrimary)
                    com.owlex.ai.llm.Diff.Kind.Same -> Triple(" ", androidx.compose.ui.graphics.Color.Transparent, OwlexColors.TextSecondary)
                }
                Row(Modifier.background(bg).padding(end = OwlexSpace.sm)) {
                    Text(((l.newNo ?: l.oldNo)?.toString() ?: "").padStart(4), style = MonoStyle, color = OwlexColors.TextTertiary)
                    Text(" $sign ", style = MonoStyle, color = if (sign == "+") AddedColor else if (sign == "−") RemovedColor else OwlexColors.TextTertiary)
                    Text(l.text.ifEmpty { " " }, style = MonoStyle, color = fg, softWrap = false)
                }
                shown++
            }
        }
    }
}

private const val SKILL_TOOL = com.owlex.ai.skills.Skills.TOOL

/** A skill Owly read: "Read the skill pdf"; a tap shows the instructions it followed. */
@Composable
private fun SkillStep(step: ChatMessage) {
    val running = step.streaming
    val failed = !running && step.exitCode != null && step.exitCode != 0
    var open by rememberSaveable(step.id) { mutableStateOf(false) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = !running) { open = !open }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (running) "Reading the skill" else if (failed) "No skill" else "Read the skill", style = OwlexType.Body, color = OwlexColors.TextSecondary)
                Spacer(Modifier.width(6.dp))
                Text(
                    step.command.orEmpty(),
                    Modifier.weight(1f, fill = false).clip(RoundedCornerShape(6.dp)).background(OwlexColors.Fill).padding(horizontal = 6.dp, vertical = 1.dp),
                    style = MonoStyle.copy(fontSize = 13.sp),
                    color = if (failed) OwlexColors.Error else OwlexColors.TextPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Icon(Iconsax.ChevronDown, null, Modifier.size(14.dp).rotate(if (open) 0f else -90f), tint = OwlexColors.TextTertiary)
            }
            AnimatedVisibility(open) {
                val shape = RoundedCornerShape(12.dp)
                Box(
                    Modifier.padding(top = OwlexSpace.xs).fillMaxWidth().clip(shape).background(OwlexColors.Fill)
                        .border(OwlexSize.Hairline, OwlexColors.Border, shape)
                        .heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(OwlexSpace.md)
                ) {
                    SelectionContainer { MarkdownView((step.output ?: step.text).take(20_000), color = OwlexColors.TextSecondary) }
                }
            }
        }
    }
}

/** A connector's tool in the timeline: "Used GitHub · search_repositories"; a tap shows what went in and came back. */
@Composable
private fun ConnectorStep(step: ChatMessage) {
    val full = step.mcpTool ?: return
    val running = step.streaming
    val failed = !running && step.exitCode != null && step.exitCode != 0
    // Opens when it starts while in sight, and stays open once done: the user closes it.
    var open by rememberSaveable(step.id) { mutableStateOf(running) }
    LaunchedEffect(running) { if (running) open = true }
    val expanded = open
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = !running) { open = !open }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (running) "Using" else "Used", style = OwlexType.Body, color = OwlexColors.TextSecondary)
                Spacer(Modifier.width(6.dp))
                Text(
                    connectorName(full) + " · " + full.substringAfter('.'),
                    Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(6.dp))
                        .background(OwlexColors.Fill)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    style = MonoStyle.copy(fontSize = 13.sp),
                    color = if (failed) OwlexColors.Error else OwlexColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Icon(Iconsax.ChevronDown, null, Modifier.size(14.dp).rotate(if (expanded) 0f else -90f), tint = OwlexColors.TextTertiary)
            }
            AnimatedVisibility(expanded) {
                val shape = RoundedCornerShape(12.dp)
                Column(
                    Modifier
                        .padding(top = OwlexSpace.xs)
                        .fillMaxWidth()
                        .clip(shape)
                        .background(OwlexColors.Fill)
                        .border(OwlexSize.Hairline, OwlexColors.Border, shape)
                ) {
                    val args = step.command?.takeIf { it.isNotBlank() && it != "{}" }
                    if (args != null) {
                        Text("Arguments", Modifier.padding(start = OwlexSpace.md, top = 8.dp), style = OwlexType.Hint, color = OwlexColors.TextHint)
                        Text(args, Modifier.padding(horizontal = OwlexSpace.md, vertical = 6.dp), style = MonoStyle, color = OwlexColors.TextSecondary)
                        Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Border))
                    }
                    if (running) {
                        Row(Modifier.padding(OwlexSpace.md), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = OwlexColors.TextTertiary)
                            Spacer(Modifier.width(6.dp))
                            Text(if (step.permission == "ask") "Waiting for your permission…" else "Waiting for ${connectorName(full)}…", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                        }
                    } else {
                        Text(if (failed) "Error" else "Result", Modifier.padding(start = OwlexSpace.md, top = 8.dp), style = OwlexType.Hint, color = OwlexColors.TextHint)
                        SelectionContainer {
                            Text(
                                (step.output ?: step.text).take(20_000),
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 360.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = OwlexSpace.md, vertical = 6.dp),
                                style = MonoStyle,
                                color = if (failed) OwlexColors.Error else OwlexColors.TextPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}


/**
 * Owly asks before it uses a connector's tool, changes a file or runs a command: what it
 * wants to do, and Allow once, Always allow or Deny.
 */
@Composable
private fun PermissionCard(step: ChatMessage, onAnswer: (Long, com.owlex.ai.llm.ChatController.Answer) -> Unit) {
    step.install?.let { id -> com.owlex.ai.mcp.McpCatalog.byId(id) }?.let { entry -> InstallCard(step, entry, onAnswer); return }
    val tool = step.mcpTool
    val action = remember(step.command) { if (tool == null) actionOf(step.command.orEmpty()) else null }
    val (title, always) = when {
        tool != null -> "Allow Owly to use ${connectorName(tool)}?" to "Always allow this tool"
        action is Action.WriteFile -> "Allow Owly to ${if (action.append) "add to" else "write"} ${action.path.substringAfterLast('/')}?" to "Always allow edits here"
        else -> "Allow Owly to run this command?" to "Always allow commands here"
    }
    val detail = when {
        tool != null -> step.command?.takeIf { it.isNotBlank() && it != "{}" }
        action is Action.WriteFile -> action.path + "\n" + action.content.lineSequence().take(8).joinToString("\n")
        else -> step.command
    }?.let { if (it.length > 600) it.take(600) + "…" else it }
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(OwlexColors.Surface).border(OwlexSize.Hairline, OwlexColors.Border, shape).padding(OwlexSpace.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (tool != null) BrandTile(com.owlex.ai.mcp.Mcp.byId(tool.substringBefore('.'))?.brand, 32.dp, connectorName(tool))
            else Box(Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)).background(OwlexColors.Fill), contentAlignment = Alignment.Center) {
                Icon(if (action is Action.WriteFile) Iconsax.Document else Iconsax.Terminal, null, Modifier.size(18.dp), tint = OwlexColors.Icon)
            }
            Spacer(Modifier.width(OwlexSpace.sm))
            Column(Modifier.weight(1f)) {
                Text(title, style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                if (tool != null) Text(tool.substringAfter('.'), style = MonoStyle.copy(fontSize = 12.sp), color = OwlexColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (detail != null) {
            val box = RoundedCornerShape(10.dp)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    detail,
                    Modifier.padding(top = OwlexSpace.sm).fillMaxWidth().heightIn(max = 180.dp).clip(box).background(OwlexColors.Fill)
                        .verticalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.sm, vertical = 6.dp),
                    style = MonoStyle.copy(fontSize = 12.sp), color = OwlexColors.TextSecondary
                )
            }
        }
        Spacer(Modifier.height(OwlexSpace.sm))
        PermissionButton("Allow once", primary = true) { onAnswer(step.id, com.owlex.ai.llm.ChatController.Answer.Once) }
        Spacer(Modifier.height(6.dp))
        PermissionButton(always, primary = false) { onAnswer(step.id, com.owlex.ai.llm.ChatController.Answer.Always) }
        Spacer(Modifier.height(6.dp))
        PermissionButton("Deny", primary = false, danger = true) { onAnswer(step.id, com.owlex.ai.llm.ChatController.Answer.Deny) }
    }
}

/** Owly asks to add a connector that needs no key: what it is, why, and Add or Not now. */
@Composable
private fun InstallCard(step: ChatMessage, entry: com.owlex.ai.mcp.McpCatalog.Entry, onAnswer: (Long, com.owlex.ai.llm.ChatController.Answer) -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(OwlexColors.Surface).border(OwlexSize.Hairline, OwlexColors.Border, shape).padding(OwlexSpace.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandTile(entry.brand, 36.dp, entry.name)
            Spacer(Modifier.width(OwlexSpace.sm))
            Column(Modifier.weight(1f)) {
                Text("Add the ${entry.name} connector?", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                Text(
                    entry.category.label + (if (entry.local) " · runs in Linux" else "") + " · no key needed",
                    style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        step.command?.takeIf { it.isNotBlank() }?.let { reason ->
            Text(reason, Modifier.padding(top = OwlexSpace.sm), style = OwlexType.Body, color = OwlexColors.TextPrimary)
        }
        Text(entry.description, Modifier.padding(top = 6.dp), style = OwlexType.Hint, color = OwlexColors.TextSecondary)
        Spacer(Modifier.height(OwlexSpace.sm))
        PermissionButton("Add ${entry.name}", primary = true) { onAnswer(step.id, com.owlex.ai.llm.ChatController.Answer.Once) }
        Spacer(Modifier.height(6.dp))
        PermissionButton("Not now", primary = false) { onAnswer(step.id, com.owlex.ai.llm.ChatController.Answer.Deny) }
    }
}

@Composable
private fun PermissionButton(label: String, primary: Boolean, danger: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (primary) OwlexColors.Primary else OwlexColors.Fill)
            .clickable(onClick = onClick).padding(vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, style = OwlexType.CardTitle,
            color = when { primary -> OwlexColors.OnPrimary; danger -> OwlexColors.Error; else -> OwlexColors.TextPrimary }
        )
    }
}


/** One of Owly's questions: what it asks, its suggestions, and whether several may be picked. */
private class Question(val text: String, val options: List<String>, val multiple: Boolean)

private fun questionsOf(json: String?): List<Question> = runCatching {
    val a = org.json.JSONArray(json ?: "[]")
    (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val opts = o.optJSONArray("options")?.let { x -> (0 until x.length()).map { x.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
        Question(o.optString("question"), opts.take(6), o.optBoolean("multiple"))
    }
}.getOrDefault(emptyList())

/**
 * Owly's questions, one page each: its suggestions to tap (one, or several where it allows),
 * or the user's own words; Back and Next between them, Send at the end, or Skip.
 */
@Composable
private fun QuestionsCard(step: ChatMessage, onAnswer: (Long, String?) -> Unit) {
    val questions = remember(step.questions) { questionsOf(step.questions) }
    if (questions.isEmpty()) return
    var page by rememberSaveable(step.id) { mutableStateOf(0) }
    val picked = remember(step.id) { androidx.compose.runtime.mutableStateMapOf<Int, Set<String>>() }
    val own = remember(step.id) { androidx.compose.runtime.mutableStateMapOf<Int, String>() }
    fun answered(i: Int) = picked[i].orEmpty().isNotEmpty() || own[i].orEmpty().isNotBlank()
    val q = questions[page]
    val last = page == questions.lastIndex
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(OwlexColors.Surface).border(OwlexSize.Hairline, OwlexColors.Border, shape).padding(OwlexSpace.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Iconsax.Question, null, Modifier.size(18.dp), tint = OwlexColors.TextTertiary)
            Spacer(Modifier.width(6.dp))
            Text(
                if (questions.size > 1) "Owly asks · ${page + 1} of ${questions.size}" else "Owly asks",
                Modifier.weight(1f), style = OwlexType.Hint, color = OwlexColors.TextTertiary
            )
            if (questions.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                questions.indices.forEach { i ->
                    Box(
                        Modifier.size(if (i == page) 16.dp else 6.dp, 6.dp).clip(RoundedCornerShape(50))
                            .background(if (i == page || answered(i)) OwlexColors.TextPrimary else OwlexColors.Border)
                    )
                }
            }
        }
        Spacer(Modifier.height(OwlexSpace.sm))
        AnimatedContent(
            page,
            transitionSpec = {
                val forward = targetState > initialState
                (androidx.compose.animation.slideInHorizontally { if (forward) it / 3 else -it / 3 } + fadeIn()) togetherWith
                    (androidx.compose.animation.slideOutHorizontally { if (forward) -it / 3 else it / 3 } + fadeOut())
            },
            label = "question"
        ) { at ->
            val shown = questions[at]
            Column {
                Text(shown.text, style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                if (shown.multiple) Text("Pick any", style = OwlexType.Hint, color = OwlexColors.TextHint)
                Spacer(Modifier.height(OwlexSpace.sm))
                shown.options.forEach { option ->
                    val on = option in picked[at].orEmpty()
                    val row = RoundedCornerShape(12.dp)
                    Row(
                        Modifier.padding(bottom = 6.dp).fillMaxWidth().clip(row)
                            .background(if (on) OwlexColors.FillSelected else OwlexColors.Fill)
                            .border(OwlexSize.Hairline, if (on) OwlexColors.TextPrimary else androidx.compose.ui.graphics.Color.Transparent, row)
                            .clickable {
                                val now = picked[at].orEmpty()
                                picked[at] = if (shown.multiple) { if (on) now - option else now + option } else { if (on) emptySet() else setOf(option) }
                                // One pick answers a single-choice question: on to the next.
                                if (!shown.multiple && !on && at < questions.lastIndex) page = at + 1
                            }
                            .padding(horizontal = OwlexSpace.md, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(18.dp).clip(if (shown.multiple) RoundedCornerShape(5.dp) else CircleShape)
                                .background(if (on) OwlexColors.Primary else OwlexColors.Surface)
                                .border(1.5.dp, if (on) OwlexColors.Primary else OwlexColors.Border, if (shown.multiple) RoundedCornerShape(5.dp) else CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (on) Box(Modifier.size(6.dp).clip(CircleShape).background(OwlexColors.OnPrimary))
                        }
                        Spacer(Modifier.width(OwlexSpace.sm))
                        Text(option, style = OwlexType.Body, color = OwlexColors.TextPrimary)
                    }
                }
                // The user's own answer.
                val box = RoundedCornerShape(12.dp)
                Box(
                    Modifier.fillMaxWidth().clip(box).background(OwlexColors.Fill).padding(horizontal = OwlexSpace.md, vertical = 11.dp)
                ) {
                    val text = own[at].orEmpty()
                    if (text.isEmpty()) Text(if (shown.options.isEmpty()) "Your answer" else "Something else…", style = OwlexType.Body, color = OwlexColors.TextPlaceholder)
                    androidx.compose.foundation.text.BasicTextField(
                        value = text, onValueChange = { own[at] = it },
                        textStyle = OwlexType.Body.copy(color = OwlexColors.TextPrimary),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(OwlexColors.TextPrimary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        Spacer(Modifier.height(OwlexSpace.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Skip", Modifier.clip(RoundedCornerShape(8.dp)).clickable { onAnswer(step.id, null) }.padding(horizontal = 8.dp, vertical = 8.dp),
                style = OwlexType.Body, color = OwlexColors.TextSecondary
            )
            Spacer(Modifier.weight(1f))
            if (page > 0) {
                Text(
                    "Back", Modifier.clip(RoundedCornerShape(8.dp)).clickable { page-- }.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = OwlexType.CardTitle, color = OwlexColors.TextPrimary
                )
                Spacer(Modifier.width(6.dp))
            }
            val ready = if (last) questions.indices.any { answered(it) } else answered(page) || q.options.isEmpty()
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(if (ready) OwlexColors.Primary else OwlexColors.Fill)
                    .clickable(enabled = ready) {
                        if (!last) page++
                        else onAnswer(step.id, questions.mapIndexed { i, x ->
                            val parts = picked[i].orEmpty().toList() + listOfNotNull(own[i]?.trim()?.takeIf { it.isNotEmpty() })
                            "${i + 1}. ${x.text}\n   Answer: ${parts.joinToString(", ").ifEmpty { "(no answer)" }}"
                        }.joinToString("\n"))
                    }
                    .padding(horizontal = 18.dp, vertical = 9.dp)
            ) {
                Text(if (last) "Send" else "Next", style = OwlexType.CardTitle, color = if (ready) OwlexColors.OnPrimary else OwlexColors.TextPlaceholder)
            }
        }
    }
}

/** Owly's questions in the timeline, with the user's answers once given. */
@Composable
private fun QuestionsStep(step: ChatMessage) {
    val questions = remember(step.questions) { questionsOf(step.questions) }
    var open by rememberSaveable(step.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = !step.streaming) { open = !open }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                when {
                    step.streaming -> "Waiting for your answers"
                    step.exitCode == 1 -> "Asked ${if (questions.size == 1) "a question" else "${questions.size} questions"} · skipped"
                    else -> "Asked ${if (questions.size == 1) "a question" else "${questions.size} questions"}"
                },
                style = OwlexType.Body, color = OwlexColors.TextSecondary
            )
            if (!step.streaming) {
                Spacer(Modifier.width(4.dp))
                Icon(Iconsax.ChevronDown, null, Modifier.size(14.dp).rotate(if (open) 0f else -90f), tint = OwlexColors.TextTertiary)
            }
        }
        AnimatedVisibility(open && !step.streaming) {
            val shape = RoundedCornerShape(12.dp)
            Text(
                step.text,
                Modifier.padding(top = OwlexSpace.xs).fillMaxWidth().clip(shape).background(OwlexColors.Fill).padding(OwlexSpace.md),
                style = OwlexType.Body, color = OwlexColors.TextPrimary
            )
        }
    }
}
