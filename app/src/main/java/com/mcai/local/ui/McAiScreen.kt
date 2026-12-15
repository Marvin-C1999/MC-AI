package com.mcai.local.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mcai.local.data.ChatMessage
import com.mcai.local.data.ChatRole
import com.mcai.local.data.EngineConfig
import com.mcai.local.data.ModelFileInfo
import com.mcai.local.data.ModelStorageManager
import com.mcai.local.data.PromptPresets
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McAiScreen(viewModel: McAiViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var inputDraft by remember { mutableStateOf("") }
    var showModelSheet by remember { mutableStateOf(false) }
    var showPromptSheet by remember { mutableStateOf(false) }
    var showTuningSheet by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    val ggufPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importGgufUri(uri)
        }
    }

    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.content?.length) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "MC AI",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = when {
                                state.isLoadingModel -> "Loading GGUF weights into RAM..."
                                state.activeModel != null -> {
                                    val meta = state.activeModel?.metadata
                                    "${meta?.name ?: state.activeModel?.displayName} · ${state.activeModel?.quantizationTag}"
                                }
                                else -> "Offline Runtime · No model loaded"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(onClick = {
                            viewModel.refreshModelsAndRam()
                            showModelSheet = true
                        }) {
                            Icon(Icons.Default.Memory, contentDescription = "Models")
                        }
                        IconButton(onClick = { showPromptSheet = true }) {
                            Icon(Icons.Default.Psychology, contentDescription = "System Prompt")
                        }
                        IconButton(onClick = { showTuningSheet = true }) {
                            Icon(Icons.Default.Tune, contentDescription = "Engine Parameters")
                        }
                        IconButton(
                            onClick = { viewModel.clearChat() },
                            enabled = state.messages.isNotEmpty()
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Clear Chat")
                        }
                    }
                }

                // Live inference telemetry strip
                TelemetryStrip(state = state)
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = inputDraft,
                        onValueChange = { inputDraft = it },
                        modifier = Modifier.weight(1f),
                        placeholder = {
                            Text(
                                if (state.activeModel != null) "Message local model (no turn limit)..."
                                else "Load a .gguf model to start..."
                            )
                        },
                        maxLines = 5,
                        shape = RoundedCornerShape(12.dp)
                    )

                    if (state.isGenerating) {
                        Button(
                            onClick = { viewModel.stopGeneration() },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop")
                            Spacer(Modifier.width(4.dp))
                            Text("Stop")
                        }
                    } else {
                        Button(
                            onClick = {
                                val text = inputDraft
                                inputDraft = ""
                                viewModel.sendMessage(text)
                            },
                            enabled = inputDraft.isNotBlank() && state.activeModel != null && !state.isLoadingModel,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Generate")
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            state.statusBanner?.let { banner ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = banner,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.dismissBanner() }) {
                            Text("Dismiss")
                        }
                    }
                }
            }

            if (state.messages.isEmpty()) {
                EmptyChatState(
                    hasModel = state.activeModel != null,
                    perfCores = state.detectedPerfCores,
                    ramAvailable = state.ramStatus?.availableRamBytes ?: 0L,
                    onOpenModels = {
                        viewModel.refreshModelsAndRam()
                        showModelSheet = true
                    }
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(state.messages, key = { it.id }) { msg ->
                        ChatTurnCard(
                            message = msg,
                            isLastAssistant = msg.role == ChatRole.ASSISTANT && msg.id == state.messages.lastOrNull()?.id,
                            isGenerating = state.isGenerating,
                            onCopy = { copyToClipboard(context, msg.content) },
                            onRegenerate = { viewModel.regenerateLastResponse() }
                        )
                    }
                }
            }
        }
    }

    if (showModelSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModelSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            ModelManagerSheet(
                state = state,
                onPickFile = { ggufPicker.launch(arrayOf("*/*")) },
                onLoadDirectPath = { path -> viewModel.loadDirectPath(path) },
                onSelectModel = { model ->
                    viewModel.loadModel(model)
                    showModelSheet = false
                },
                onUnload = { viewModel.unloadCurrentModel() },
                onDelete = { model -> viewModel.deleteModel(model) }
            )
        }
    }

    if (showPromptSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPromptSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            SystemPromptSheet(
                currentPrompt = state.systemPrompt,
                onSave = { updated ->
                    viewModel.updateSystemPrompt(updated)
                    showPromptSheet = false
                }
            )
        }
    }

    if (showTuningSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTuningSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            EngineTuningSheet(
                currentConfig = state.engineConfig,
                detectedCores = state.detectedPerfCores,
                hasActiveModel = state.activeModel != null,
                onApply = { updated, reinitContext ->
                    viewModel.updateEngineConfig(updated, reinitContext)
                    showTuningSheet = false
                }
            )
        }
    }
}

