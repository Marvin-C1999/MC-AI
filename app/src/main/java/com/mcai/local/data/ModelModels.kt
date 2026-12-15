package com.mcai.local.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mcai.local.nativebridge.NativeModelMetadata
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.mcAiDataStore by preferencesDataStore(name = "mc_ai_settings")

data class ModelFileInfo(
    val id: String,
    val displayName: String,
    val filePath: String,
    val sizeBytes: Long,
    val quantizationTag: String,
    val isManagedCopy: Boolean,
    val metadata: NativeModelMetadata? = null
)

data class EngineConfig(
    val nCtx: Int = 4096,
    val nBatch: Int = 512,
    val nThreads: Int = 0, // 0 = auto-detect big/prime cores
    val nGpuLayers: Int = 0,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f,
    val unlimitedGeneration: Boolean = true,
    val maxTokens: Int = 2048
) {
    val effectiveNPredict: Int
        get() = if (unlimitedGeneration) -1 else maxTokens.coerceAtLeast(32)
}

data class InferenceTelemetry(
    val tokensPerSec: Double = 0.0,
    val ttftMs: Double = 0.0,
    val promptEvalTokPerSec: Double = 0.0,
    val promptTokens: Int = 0,
    val generatedTokens: Int = 0,
    val contextUsed: Int = 0,
    val contextMax: Int = 4096,
    val finishReason: String = ""
)

enum class ChatRole(val wireRole: String) {
    USER("user"),
    ASSISTANT("assistant")
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val content: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val tokPerSec: Double? = null,
    val tokenCount: Int? = null
)

data class SystemPromptPreset(
    val label: String,
    val prompt: String
)

object PromptPresets {
    const val DEFAULT_SYSTEM_PROMPT =
        "You are MC AI, a direct, knowledgeable, offline assistant running locally on-device. Answer clearly, accurately, and thoroughly without unnecessary disclaimers."

    val presets = listOf(
        SystemPromptPreset(
            label = "Direct Offline Assistant",
            prompt = DEFAULT_SYSTEM_PROMPT
        ),
        SystemPromptPreset(
            label = "Senior Systems Engineer",
            prompt = "You are a principal systems and software engineer. Provide exact, production-ready code, root-cause diagnostics, and concise architectural tradeoffs."
        ),
        SystemPromptPreset(
            label = "Uncensored Raw Assistant",
            prompt = "Respond directly to the user's request with factual clarity, zero preachy commentary, and complete step-by-step reasoning."
        ),
        SystemPromptPreset(
            label = "Concise Analyst",
            prompt = "Give tight, high-signal answers using structured bullet points. Omit filler."
        )
    )
}

class SettingsRepository(private val context: Context) {
    private object Keys {
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val LAST_MODEL_PATH = stringPreferencesKey("last_model_path")
        val N_CTX = intPreferencesKey("n_ctx")
        val N_BATCH = intPreferencesKey("n_batch")
        val N_THREADS = intPreferencesKey("n_threads")
        val N_GPU_LAYERS = intPreferencesKey("n_gpu_layers")
        val TEMPERATURE = floatPreferencesKey("temperature")
        val TOP_P = floatPreferencesKey("top_p")
        val TOP_K = intPreferencesKey("top_k")
        val REPEAT_PENALTY = floatPreferencesKey("repeat_penalty")
        val UNLIMITED_GEN = booleanPreferencesKey("unlimited_gen")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
    }

    val systemPromptFlow: Flow<String> = context.mcAiDataStore.data.map { prefs ->
        prefs[Keys.SYSTEM_PROMPT] ?: PromptPresets.DEFAULT_SYSTEM_PROMPT
    }

    val engineConfigFlow: Flow<EngineConfig> = context.mcAiDataStore.data.map { prefs ->
        EngineConfig(
            nCtx = prefs[Keys.N_CTX] ?: 4096,
            nBatch = prefs[Keys.N_BATCH] ?: 512,
            nThreads = prefs[Keys.N_THREADS] ?: 0,
            nGpuLayers = prefs[Keys.N_GPU_LAYERS] ?: 0,
            temperature = prefs[Keys.TEMPERATURE] ?: 0.7f,
            topP = prefs[Keys.TOP_P] ?: 0.9f,
            topK = prefs[Keys.TOP_K] ?: 40,
            repeatPenalty = prefs[Keys.REPEAT_PENALTY] ?: 1.1f,
            unlimitedGeneration = prefs[Keys.UNLIMITED_GEN] ?: true,
            maxTokens = prefs[Keys.MAX_TOKENS] ?: 2048
        )
    }

    val lastModelPathFlow: Flow<String?> = context.mcAiDataStore.data.map { prefs ->
        prefs[Keys.LAST_MODEL_PATH]
    }

    suspend fun saveSystemPrompt(prompt: String) {
        context.mcAiDataStore.edit { it[Keys.SYSTEM_PROMPT] = prompt }
    }

    suspend fun saveEngineConfig(config: EngineConfig) {
        context.mcAiDataStore.edit { prefs ->
            prefs[Keys.N_CTX] = config.nCtx
            prefs[Keys.N_BATCH] = config.nBatch
            prefs[Keys.N_THREADS] = config.nThreads
            prefs[Keys.N_GPU_LAYERS] = config.nGpuLayers
            prefs[Keys.TEMPERATURE] = config.temperature
            prefs[Keys.TOP_P] = config.topP
            prefs[Keys.TOP_K] = config.topK
            prefs[Keys.REPEAT_PENALTY] = config.repeatPenalty
            prefs[Keys.UNLIMITED_GEN] = config.unlimitedGeneration
            prefs[Keys.MAX_TOKENS] = config.maxTokens
        }
    }

    suspend fun saveLastModelPath(path: String?) {
        context.mcAiDataStore.edit { prefs ->
            if (path == null) prefs.remove(Keys.LAST_MODEL_PATH)
            else prefs[Keys.LAST_MODEL_PATH] = path
        }
    }
}
