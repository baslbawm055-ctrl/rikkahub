package me.rerere.rikkahub.ui.pages.opencode

import android.text.format.DateUtils
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Key01
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.utils.plus
import me.rerere.opencode.OpenCodeProvider
import me.rerere.opencode.OpenCodeRuntimeState
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel

@Composable
fun OpenCodePage(vm: OpenCodeVM = koinViewModel()) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val navController = LocalNavController.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var confirmUninstall by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.opencode_page_title)) },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = vm::refresh) {
                        Icon(HugeIcons.Refresh, contentDescription = stringResource(R.string.opencode_action_refresh))
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                RuntimeCard(
                    state = state,
                    onInstall = vm::install,
                    onStart = vm::start,
                    onStop = vm::stop,
                    onUninstall = { confirmUninstall = true },
                )
            }

            state.error?.let { message ->
                item {
                    ErrorCard(message = message, onDismiss = vm::dismissError)
                }
            }

            item {
                SessionsCard(
                    state = state,
                    onNewChat = { navController.navigate(Screen.OpenCodeChat(null)) },
                    onOpen = { id -> navController.navigate(Screen.OpenCodeChat(id)) },
                )
            }

            item {
                ProvidersCard(state = state, onSave = vm::saveProviderApiKey)
            }

            item {
                LogCard(state = state, onToggle = vm::toggleLog)
            }
        }
    }

    RikkaConfirmDialog(
        show = confirmUninstall,
        title = stringResource(R.string.opencode_uninstall_confirm_title),
        confirmText = stringResource(R.string.opencode_confirm),
        dismissText = stringResource(R.string.opencode_cancel),
        onConfirm = {
            confirmUninstall = false
            vm.uninstall()
        },
        onDismiss = { confirmUninstall = false },
    ) {
        Text(stringResource(R.string.opencode_uninstall_confirm_message))
    }
}

