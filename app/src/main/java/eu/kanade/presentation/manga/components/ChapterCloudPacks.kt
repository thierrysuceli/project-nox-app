package eu.kanade.presentation.manga.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.kanade.translation.live.CloudPacks
import eu.kanade.translation.live.LiveTranslationCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.presentation.core.components.material.IconButtonTokens
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Fork: the chapter's cloud translations. A filled cloud (with how many versions) when someone shared this
 * chapter; an upload cloud when only this phone has a translation of it; nothing otherwise. Tapping opens
 * the list of versions: use one, share this phone's, or remove this phone's.
 */
@Composable
fun ChapterCloudControl(
    manga: Manga,
    chapterId: Long,
    chapterUrl: String,
    chapterTitle: String,
    onOpenLive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!CloudPacks.configured()) return
    val context = LocalContext.current
    val keys = remember(manga.id, chapterUrl) { CloudPacks.keysFor(manga, chapterUrl) }
    val index by remember(keys.work) { CloudPacks.index(keys.work) }.collectAsState()
    val versions = index[keys.chapter] ?: 0
    val localFile = remember(chapterId, keys) { LiveTranslationCache.file(context, chapterId, keys.from, keys.to) }
    var showDialog by remember { mutableStateOf(false) }
    // re-checked when the dialog closes and when the screen comes back (e.g. from reading the chapter)
    var localCheck by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                localCheck++
                CloudPacks.index(keys.work) // refreshes the cloud marks if they are over a minute old
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // a chapter translated from the list shows its upload cloud as soon as its first page is saved
    val whole by eu.kanade.translation.live.WholeChapterTranslations.progress.collectAsState()
    val wholeDone = whole[chapterId]?.done
    val hasLocal = remember(localFile, localCheck, wholeDone) { localFile.exists() }
    if (versions == 0 && !hasLocal) return

    Box(
        modifier = modifier
            .size(IconButtonTokens.StateLayerSize)
            .clickable(role = Role.Button, onClickLabel = "Traduções na nuvem") { showDialog = true },
        contentAlignment = Alignment.Center,
    ) {
        Box {
            Icon(
                imageVector = if (versions > 0) Icons.Filled.Cloud else Icons.Outlined.CloudUpload,
                contentDescription = "Traduções na nuvem",
                modifier = Modifier.size(22.dp),
                tint = if (versions > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (versions > 1) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.BottomEnd).offset(x = 5.dp, y = 4.dp),
                ) {
                    Text(
                        text = versions.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }

    if (showDialog) {
        ChapterCloudDialog(
            keys = keys,
            localFile = localFile,
            chapterTitle = chapterTitle,
            onOpenLive = onOpenLive,
            onDismiss = {
                showDialog = false
                localCheck++
            },
        )
    }
}

@Composable
private fun ChapterCloudDialog(
    keys: CloudPacks.Keys,
    localFile: java.io.File,
    chapterTitle: String,
    onOpenLive: () -> Unit,
    onDismiss: () -> Unit,
) {
    val preferences = remember { Injekt.get<TranslationPreferences>() }
    val scope = rememberCoroutineScope()
    var versions by remember { mutableStateOf<List<CloudPacks.Version>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var nickname by remember { mutableStateOf(preferences.cloudPacksNickname().get()) }
    val hasLocal = remember(reload) { localFile.exists() }
    // pages translated on this phone and the chapter's page count (null until read)
    var localPages by remember { mutableStateOf<Pair<Int, Int?>?>(null) }
    LaunchedEffect(reload) {
        localPages = withContext(Dispatchers.IO) {
            if (!localFile.exists()) return@withContext null
            val done = LiveTranslationCache.read(localFile)?.size ?: 0
            val total = runCatching { LiveTranslationCache.pageCountFile(localFile).readText().trim().toInt() }.getOrNull()
            done to total
        }
    }

    LaunchedEffect(reload) {
        versions = null
        try {
            versions = CloudPacks.versions(keys.chapter)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            versions = emptyList()
            message = e.message ?: "Não deu para falar com a nuvem"
        }
    }

    fun act(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                message = e.message ?: "Algo deu errado"
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Traduções na nuvem") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(chapterTitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val list = versions
                when {
                    list == null -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                    list.isEmpty() -> Text("Ninguém compartilhou este capítulo ainda.")
                    else -> list.forEach { version ->
                        VersionRow(
                            version = version,
                            enabled = !busy,
                            onUse = {
                                act {
                                    val pack = CloudPacks.download(version.id)
                                    withContext(Dispatchers.IO) {
                                        localFile.parentFile?.mkdirs()
                                        LiveTranslationCache.chosenPackFile(localFile).writeBytes(pack)
                                    }
                                    onDismiss()
                                    onOpenLive()
                                }
                            },
                            onRemove = {
                                act {
                                    CloudPacks.remove(keys, version.id)
                                    message = "Sua versão foi removida da nuvem"
                                    reload++
                                }
                            },
                        )
                    }
                }
                HorizontalDivider()
                localPages?.let { (done, total) ->
                    Text(
                        text = "Neste celular: $done${total?.let { " de $it" } ?: ""} páginas traduzidas",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val complete = localPages?.let { (done, total) -> total != null && done >= total } == true
                if (!complete) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            act {
                                withContext(Dispatchers.IO) {
                                    localFile.parentFile?.mkdirs()
                                    LiveTranslationCache.wholeChapterFile(localFile).writeText("1")
                                }
                                onDismiss()
                                onOpenLive()
                            }
                        },
                    ) {
                        Icon(Icons.Outlined.Translate, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text("Traduzir o capítulo inteiro")
                    }
                }
                if (hasLocal) {
                    if (preferences.cloudPacksNickname().get().isBlank()) {
                        OutlinedTextField(
                            value = nickname,
                            onValueChange = { nickname = it.take(40) },
                            label = { Text("Seu apelido") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    val mine = list?.any { it.mine } == true
                    TextButton(
                        enabled = !busy && nickname.isNotBlank(),
                        onClick = {
                            act {
                                preferences.cloudPacksNickname().set(nickname.trim())
                                CloudPacks.upload(keys, localFile)
                                message = if (mine) "Sua versão foi atualizada" else "Compartilhada como \"${nickname.trim()}\""
                                reload++
                            }
                        },
                    ) {
                        Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text(if (mine) "Atualizar a minha versão" else "Compartilhar a minha tradução")
                    }
                } else {
                    Text(
                        "Para compartilhar, traduza o capítulo antes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (busy) CircularProgressIndicator(modifier = Modifier.size(20.dp))
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

@Composable
private fun VersionRow(
    version: CloudPacks.Version,
    enabled: Boolean,
    onUse: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = version.nickname + if (version.mine) " (você)" else "",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "${version.pages} de ${version.pageCount} páginas · ${shortDate(version.created)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (version.mine) {
            TextButton(onClick = onRemove, enabled = enabled) { Text("Remover") }
        }
        TextButton(onClick = onUse, enabled = enabled) { Text("Usar") }
    }
}

/** "2026-12-07T16:00:00Z" -> "07/12/2026". */
private fun shortDate(iso: String): String {
    val date = iso.take(10).split('-')
    return if (date.size == 3) "${date[2]}/${date[1]}/${date[0]}" else iso
}
