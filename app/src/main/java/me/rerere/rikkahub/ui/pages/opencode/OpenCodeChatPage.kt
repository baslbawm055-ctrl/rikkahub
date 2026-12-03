package me.rerere.rikkahub.ui.pages.opencode

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.StopCircle
import me.rerere.hugeicons.stroke.Wrench01
import me.rerere.opencode.OpenCodeAgent
import me.rerere.opencode.OpenCodePart
import me.rerere.opencode.PermissionRequest
import me.rerere.opencode.QuestionRequest
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.androidx.compose.koinViewModel

@Composable
fun OpenCodeChatPage(
    sessionId: String?,
    vm: OpenCodeChatVM = koinViewModel(),
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(sessionId) { vm.open(sessionId) }

    LaunchedEffect(
        state.messages.size,
        state.messages.lastOrNull()?.text,
        state.messages.lastOrNull()?.parts?.size,
    ) {
        if (state.messages.isNotEmpty()) {
            listState.scrollToItem(state.messages.lastIndex)
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(
                        text = state.title.ifBlank { stringResource(R.string.opencode_chat_title) },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
                actions = {
                    if (state.streaming) {
                        IconButton(onClick = vm::abort) {
                            Icon(
                                HugeIcons.StopCircle,
                                contentDescription = stringResource(R.string.opencode_chat_stop),
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            .imePadding(),
        containerColor = CustomColors.topBarColors.containerColor,
        bottomBar = {
            ChatInputBar(
                value = input,
                onValueChange = { input = it },
                onSend = {
                    val text = input
                    if (text.isNotBlank()) {
                        input = ""
                        vm.send(text)
                    }
                },
                streaming = state.streaming,
                agents = state.agents,
                selectedAgent = state.selectedAgent,
                onSelectAgent = vm::selectAgent,
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                state.loading && state.messages.isEmpty() -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                state.messages.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.opencode_chat_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(32.dp),
                    )
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        itemsIndexed(
                            items = state.messages,
                            key = { _, message -> message.info.id },
                        ) { index, message ->
                            MessageItem(
                                message = message,
                                streaming = state.streaming && index == state.messages.lastIndex,
                            )
                        }
                    }
                }
            }

            state.error?.let { message ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = vm::dismissError) {
                            Text(stringResource(R.string.opencode_dismiss))
                        }
                    }
                }
            }
        }
    }

    state.permissions.firstOrNull()?.let { permission ->
        PermissionDialog(
            request = permission,
            onOnce = { vm.respondPermission(permission, "once") },
            onAlways = { vm.respondPermission(permission, "once", remember = true) },
            onReject = { vm.respondPermission(permission, "reject") },
        )
    }

    state.questions.firstOrNull()?.let { question ->
        QuestionDialog(
            request = question,
            onSubmit = { answers -> vm.answerQuestion(question, answers) },
            onDismiss = { vm.rejectQuestion(question) },
        )
    }
}

@Composable
private fun MessageItem(message: OpenCodeUiMessage, streaming: Boolean) {
    if (!message.isAssistant) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        message.parts.forEach { part ->
            when (part.type) {
                "text" -> {
                    val text = part.text
                    if (!text.isNullOrBlank()) {
                        MarkdownBlock(content = text, streaming = streaming)
                    }
                }

                "reasoning" -> {
                    val text = part.text
                    if (!text.isNullOrBlank()) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                "tool" -> ToolPart(part)

                else -> Unit
            }
        }

        val error = message.info.error
        if (error != null && !error.isAbort) {
            Text(
                text = error.message ?: error.name ?: stringResource(R.string.opencode_chat_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun ToolPart(part: OpenCodePart) {
    val status = (part.state?.get("status") as? JsonPrimitive)?.content
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    HugeIcons.Wrench01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = part.tool ?: "tool",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (!status.isNullOrBlank()) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ChatInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    streaming: Boolean,
    agents: List<OpenCodeAgent>,
    selectedAgent: String?,
    onSelectAgent: (String?) -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (agents.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    agents.forEach { agent ->
                        FilterChip(
                            selected = agent.name == selectedAgent,
                            onClick = { onSelectAgent(agent.name) },
                            label = { Text(agent.name) },
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.opencode_chat_input_hint)) },
                    maxLines = 5,
                    shape = RoundedCornerShape(20.dp),
                )
                FilledIconButton(
                    onClick = onSend,
                    enabled = value.isNotBlank() && !streaming,
                ) {
                    Icon(
                        HugeIcons.ArrowUp02,
                        contentDescription = stringResource(R.string.opencode_chat_send),
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionDialog(
    request: PermissionRequest,
    onOnce: () -> Unit,
    onAlways: () -> Unit,
    onReject: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onReject,
        title = { Text(stringResource(R.string.opencode_permission_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.opencode_permission_message, request.permission))
                if (request.patterns.isNotEmpty()) {
                    Text(
                        text = request.patterns.joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onOnce) {
                Text(stringResource(R.string.opencode_permission_once))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onReject) {
                    Text(stringResource(R.string.opencode_permission_reject))
                }
                TextButton(onClick = onAlways) {
                    Text(stringResource(R.string.opencode_permission_always))
                }
            }
        },
    )
}

@Composable
private fun QuestionDialog(
    request: QuestionRequest,
    onSubmit: (List<List<String>>) -> Unit,
    onDismiss: () -> Unit,
) {
    val prompt = request.questions.firstOrNull() ?: return
    val selections = remember(request.id) { mutableStateListOf<String>() }
    var custom by remember(request.id) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(prompt.header ?: stringResource(R.string.opencode_question_title))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(prompt.question)
                prompt.options.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (prompt.multiple) {
                                    if (option.label in selections) {
                                        selections.remove(option.label)
                                    } else {
                                        selections.add(option.label)
                                    }
                                } else {
                                    selections.clear()
                                    selections.add(option.label)
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (prompt.multiple) {
                            Checkbox(
                                checked = option.label in selections,
                                onCheckedChange = null,
                            )
                        } else {
                            RadioButton(
                                selected = option.label in selections,
                                onClick = null,
                            )
                        }
                        Column(modifier = Modifier.padding(start = 8.dp)) {
                            Text(option.label, style = MaterialTheme.typography.bodyMedium)
                            option.description?.let { description ->
                                Text(
                                    text = description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (prompt.custom) {
                    OutlinedTextField(
                        value = custom,
                        onValueChange = { custom = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.opencode_question_custom_hint)) },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val answers = request.questions.mapIndexed { index, question ->
                        if (index == 0) {
                            if (custom.isNotBlank()) listOf(custom.trim()) else selections.toList()
                        } else {
                            question.options.firstOrNull()?.label?.let { listOf(it) } ?: emptyList()
                        }
                    }
                    onSubmit(answers)
                },
                enabled = selections.isNotEmpty() || custom.isNotBlank(),
            ) {
                Text(stringResource(R.string.opencode_question_submit))
            }
        },
    )
}
