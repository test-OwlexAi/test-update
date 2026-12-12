package com.owlex.ai.ui.screens

import android.content.Intent
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.owlex.ai.AppLog
import com.owlex.ai.llm.Attachment
import com.owlex.ai.llm.Attachments
import com.owlex.ai.ui.components.GroupCard
import com.owlex.ai.ui.components.ListRow
import com.owlex.ai.ui.components.MenuEntry
import com.owlex.ai.ui.components.RoundIconButton
import com.owlex.ai.ui.components.RowDivider
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import com.owlex.ai.ui.theme.softShadow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val TileShape = RoundedCornerShape(18.dp)

/** Small pictures already read, by file and size, so a scrolling chat does not read them again. */
private val thumbs = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

@Composable
private fun thumbnail(path: String, sidePx: Int): ImageBitmap? {
    val key = "$path@$sidePx"
    val image by produceState(thumbs.get(key), key) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                var sample = 1
                while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= sidePx) sample *= 2
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }.getOrNull()
        }?.also { thumbs.put(key, it) }
    }
    return image
}

/** Opens [a] in another app (a gallery, a PDF reader). */
fun openAttachment(context: android.content.Context, a: Attachment) {
    try {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Attachments.shareUri(a), a.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (e: Exception) {
        AppLog.w("Attachments", "Could not open ${a.name}: ${e.message}")
        Toast.makeText(context, "No app on this phone opens ${a.kind} files", Toast.LENGTH_SHORT).show()
    }
}

/**
 * An attachment as a square tile: the picture itself, or for a document its name and kind.
 * With [onRemove], a small round x in the corner takes it away (in the input box).
 */
@Composable
fun AttachmentTile(a: Attachment, size: Dp, onRemove: (() -> Unit)? = null, onClick: (() -> Unit)? = null) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    Box(Modifier.size(size)) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(TileShape)
                .background(OwlexColors.Fill)
                .border(OwlexSize.Hairline, OwlexColors.Border, TileShape)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            val image = if (a.isImage) thumbnail(a.path, px) else null
            if (image != null) {
                Image(image, a.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        a.name, style = if (size < 90.dp) OwlexType.Hint.copy(fontSize = OwlexType.Hint.fontSize * 0.8f) else OwlexType.Hint,
                        color = OwlexColors.TextPrimary, maxLines = if (size < 90.dp) 2 else 3, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        a.kind,
                        Modifier.clip(RoundedCornerShape(6.dp)).background(OwlexColors.Surface)
                            .border(OwlexSize.Hairline, OwlexColors.Border, RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        style = OwlexType.Hint.copy(fontSize = OwlexType.Hint.fontSize * 0.75f), color = OwlexColors.TextSecondary
                    )
                }
            }
        }
        if (onRemove != null) {
            // A small round x, inside a much larger touch area: the whole top-right corner.
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(minOf(size * 0.6f, 48.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onRemove
                    ),
                contentAlignment = Alignment.TopEnd
            ) {
                Box(
                    Modifier
                        .padding(5.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.75f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Iconsax.Add, "Remove ${a.name}", Modifier.size(15.dp).rotate(45f), tint = Color.White)
                }
            }
        }
    }
}

/**
 * The sheet of the + button, as in the reference: three outlined tiles (Camera, Photos,
 * Files), then the other things + offers, as rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddContextSheet(
    onDismiss: () -> Unit,
    onCamera: () -> Unit,
    onPhotos: () -> Unit,
    onFiles: () -> Unit,
    more: List<MenuEntry>,
    /** Where this chat's permissions are kept ("chats" or "project-<id>"), to change them here. */
    permissionsScope: String? = null
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = OwlexRadius.SheetShape,
        containerColor = OwlexColors.Background,
        scrimColor = OwlexColors.Scrim,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = OwlexSpace.sm, bottom = OwlexSpace.xs)
                    .size(OwlexSize.SheetHandle, 5.dp)
                    .clip(OwlexRadius.PillShape)
                    .background(OwlexColors.FillSelected)
            )
        }
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = OwlexSpace.md).padding(bottom = OwlexSpace.xl)
        ) {
            Box(Modifier.fillMaxWidth().padding(vertical = OwlexSpace.xs), contentAlignment = Alignment.Center) {
                RoundIconButton(
                    Iconsax.Add, "Close", onDismiss,
                    Modifier.align(Alignment.CenterStart).rotate(45f)
                )
                Text("Add context", style = OwlexType.TopTitle, color = OwlexColors.TextPrimary)
            }
            Spacer(Modifier.height(OwlexSpace.md))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(OwlexSpace.sm)) {
                SourceTile(Iconsax.Camera, "Camera", onCamera, Modifier.weight(1f))
                SourceTile(Iconsax.Gallery, "Photos", onPhotos, Modifier.weight(1f))
                SourceTile(Iconsax.DocumentUpload, "Files", onFiles, Modifier.weight(1f))
            }
            if (more.isNotEmpty()) {
                Spacer(Modifier.height(OwlexSpace.md))
                GroupCard {
                    more.forEachIndexed { i, entry ->
                        if (i > 0) RowDivider()
                        ListRow(
                            entry.label, icon = entry.icon,
                            titleColor = if (entry.danger) OwlexColors.Error else OwlexColors.TextPrimary,
                            onClick = { onDismiss(); entry.onClick() }
                        ) {
                            if (entry.busy) {
                                BlinkingDot()
                                Spacer(Modifier.size(6.dp))
                                Text("Owly", style = OwlexType.Hint, color = OwlexColors.TextSecondary)
                                Spacer(Modifier.size(OwlexSpace.xs))
                            }
                            Icon(Iconsax.ArrowRight, null, Modifier.size(18.dp), tint = OwlexColors.IconMuted)
                        }
                    }
                }
            }
            permissionsScope?.let { PermissionsGroup(it); SuggestConnectorsGroup(it) }
        }
    }
}

@Composable
private fun SourceTile(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(OwlexRadius.Card)
    Column(
        modifier
            .height(104.dp)
            .clip(shape)
            .border(OwlexSize.Hairline * 1.5f, OwlexColors.Border, shape)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = OwlexColors.Icon)
        Spacer(Modifier.height(OwlexSpace.xs))
        Text(label, style = OwlexType.Bar, color = OwlexColors.TextPrimary, textAlign = TextAlign.Center)
    }
}

/** The round white button that goes down to the newest message. */
@Composable
fun ScrollDownButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(44.dp)
            .softShadow(CircleShape, 6.dp)
            .clip(CircleShape)
            .background(OwlexColors.Surface)
            .border(OwlexSize.Hairline, OwlexColors.Border, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(Iconsax.ArrowDown, "Go to the newest message", Modifier.size(20.dp), tint = OwlexColors.Icon)
    }
}
