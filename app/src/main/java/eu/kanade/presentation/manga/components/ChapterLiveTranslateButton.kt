package eu.kanade.presentation.manga.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.translation.live.LiveProgress
import tachiyomi.presentation.core.components.material.IconButtonTokens

/**
 * Fork: opens the chapter online with real-time translation (no download). Shown only for sources whose
 * language differs from the translation target. Holding it offers translating the whole chapter from here
 * (like a download); while that runs it shows the pages done and tapping it offers opening or stopping.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChapterLiveTranslateButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onTranslateWhole: (() -> Unit)? = null,
    progress: LiveProgress? = null,
    onStop: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        if (progress != null) {
            Row(
                modifier = Modifier
                    .height(IconButtonTokens.StateLayerSize)
                    .widthIn(min = IconButtonTokens.StateLayerSize)
                    .combinedClickable(role = Role.Button, onClickLabel = "Tradução do capítulo", onClick = { menu = true }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (progress.total > 0) {
                    CircularProgressIndicator(
                        progress = { progress.done.toFloat() / progress.total },
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                if (progress.total > 0) {
                    Text(
                        text = "${progress.done}/${progress.total}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp),
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .size(IconButtonTokens.StateLayerSize)
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = "Ler traduzindo ao vivo",
                        onLongClickLabel = "Mais opções de tradução",
                        onLongClick = if (onTranslateWhole != null) ({ menu = true }) else null,
                        onClick = onClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box {
                    Icon(
                        imageVector = Icons.Outlined.Translate,
                        contentDescription = "Ler traduzindo ao vivo",
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (progress == null) {
                DropdownMenuItem(
                    text = { Text("Traduzir enquanto lê") },
                    onClick = {
                        menu = false
                        onClick()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Traduzir o capítulo inteiro") },
                    onClick = {
                        menu = false
                        onTranslateWhole?.invoke()
                    },
                )
            } else {
                DropdownMenuItem(
                    text = { Text("Abrir no leitor") },
                    onClick = {
                        menu = false
                        onClick()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Parar a tradução") },
                    onClick = {
                        menu = false
                        onStop?.invoke()
                    },
                )
            }
        }
    }
}
