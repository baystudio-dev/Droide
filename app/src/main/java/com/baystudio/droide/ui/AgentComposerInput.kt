package com.baystudio.droide.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.baystudio.droide.R
import com.baystudio.droide.core.AgentMentionTarget
import com.baystudio.droide.core.PathEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns cursor/IME state and temporary suggestions; the workspace still owns the draft. With
 * [paths], an `@` mention also lists project files and folders.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun AgentComposerInput(
    value: String,
    catalogKey: Any,
    commands: List<AgentComposerCommand>,
    loadMentions: suspend () -> List<AgentMentionTarget>,
    onValueChange: (String) -> Boolean,
    onCommandSelected: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    placeholder: String,
    maxHeight: Dp,
    dense: Boolean,
    draftGeneration: LongState,
    textReset: LongState,
    paths: AgentComposerPaths? = null,
    trailingControl: @Composable () -> Unit,
) = key(catalogKey, draftGeneration.longValue) {
    val generation = draftGeneration.longValue
    val reset = textReset.longValue
    // Restart the platform input session after Send while retaining BasicTextField's focus.
    val interceptor = remember(textReset, reset) {
        PlatformTextInputInterceptor { request, next ->
            if (textReset.longValue != reset) awaitCancellation()
            next.startInputMethod(request)
        }
    }
    var savedValue by rememberSaveable(catalogKey, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(value, TextRange(value.length)))
    }
    val field = if (savedValue.text == value) savedValue else TextFieldValue(value, TextRange(value.length))
    val query = AgentComposerShortcuts.query(value, field.selection.end, field.selection.collapsed)
    var focused by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf<AgentComposerQuery?>(null) }
    var mentions by remember(catalogKey) { mutableStateOf(emptyList<AgentMentionTarget>()) }
    var catalog by remember(catalogKey) { mutableStateOf(CatalogLoad.READY) }
    val currentLoader by rememberUpdatedState(loadMentions)
    LaunchedEffect(catalogKey, focused && query != null) {
        if (focused && query != null) {
            mentions = emptyList()
            catalog = CatalogLoad.LOADING
            try { mentions = currentLoader(); catalog = CatalogLoad.READY }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { catalog = CatalogLoad.FAILED }
        }
    }
    val active = query?.takeIf { focused && it != dismissed }
    val pathQuery = if (paths != null && active?.isMention == true) AgentPathMentions.parse(active.token) else null
    val folder = rememberMentionFolder(paths, catalogKey, pathQuery?.directory)
    val searchQuery = pathQuery?.takeIf { it.searchesProject }?.fragment
    val found = rememberMentionSearch(paths, catalogKey, searchQuery)
    val pathChoices = remember(pathQuery, folder, found) {
        if (pathQuery == null) emptyList() else AgentPathMentions.candidates(pathQuery, folder?.entries, found?.paths)
    }
    val choices = remember(active, commands, mentions, pathChoices) {
        active?.let { AgentComposerShortcuts.choices(it, commands, mentions, pathChoices) }.orEmpty()
    }
    val listsPaths = paths != null && active?.isMention == true
    val pathsPending = pathQuery != null && (folder?.entries == null || (searchQuery != null && found?.query != searchQuery))
    val emptyMessage = when {
        active == null || choices.isNotEmpty() -> null
        catalog == CatalogLoad.LOADING || pathsPending -> stringResource(
            if (listsPaths) R.string.agent_composer_mentions_loading else R.string.agent_composer_suggestions_loading)
        catalog == CatalogLoad.FAILED && !listsPaths -> stringResource(R.string.agent_composer_suggestions_failed)
        listsPaths -> stringResource(R.string.agent_composer_mentions_empty)
        else -> stringResource(R.string.agent_composer_suggestions_empty)
    }
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            InterceptPlatformTextInput(interceptor) {
                BasicTextField(
                    enabled = LocalWorkspacePresented.current,
                    value = field,
                    onValueChange = { candidate ->
                        if (generation == draftGeneration.longValue && reset == textReset.longValue && onValueChange(candidate.text)) {
                            savedValue = candidate
                            dismissed = null
                        }
                    },
                    singleLine = false, minLines = 1, maxLines = 10,
                    modifier = Modifier.weight(1f).heightIn(min = if (dense) 24.dp else 27.dp, max = maxHeight)
                        .clipToBounds().onFocusChanged { focused = it.isFocused; onFocusChanged(it.isFocused) }
                        .padding(horizontal = 2.dp, vertical = 4.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = DroideColors.Text),
                    cursorBrush = SolidColor(DroideColors.Text),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth()) {
                            if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = DroideColors.Muted)
                            inner()
                        }
                    },
                )
            }
            trailingControl()
        }
        AgentComposerSuggestions(
            choices = choices,
            emptyMessage = emptyMessage,
            onDismiss = { dismissed = active },
            onSelect = { choice ->
                if (active != null && generation == draftGeneration.longValue && reset == textReset.longValue) {
                    val (next, caret) = AgentComposerShortcuts.insert(value, active, choice)
                    if (onValueChange(next)) {
                        savedValue = TextFieldValue(next, TextRange(caret))
                        // A folder lists its contents next. A finished mention inside the draft does not reopen itself.
                        dismissed = if (choice.continues) null else AgentComposerShortcuts.query(next, caret)
                        if (choice.command) onCommandSelected()
                    }
                }
            },
        )
    }
}

