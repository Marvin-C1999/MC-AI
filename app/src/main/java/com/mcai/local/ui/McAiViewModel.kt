package com.mcai.local.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mcai.local.data.ChatMessage
import com.mcai.local.data.ChatRole
import com.mcai.local.data.DeviceRamStatus
import com.mcai.local.data.EngineConfig
import com.mcai.local.data.InferenceTelemetry
import com.mcai.local.data.ModelFileInfo
import com.mcai.local.data.ModelStorageManager
import com.mcai.local.data.PromptPresets
import com.mcai.local.data.SettingsRepository
import com.mcai.local.nativebridge.LlamaBridge
import com.mcai.local.nativebridge.LlamaCallback
import com.mcai.local.nativebridge.NativeChatMessage
import com.mcai.local.service.InferenceForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ImportProgressState(
    val active: Boolean = false,
    val copiedBytes: Long = 0L,
    val totalBytes: Long = -1L
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (copiedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class McAiUiState(
    val models: List<ModelFileInfo> = emptyList(),
    val activeModel: ModelFileInfo? = null,
    val isLoadingModel: Boolean = false,
    val isGenerating: Boolean = false,
    val detectedPerfCores: Int = 4,
    val systemPrompt: String = PromptPresets.DEFAULT_SYSTEM_PROMPT,
    val engineConfig: EngineConfig = EngineConfig(),
    val messages: List<ChatMessage> = emptyList(),
    val telemetry: InferenceTelemetry = InferenceTelemetry(),
    val importProgress: ImportProgressState = ImportProgressState(),
    val ramStatus: DeviceRamStatus? = null,
    val statusBanner: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class McAiViewModel(application: Application) : AndroidViewModel(application) {

    private val storage = ModelStorageManager(application)
    private val settings = SettingsRepository(application)
    private val nativeDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val _uiState = MutableStateFlow(McAiUiState())
    val uiState: StateFlow<McAiUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val perfCores = withContext(nativeDispatcher) {
                runCatching { LlamaBridge.nativeDetectPerformanceCores() }.getOrDefault(4)
            }
            val savedPrompt = settings.systemPromptFlow.first()
            val savedConfig = settings.engineConfigFlow.first()
            val localModels = storage.listLocalModels()
            val ram = storage.getDeviceRamStatus()

            _uiState.update {
                it.copy(
                    detectedPerfCores = perfCores,
                    systemPrompt = savedPrompt,
                    engineConfig = savedConfig,
                    models = localModels,
                    ramStatus = ram,
                    telemetry = it.telemetry.copy(contextMax = savedConfig.nCtx)
                )
            }
        }
    }

    fun refreshModelsAndRam() {
        viewModelScope.launch {
            val models = storage.listLocalModels()
            val ram = storage.getDeviceRamStatus()
            _uiState.update { it.copy(models = models, ramStatus = ram) }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    fun importGgufUri(uri: Uri) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    importProgress = ImportProgressState(active = true, copiedBytes = 0L, totalBytes = -1L),
                    statusBanner = null
                )
            }
            val result = storage.importGgufFromUri(uri) { copied, total ->
                _uiState.update {
                    it.copy(importProgress = ImportProgressState(active = true, copiedBytes = copied, totalBytes = total))
                }
            }
            _uiState.update { it.copy(importProgress = ImportProgressState(active = false)) }

            result.onSuccess { imported ->
                refreshModelsAndRam()
                loadModel(imported)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusBanner = err.message ?: "Failed to import GGUF file.")
                }
            }
        }
    }

    fun loadDirectPath(path: String) {
        viewModelScope.launch {
            val inspected = storage.inspectDirectPath(path)
            inspected.onSuccess { model ->
                loadModel(model)
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = err.message ?: "Unable to read GGUF path.") }
            }
        }
    }

    fun loadModel(model: ModelFileInfo) {
        if (_uiState.value.isLoadingModel) return
        viewModelScope.launch {
            if (_uiState.value.isGenerating) {
                LlamaBridge.nativeStopGeneration()
            }
            _uiState.update { it.copy(isLoadingModel = true, statusBanner = null) }

            val config = _uiState.value.engineConfig
            val metadata = withContext(nativeDispatcher) {
                LlamaBridge.nativeLoadModel(
                    path = model.filePath,
                    nCtx = config.nCtx,
                    nBatch = config.nBatch,
                    nThreads = config.nThreads,
                    nGpuLayers = config.nGpuLayers
                )
            }

            if (metadata == null) {
                _uiState.update {
                    it.copy(
                        isLoadingModel = false,
                        statusBanner = "Failed to load ${model.displayName}. Check available RAM or lower n_ctx."
                    )
                }
                return@launch
            }

            val enriched = model.copy(metadata = metadata)
            settings.saveLastModelPath(model.filePath)
            val ram = storage.getDeviceRamStatus()

            _uiState.update { state ->
                val updatedList = state.models.map { if (it.filePath == enriched.filePath) enriched else it }
                state.copy(
                    models = if (updatedList.any { it.filePath == enriched.filePath }) updatedList else listOf(enriched) + updatedList,
                    activeModel = enriched,
                    isLoadingModel = false,
                    ramStatus = ram,
                    telemetry = InferenceTelemetry(contextMax = config.nCtx),
                    statusBanner = "Loaded ${metadata.name} (${metadata.architecture})"
                )
            }
        }
    }

    fun unloadCurrentModel() {
        viewModelScope.launch {
            LlamaBridge.nativeStopGeneration()
            withContext(nativeDispatcher) {
                LlamaBridge.nativeUnloadModel()
            }
            val ram = storage.getDeviceRamStatus()
            _uiState.update {
                it.copy(
                    activeModel = null,
                    isGenerating = false,
                    ramStatus = ram,
                    telemetry = InferenceTelemetry(contextMax = it.engineConfig.nCtx),
                    statusBanner = "Model unloaded from memory."
                )
            }
        }
    }

    fun deleteModel(model: ModelFileInfo) {
        viewModelScope.launch {
            if (_uiState.value.activeModel?.filePath == model.filePath) {
                LlamaBridge.nativeStopGeneration()
                withContext(nativeDispatcher) { LlamaBridge.nativeUnloadModel() }
                _uiState.update { it.copy(activeModel = null, isGenerating = false) }
            }
            storage.deleteManagedModel(model)
            refreshModelsAndRam()
        }
    }

    fun updateSystemPrompt(prompt: String) {
        _uiState.update { it.copy(systemPrompt = prompt) }
        viewModelScope.launch { settings.saveSystemPrompt(prompt) }
    }

    fun updateEngineConfig(newConfig: EngineConfig, reconfigureNativeContext: Boolean) {
        _uiState.update {
            it.copy(
                engineConfig = newConfig,
                telemetry = it.telemetry.copy(contextMax = newConfig.nCtx)
            )
        }
        viewModelScope.launch {
            settings.saveEngineConfig(newConfig)
            if (reconfigureNativeContext && _uiState.value.activeModel != null) {
                LlamaBridge.nativeStopGeneration()
                val ok = withContext(nativeDispatcher) {
                    LlamaBridge.nativeReconfigureContext(
                        nCtx = newConfig.nCtx,
                        nBatch = newConfig.nBatch,
                        nThreads = newConfig.nThreads
                    )
                }
                if (!ok) {
                    _uiState.update {
                        it.copy(statusBanner = "Failed to resize context to ${newConfig.nCtx}. Lower n_ctx for available RAM.")
                    }
                }
            }
        }
    }

    fun clearChat() {
        if (_uiState.value.isGenerating) {
            stopGeneration()
        }
        _uiState.update {
            it.copy(
                messages = emptyList(),
                telemetry = InferenceTelemetry(contextMax = it.engineConfig.nCtx)
            )
        }
    }

    fun sendMessage(userText: String) {
        val trimmed = userText.trim()
        if (trimmed.isEmpty() || _uiState.value.isGenerating) return

        val active = _uiState.value.activeModel
        if (active == null) {
            _uiState.update { it.copy(statusBanner = "Load a local .gguf model first.") }
            return
        }

        val userMsg = ChatMessage(role = ChatRole.USER, content = trimmed)
        val assistantMsg = ChatMessage(role = ChatRole.ASSISTANT, content = "")

        val conversationSnapshot = (_uiState.value.messages + userMsg).map {
            NativeChatMessage(it.role.wireRole, it.content)
        }.toTypedArray()

        _uiState.update {
            it.copy(
                messages = it.messages + userMsg + assistantMsg,
                isGenerating = true,
                statusBanner = null,
                telemetry = InferenceTelemetry(contextMax = it.engineConfig.nCtx)
            )
        }

        runNativeGeneration(
            modelName = active.metadata?.name ?: active.displayName,
            assistantMsgId = assistantMsg.id,
            history = conversationSnapshot
        )
    }

    fun regenerateLastResponse() {
        if (_uiState.value.isGenerating) return
        val active = _uiState.value.activeModel ?: return
        val current = _uiState.value.messages
        val lastUserIdx = current.indexOfLast { it.role == ChatRole.USER }
        if (lastUserIdx < 0) return

        val trimmedHistory = current.subList(0, lastUserIdx + 1)
        val newAssistant = ChatMessage(role = ChatRole.ASSISTANT, content = "")
        val snapshot = trimmedHistory.map { NativeChatMessage(it.role.wireRole, it.content) }.toTypedArray()

        _uiState.update {
            it.copy(
                messages = trimmedHistory + newAssistant,
                isGenerating = true,
                telemetry = InferenceTelemetry(contextMax = it.engineConfig.nCtx)
            )
        }

        runNativeGeneration(
            modelName = active.metadata?.name ?: active.displayName,
            assistantMsgId = newAssistant.id,
            history = snapshot
        )
    }

    fun stopGeneration() {
        LlamaBridge.nativeStopGeneration()
    }

    private fun runNativeGeneration(
        modelName: String,
        assistantMsgId: String,
        history: Array<NativeChatMessage>
    ) {
        val app = getApplication<Application>()
        val config = _uiState.value.engineConfig
        val sysPrompt = _uiState.value.systemPrompt

        InferenceForegroundService.start(app, modelName)

        viewModelScope.launch {
            val tokenBuffer = StringBuilder()
            var lastUiPushMs = 0L
            var latestTokens = 0
            var latestTps = 0.0

            withContext(nativeDispatcher) {
                LlamaBridge.nativeGenerateChat(
                    systemPrompt = sysPrompt,
                    messages = history,
                    nPredict = config.effectiveNPredict,
                    temperature = config.temperature,
                    topP = config.topP,
                    topK = config.topK,
                    repeatPenalty = config.repeatPenalty,
                    callback = object : LlamaCallback {
                        override fun onToken(token: String) {
                            tokenBuffer.append(token)
                            val now = System.currentTimeMillis()
                            if (now - lastUiPushMs >= 32L) {
                                lastUiPushMs = now
                                val currentText = tokenBuffer.toString()
                                _uiState.update { state ->
                                    state.copy(
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMsgId) msg.copy(content = currentText) else msg
                                        }
                                    )
                                }
                            }
                        }

                        override fun onTelemetry(
                            tokPerSec: Double,
                            ttftMs: Double,
                            promptEvalTokPerSec: Double,
                            promptTokens: Int,
                            generatedTokens: Int,
                            ctxUsed: Int,
                            ctxMax: Int
                        ) {
                            latestTokens = generatedTokens
                            latestTps = tokPerSec
                            _uiState.update { state ->
                                state.copy(
                                    telemetry = InferenceTelemetry(
                                        tokensPerSec = tokPerSec,
                                        ttftMs = ttftMs,
                                        promptEvalTokPerSec = promptEvalTokPerSec,
                                        promptTokens = promptTokens,
                                        generatedTokens = generatedTokens,
                                        contextUsed = ctxUsed,
                                        contextMax = ctxMax
                                    )
                                )
                            }
                            if (generatedTokens % 16 == 0) {
                                InferenceForegroundService.update(app, modelName, generatedTokens, tokPerSec)
                            }
                        }

                        override fun onCompleted(finishReason: String) {
                            val finalText = tokenBuffer.toString()
                            _uiState.update { state ->
                                state.copy(
                                    isGenerating = false,
                                    messages = state.messages.map { msg ->
                                        if (msg.id == assistantMsgId) {
                                            msg.copy(
                                                content = finalText.ifEmpty { "[Stopped before first token]" },
                                                tokPerSec = latestTps,
                                                tokenCount = latestTokens
                                            )
                                        } else msg
                                    },
                                    telemetry = state.telemetry.copy(finishReason = finishReason)
                                )
                            }
                            InferenceForegroundService.stop(app)
                        }

                        override fun onError(message: String) {
                            val partial = tokenBuffer.toString()
                            _uiState.update { state ->
                                state.copy(
                                    isGenerating = false,
                                    statusBanner = message,
                                    messages = state.messages.map { msg ->
                                        if (msg.id == assistantMsgId && partial.isNotEmpty()) {
                                            msg.copy(content = partial)
                                        } else msg
                                    }
                                )
                            }
                            InferenceForegroundService.stop(app)
                        }
                    }
                )
            }
        }
    }

    override fun onCleared() {
        LlamaBridge.nativeStopGeneration()
        LlamaBridge.nativeUnloadModel()
        InferenceForegroundService.stop(getApplication())
        super.onCleared()
    }
}