@Composable
private fun RuntimeCard(
    state: OpenCodeUiState,
    onInstall: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onUninstall: () -> Unit,
) {
    val containerColor = MaterialTheme.colorScheme.primaryContainer
    val contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    val runtime = state.runtime

    CardGroup(title = { Text(stringResource(R.string.opencode_runtime_section)) }) {
        item(
            leadingContent = {
                CardGroupIcon(
                    HugeIcons.ComputerTerminal01,
                    containerColor = containerColor,
                    contentColor = contentColor,
                )
            },
            headlineContent = { Text(runtimeStatusTitle(state)) },
            supportingContent = { Text(runtimeStatusDetail(state)) },
        )
        if (runtime is OpenCodeRuntimeState.Installing) {
            item(
                overlineContent = { Text(runtime.step) },
                headlineContent = {
                    LinearProgressIndicator(
                        progress = { runtime.progress?.coerceIn(0f, 1f) ?: 0f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
            )
        }
        item(
            headlineContent = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (runtime is OpenCodeRuntimeState.Running) {
                        Button(onClick = onStop, enabled = !state.busy) {
                            Text(stringResource(R.string.opencode_action_stop))
                        }
                    } else {
                        Button(
                            onClick = if (state.runtime is OpenCodeRuntimeState.NotInstalled) onInstall else onStart,
                            enabled = !state.busy,
                        ) {
                            Text(
                                stringResource(
                                    if (state.runtime is OpenCodeRuntimeState.NotInstalled) {
                                        R.string.opencode_action_install
                                    } else {
                                        R.string.opencode_action_start
                                    },
                                ),
                            )
                        }
                    }
                    if (runtime !is OpenCodeRuntimeState.NotInstalled) {
                        OutlinedButton(onClick = onUninstall, enabled = !state.busy) {
                            Text(stringResource(R.string.opencode_action_uninstall))
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun SessionsCard(
    state: OpenCodeUiState,
    onNewChat: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val containerColor = MaterialTheme.colorScheme.secondaryContainer
    val contentColor = MaterialTheme.colorScheme.onSecondaryContainer

    CardGroup(title = { Text(stringResource(R.string.opencode_sessions_section)) }) {
        item(
            onClick = if (state.running) onNewChat else null,
            leadingContent = {
                CardGroupIcon(
                    HugeIcons.Add01,
                    containerColor = containerColor,
                    contentColor = contentColor,
                )
            },
            headlineContent = { Text(stringResource(R.string.opencode_action_new_chat)) },
            supportingContent = {
                if (!state.running) Text(stringResource(R.string.opencode_start_required))
            },
        )
        if (state.running) {
            if (state.sessions.isEmpty() && !state.loadingSessions) {
                item(
                    leadingContent = {
                        CardGroupIcon(
                            HugeIcons.BubbleChat,
                            containerColor = containerColor,
                            contentColor = contentColor,
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.opencode_no_sessions)) },
                )
            }
            state.sessions.forEach { session ->
                item(
                    onClick = { onOpen(session.id) },
                    leadingContent = {
                        CardGroupIcon(
                            HugeIcons.BubbleChat,
                            containerColor = containerColor,
                            contentColor = contentColor,
                        )
                    },
                    headlineContent = {
                        Text(
                            text = session.title.ifBlank { session.id },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        val updated = session.time.updated ?: session.time.created
                        if (updated > 0) {
                            Text(
                                DateUtils.getRelativeTimeSpanString(updated).toString(),
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ProvidersCard(
    state: OpenCodeUiState,
    onSave: (String, String) -> Unit,
) {
    if (!state.running) return
    var selected by remember { mutableStateOf<OpenCodeProvider?>(null) }
    val containerColor = MaterialTheme.colorScheme.tertiaryContainer
    val contentColor = MaterialTheme.colorScheme.onTertiaryContainer

    CardGroup(title = { Text(stringResource(R.string.opencode_providers_section)) }) {
        if (state.providers.isEmpty()) {
            item(
                leadingContent = {
                    CardGroupIcon(
                        HugeIcons.Key01,
                        containerColor = containerColor,
                        contentColor = contentColor,
                    )
                },
                headlineContent = { Text(stringResource(R.string.opencode_providers_empty)) },
            )
        }
        state.providers.forEach { provider ->
            item(
                onClick = { selected = provider },
                leadingContent = {
                    CardGroupIcon(
                        HugeIcons.Key01,
                        containerColor = containerColor,
                        contentColor = contentColor,
                    )
                },
                headlineContent = { Text(provider.name) },
                supportingContent = { Text(provider.id) },
                trailingContent = {
                    CardGroupValue(
                        if (provider.id in state.connectedProviders) {
                            stringResource(R.string.opencode_provider_connected)
                        } else {
                            stringResource(R.string.opencode_provider_add_key)
                        },
                    )
                },
            )
        }
    }

    selected?.let { provider ->
        var apiKey by remember(provider.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(stringResource(R.string.opencode_provider_dialog_title, provider.name)) },
            text = {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.opencode_provider_api_key)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSave(provider.id, apiKey)
                        selected = null
                    },
                    enabled = apiKey.isNotBlank(),
                ) {
                    Text(stringResource(R.string.opencode_provider_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { selected = null }) {
                    Text(stringResource(R.string.opencode_cancel))
                }
            },
        )
    }
}

@Composable
private fun LogCard(state: OpenCodeUiState, onToggle: () -> Unit) {
    CardGroup(title = { Text(stringResource(R.string.opencode_log_section)) }) {
        item(
            onClick = onToggle,
            leadingContent = { CardGroupIcon(HugeIcons.File02) },
            headlineContent = {
                Text(
                    stringResource(
                        if (state.showLog) R.string.opencode_hide_log else R.string.opencode_show_log,
                    ),
                )
            },
            trailingContent = {
                Icon(
                    if (state.showLog) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                )
            },
        )
        if (state.showLog) {
            formItem {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = state.log.ifBlank { stringResource(R.string.opencode_log_empty) },
                        modifier = Modifier
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                        fontFamily = JetbrainsMono,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorCard(message: String, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(message, style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider(color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.2f))
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.opencode_dismiss))
            }
        }
    }
}

@Composable
private fun runtimeStatusTitle(state: OpenCodeUiState): String {
    val runtime = state.runtime
    return when (runtime) {
        OpenCodeRuntimeState.NotInstalled -> stringResource(R.string.opencode_status_not_installed)
        is OpenCodeRuntimeState.Installing -> stringResource(R.string.opencode_status_installing)
        is OpenCodeRuntimeState.Installed -> stringResource(R.string.opencode_status_installed)
        OpenCodeRuntimeState.Starting -> stringResource(R.string.opencode_status_starting)
        is OpenCodeRuntimeState.Running -> stringResource(R.string.opencode_status_running, runtime.port)
        is OpenCodeRuntimeState.Stopped -> stringResource(R.string.opencode_status_stopped)
        is OpenCodeRuntimeState.Error -> stringResource(R.string.opencode_status_error)
    }
}

@Composable
private fun runtimeStatusDetail(state: OpenCodeUiState): String {
    val runtime = state.runtime
    return when (runtime) {
        is OpenCodeRuntimeState.Installing -> runtime.step
        is OpenCodeRuntimeState.Installed -> runtime.version.orEmpty()
        is OpenCodeRuntimeState.Running -> runtime.version.orEmpty()
        is OpenCodeRuntimeState.Stopped -> runtime.version.orEmpty()
        is OpenCodeRuntimeState.Error -> runtime.message
        else -> stringResource(R.string.opencode_status_detail_idle)
    }
}