private enum class CatalogLoad { LOADING, READY, FAILED }

/** One folder's entries; null entries while the read is in progress. */
private class MentionFolder(val directory: String, val entries: List<PathEntry>?, val readAtNanos: Long)

private class MentionSearch(val query: String, val paths: List<String>, val readAtNanos: Long)

/** One read serves the keystrokes inside a folder; a short lifetime keeps new files visible. */
@Composable
private fun rememberMentionFolder(paths: AgentComposerPaths?, key: Any, directory: String?): MentionFolder? {
    var folder by remember(key, paths) { mutableStateOf<MentionFolder?>(null) }
    LaunchedEffect(key, paths, directory) {
        if (paths == null || directory == null) return@LaunchedEffect
        val cached = folder
        if (cached != null && cached.directory == directory && cached.entries != null &&
            System.nanoTime() - cached.readAtNanos < MENTION_REUSE_NANOS) return@LaunchedEffect
        folder = MentionFolder(directory, null, 0L)
        // A missing, unreadable or slow folder simply lists nothing; the catalog still appears.
        val entries = try { withTimeoutOrNull(MENTION_FOLDER_TIMEOUT_MS) { paths.list(directory) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        folder = MentionFolder(directory, entries.orEmpty(), System.nanoTime())
    }
    return folder?.takeIf { it.directory == directory }
}

/**
 * Searches the project after a short pause in typing; a newer keystroke cancels the walk. Earlier
 * results stay visible meanwhile, filtered again against what is typed now. A recent search for
 * the same name is reused, as a folder read is.
 */
@Composable
private fun rememberMentionSearch(paths: AgentComposerPaths?, key: Any, query: String?): MentionSearch? {
    var search by remember(key, paths) { mutableStateOf<MentionSearch?>(null) }
    LaunchedEffect(key, paths, query) {
        if (paths == null || query == null) return@LaunchedEffect
        val previous = search
        if (previous != null && previous.query == query &&
            System.nanoTime() - previous.readAtNanos < MENTION_REUSE_NANOS) return@LaunchedEffect
        delay(MENTION_SEARCH_DELAY_MS)
        val results = try { withTimeoutOrNull(MENTION_SEARCH_TIMEOUT_MS) { paths.find(query) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        search = MentionSearch(query, results.orEmpty(), System.nanoTime())
    }
    return search?.takeIf { query != null }
}

/** A folder read or project search this recent serves a reopened mention. */
private const val MENTION_REUSE_NANOS = 1_500_000_000L
private const val MENTION_FOLDER_TIMEOUT_MS = 1_500L
private const val MENTION_SEARCH_DELAY_MS = 150L
private const val MENTION_SEARCH_TIMEOUT_MS = 3_000L
