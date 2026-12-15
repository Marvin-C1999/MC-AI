package com.mcai.local.nativebridge

data class NativeModelMetadata(
    val name: String,
    val architecture: String,
    val parameterCount: Long,
    val contextTrainLength: Int,
    val vocabSize: Int,
    val hasChatTemplate: Boolean
)

data class NativeChatMessage(
    val role: String,
    val content: String
)

interface LlamaCallback {
    fun onToken(token: String)
    fun onTelemetry(
        tokPerSec: Double,
        ttftMs: Double,
        promptEvalTokPerSec: Double,
        promptTokens: Int,
        generatedTokens: Int,
        ctxUsed: Int,
        ctxMax: Int
    )
    fun onCompleted(finishReason: String)
    fun onError(message: String)
}

object LlamaBridge {
    init {
        System.loadLibrary("mcai_llama")
    }

    external fun nativeDetectPerformanceCores(): Int

    external fun nativeLoadModel(
        path: String,
        nCtx: Int,
        nBatch: Int,
        nThreads: Int,
        nGpuLayers: Int
    ): NativeModelMetadata?

    external fun nativeReconfigureContext(
        nCtx: Int,
        nBatch: Int,
        nThreads: Int
    ): Boolean

    external fun nativeUnloadModel()

    external fun nativeStopGeneration()

    external fun nativeGenerateChat(
        systemPrompt: String,
        messages: Array<NativeChatMessage>,
        nPredict: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        callback: LlamaCallback
    )
}