@Composable
private fun TelemetryStrip(state: McAiUiState) {
    val t = state.telemetry
    val ctxFraction = if (t.contextMax > 0) (t.contextUsed.toFloat() / t.contextMax.toFloat()).coerceIn(0f, 1f) else 0f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Gen %.1f tok/s · TTFT %.0f ms · Prompt %.1f tok/s".format(
                    t.tokensPerSec,
                    t.ttftMs,
                    t.promptEvalTokPerSec
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "${t.contextUsed}/${t.contextMax} ctx",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { ctxFraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp),
            color = if (ctxFraction > 0.85f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

@Composable
private fun EmptyChatState(
    hasModel: Boolean,
    perfCores: Int,
    ramAvailable: Long,
    onOpenModels: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = if (hasModel) "Local Engine Ready" else "Offline GGUF Inference",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (hasModel) {
                "Send any prompt below. Unlimited turns, custom system instructions, and 100% on-device execution."
            } else {
                "Load a quantized .gguf model from device storage. Detected $perfCores performance CPU cores · ${ModelStorageManager.formatBytes(ramAvailable)} RAM currently free."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!hasModel) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onOpenModels, shape = RoundedCornerShape(10.dp)) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Load GGUF Model")
            }
        }
    }
}

@Composable
private fun ChatTurnCard(
    message: ChatMessage,
    isLastAssistant: Boolean,
    isGenerating: Boolean,
    onCopy: () -> Unit,
    onRegenerate: () -> Unit
) {
    val isUser = message.role == ChatRole.USER
    Surface(
        color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isUser) "You" else "MC AI",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.secondary
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!isUser && message.tokPerSec != null && message.tokenCount != null) {
                        Text(
                            text = "${message.tokenCount} tok · %.1f tok/s".format(message.tokPerSec),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                    if (!isUser && message.content.isNotEmpty()) {
                        IconButton(onClick = onCopy, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Copy",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    if (isLastAssistant && !isGenerating) {
                        IconButton(onClick = onRegenerate, modifier = Modifier.size(28.dp)) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Regenerate",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = message.content.ifEmpty { "..." },
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = if (!isUser && message.content.contains("```")) FontFamily.Monospace else FontFamily.SansSerif,
                color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun ModelManagerSheet(
    state: McAiUiState,
    onPickFile: () -> Unit,
    onLoadDirectPath: (String) -> Unit,
    onSelectModel: (ModelFileInfo) -> Unit,
    onUnload: () -> Unit,
    onDelete: (ModelFileInfo) -> Unit
) {
    var directPath by remember { mutableStateOf("/sdcard/Download/") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Local GGUF Models", style = MaterialTheme.typography.titleLarge)

        state.ramStatus?.let { ram ->
            Text(
                text = "Device RAM: ${ModelStorageManager.formatBytes(ram.availableRamBytes)} free / ${ModelStorageManager.formatBytes(ram.totalRamBytes)} total",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (state.importProgress.active) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Importing GGUF (${ModelStorageManager.formatBytes(state.importProgress.copiedBytes)})...",
                    style = MaterialTheme.typography.bodyMedium
                )
                LinearProgressIndicator(
                    progress = { state.importProgress.fraction },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onPickFile,
                enabled = !state.importProgress.active,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Import .gguf File")
            }

            if (state.activeModel != null) {
                OutlinedButton(
                    onClick = onUnload,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Unload")
                }
            }
        }

        state.activeModel?.metadata?.let { meta ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Active Model Metadata", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                    Text("${meta.name} (${meta.architecture})", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "Params: ${"%.2f".format(meta.parameterCount / 1e9)}B · Train ctx: ${meta.contextTrainLength} · Vocab: ${meta.vocabSize} · Template: ${if (meta.hasChatTemplate) "Embedded" else "ChatML Fallback"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        OutlinedTextField(
            value = directPath,
            onValueChange = { directPath = it },
            label = { Text("Direct local path (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                TextButton(onClick = { onLoadDirectPath(directPath) }) {
                    Text("Load")
                }
            }
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        if (state.models.isEmpty()) {
            Text(
                text = "No imported .gguf models yet. Tap Import .gguf File to select weights such as Q4_K_M or IQ4_XS from Downloads.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            state.models.forEach { model ->
                val isActive = state.activeModel?.filePath == model.filePath
                Surface(
                    color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = model.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${ModelStorageManager.formatBytes(model.sizeBytes)} · ${model.quantizationTag}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { onSelectModel(model) }) {
                                Text(if (isActive) "Active" else "Load")
                            }
                            if (model.isManagedCopy) {
                                IconButton(onClick = { onDelete(model) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete")
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SystemPromptSheet(
    currentPrompt: String,
    onSave: (String) -> Unit
) {
    var draft by remember(currentPrompt) { mutableStateOf(currentPrompt) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("System Prompt", style = MaterialTheme.typography.titleLarge)
        Text(
            text = "Choose a preset or write unrestricted custom instructions injected at the start of every prompt.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PromptPresets.presets.forEach { preset ->
                OutlinedButton(
                    onClick = { draft = preset.prompt },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(preset.label)
                }
            }
        }

        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text("Custom System Instructions") },
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = { onSave(draft.trim()) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text("Save System Prompt")
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun EngineTuningSheet(
    currentConfig: EngineConfig,
    detectedCores: Int,
    hasActiveModel: Boolean,
    onApply: (EngineConfig, Boolean) -> Unit
) {
    var nCtx by remember(currentConfig) { mutableIntStateOf(currentConfig.nCtx) }
    var nBatch by remember(currentConfig) { mutableIntStateOf(currentConfig.nBatch) }
    var nThreads by remember(currentConfig) { mutableIntStateOf(currentConfig.nThreads) }
    var nGpuLayers by remember(currentConfig) { mutableIntStateOf(currentConfig.nGpuLayers) }
    var temperature by remember(currentConfig) { mutableFloatStateOf(currentConfig.temperature) }
    var topP by remember(currentConfig) { mutableFloatStateOf(currentConfig.topP) }
    var topK by remember(currentConfig) { mutableIntStateOf(currentConfig.topK) }
    var repeatPenalty by remember(currentConfig) { mutableFloatStateOf(currentConfig.repeatPenalty) }
    var unlimited by remember(currentConfig) { mutableStateOf(currentConfig.unlimitedGeneration) }
    var maxTokens by remember(currentConfig) { mutableIntStateOf(currentConfig.maxTokens) }

    val contextChanged = nCtx != currentConfig.nCtx || nBatch != currentConfig.nBatch || nThreads != currentConfig.nThreads

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Runtime & Sampler Tuning", style = MaterialTheme.typography.titleLarge)

        SliderSetting("Context Window (n_ctx)", "$nCtx tokens", nCtx.toFloat(), 512f..16384f, 30) {
            nCtx = ((it / 512f).roundToInt() * 512).coerceIn(512, 16384)
        }
        SliderSetting("Batch Size (n_batch)", "$nBatch", nBatch.toFloat(), 64f..1024f, 14) {
            nBatch = ((it / 64f).roundToInt() * 64).coerceIn(64, 1024)
        }
        SliderSetting(
            label = "CPU Threads (n_threads)",
            valueText = if (nThreads == 0) "Auto ($detectedCores perf cores)" else "$nThreads threads",
            value = nThreads.toFloat(),
            range = 0f..12f,
            steps = 11
        ) {
            nThreads = it.roundToInt()
        }
        SliderSetting("GPU Layers (n_gpu_layers)", "$nGpuLayers", nGpuLayers.toFloat(), 0f..64f, 63) {
            nGpuLayers = it.roundToInt()
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        SliderSetting("Temperature", "%.2f".format(temperature), temperature, 0f..1.5f, 29) {
            temperature = (it * 20f).roundToInt() / 20f
        }
        SliderSetting("Top-P", "%.2f".format(topP), topP, 0.1f..1.0f, 17) {
            topP = (it * 20f).roundToInt() / 20f
        }
        SliderSetting("Top-K", "$topK", topK.toFloat(), 1f..100f, 98) {
            topK = it.roundToInt()
        }
        SliderSetting("Repeat Penalty", "%.2f".format(repeatPenalty), repeatPenalty, 1.0f..1.5f, 24) {
            repeatPenalty = (it * 20f).roundToInt() / 20f
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Unlimited Generation (n_predict = -1)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text("Streams continuously until EOG or Stop press", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = unlimited, onCheckedChange = { unlimited = it })
        }

        if (!unlimited) {
            SliderSetting("Max Output Tokens", "$maxTokens", maxTokens.toFloat(), 128f..8192f, 62) {
                maxTokens = ((it / 128f).roundToInt() * 128).coerceIn(128, 8192)
            }
        }

        Button(
            onClick = {
                val updated = EngineConfig(
                    nCtx = nCtx,
                    nBatch = nBatch,
                    nThreads = nThreads,
                    nGpuLayers = nGpuLayers,
                    temperature = temperature,
                    topP = topP,
                    topK = topK,
                    repeatPenalty = repeatPenalty,
                    unlimitedGeneration = unlimited,
                    maxTokens = maxTokens
                )
                onApply(updated, hasActiveModel && contextChanged)
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text(if (hasActiveModel && contextChanged) "Save & Reallocate Context" else "Save Parameters")
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SliderSetting(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = range, steps = steps)
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("MC AI Output", text))
}
