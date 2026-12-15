#include <jni.h>
#include <android/log.h>
#include <llama.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

#define LOG_TAG "MCAI_JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct EngineState {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::string model_path;
    int32_t n_ctx = 4096;
    int32_t n_batch = 512;
    int32_t n_threads = 4;
    int32_t n_gpu_layers = 0;
};

EngineState g_engine;
std::mutex g_engine_mutex;
std::once_flag g_backend_once;

// Lock-free atomic flags so UI Stop presses never block on inference mutex
std::atomic<bool> g_is_generating{false};
std::atomic<bool> g_cancel_requested{false};

void ensureBackendInitialized() {
    std::call_once(g_backend_once, []() {
        llama_backend_init();
        LOGI("llama_backend_init completed");
    });
}

void freeContextLocked() {
    if (g_engine.ctx != nullptr) {
        llama_free(g_engine.ctx);
        g_engine.ctx = nullptr;
    }
}

void unloadModelLocked() {
    freeContextLocked();
    if (g_engine.model != nullptr) {
        llama_model_free(g_engine.model);
        g_engine.model = nullptr;
    }
    g_engine.vocab = nullptr;
    g_engine.model_path.clear();
}

int32_t detectPerformanceCores() {
    std::vector<long> max_freqs;
    for (int cpu = 0; cpu < 16; ++cpu) {
        std::string path = "/sys/devices/system/cpu/cpu" + std::to_string(cpu) + "/cpufreq/cpuinfo_max_freq";
        std::ifstream file(path);
        if (!file.is_open()) {
            continue;
        }
        long freq = 0;
        if (file >> freq && freq > 0) {
            max_freqs.push_back(freq);
        }
    }

    if (max_freqs.empty()) {
        unsigned int hw = std::thread::hardware_concurrency();
        return static_cast<int32_t>(std::max(2u, std::min(4u, hw > 2 ? hw / 2 : 2u)));
    }

    auto [min_it, max_it] = std::minmax_element(max_freqs.begin(), max_freqs.end());
    long min_freq = *min_it;
    long max_freq = *max_it;

    if (max_freq == min_freq) {
        return static_cast<int32_t>(std::max<size_t>(2, std::min<size_t>(6, max_freqs.size() / 2)));
    }

    // Count big/prime cores whose max clock sits in the upper 75% of the SoC clock band
    long threshold = min_freq + ((max_freq - min_freq) * 35) / 100;
    int32_t perf_cores = 0;
    for (long f : max_freqs) {
        if (f >= threshold) {
            ++perf_cores;
        }
    }

    return std::max(2, std::min(8, perf_cores));
}

std::string getMetaString(const llama_model * model, const char * key, const std::string & fallback) {
    char buf[512];
    int32_t res = llama_model_meta_val_str(model, key, buf, sizeof(buf));
    if (res >= 0) {
        return std::string(buf);
    }
    return fallback;
}

// Extracts only complete valid UTF-8 sequences from `buffer`, keeping trailing partial bytes
std::string popCompleteUtf8(std::string & buffer) {
    if (buffer.empty()) {
        return {};
    }

    size_t valid_end = buffer.size();
    size_t i = buffer.size();
    size_t check_back = std::min<size_t>(4, buffer.size());

    // Scan the last up to 4 bytes for an incomplete multi-byte UTF-8 leader
    for (size_t offset = 1; offset <= check_back; ++offset) {
        unsigned char c = static_cast<unsigned char>(buffer[i - offset]);
        if ((c & 0x80) == 0x00) {
            // ASCII byte: everything up to here is complete
            break;
        }
        if ((c & 0xC0) == 0xC0) {
            // Found UTF-8 leading byte
            size_t expected_len = 1;
            if ((c & 0xE0) == 0xC0) expected_len = 2;
            else if ((c & 0xF0) == 0xE0) expected_len = 3;
            else if ((c & 0xF8) == 0xF0) expected_len = 4;

            if (offset < expected_len) {
                valid_end = i - offset;
            }
            break;
        }
    }

    if (valid_end == 0) {
        return {};
    }

    std::string out = buffer.substr(0, valid_end);
    buffer.erase(0, valid_end);
    return out;
}

struct ChatEntry {
    std::string role;
    std::string content;
};

std::string formatPromptWithTemplate(
    const llama_model * model,
    const std::string & system_prompt,
    const std::vector<ChatEntry> & messages
) {
    std::vector<llama_chat_message> chat_msgs;
    chat_msgs.reserve(messages.size() + 1);

    if (!system_prompt.empty()) {
        chat_msgs.push_back({"system", system_prompt.c_str()});
    }
    for (const auto & msg : messages) {
        chat_msgs.push_back({msg.role.c_str(), msg.content.c_str()});
    }

    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl != nullptr && tmpl[0] != '\0') {
        int32_t required = llama_chat_apply_template(
            tmpl,
            chat_msgs.data(),
            chat_msgs.size(),
            true,
            nullptr,
            0
        );
        if (required > 0) {
            std::vector<char> formatted(static_cast<size_t>(required) + 1, '\0');
            int32_t written = llama_chat_apply_template(
                tmpl,
                chat_msgs.data(),
                chat_msgs.size(),
                true,
                formatted.data(),
                static_cast<int32_t>(formatted.size())
            );
            if (written > 0) {
                return std::string(formatted.data(), static_cast<size_t>(written));
            }
        }
    }

    // Fallback ChatML format for raw/abliterated GGUFs lacking an embedded chat_template
    std::ostringstream oss;
    for (const auto & m : chat_msgs) {
        oss << "<|im_start|>" << m.role << "\n" << m.content << "<|im_end|>\n";
    }
    oss << "<|im_start|>assistant\n";
    return oss.str();
}

std::vector<llama_token> tokenizeText(const llama_vocab * vocab, const std::string & text, bool add_special) {
    int32_t n_tokens_est = static_cast<int32_t>(text.size()) + 16;
    std::vector<llama_token> tokens(static_cast<size_t>(n_tokens_est));
    int32_t n_tokens = llama_tokenize(
        vocab,
        text.c_str(),
        static_cast<int32_t>(text.size()),
        tokens.data(),
        static_cast<int32_t>(tokens.size()),
        add_special,
        true
    );

    if (n_tokens < 0) {
        tokens.resize(static_cast<size_t>(-n_tokens));
        n_tokens = llama_tokenize(
            vocab,
            text.c_str(),
            static_cast<int32_t>(text.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            add_special,
            true
        );
    }

    if (n_tokens < 0) {
        return {};
    }
    tokens.resize(static_cast<size_t>(n_tokens));
    return tokens;
}

jobject createMetadataObject(JNIEnv * env, const llama_model * model, const std::string & path) {
    jclass cls = env->FindClass("com/mcai/local/nativebridge/NativeModelMetadata");
    if (cls == nullptr) return nullptr;
    jmethodID ctor = env->GetMethodID(
        cls,
        "<init>",
        "(Ljava/lang/String;Ljava/lang/String;JIIZ)V"
    );
    if (ctor == nullptr) return nullptr;

    std::string name = getMetaString(model, "general.name", "");
    if (name.empty()) {
        size_t slash = path.find_last_of('/');
        name = (slash != std::string::npos) ? path.substr(slash + 1) : path;
    }
    std::string arch = getMetaString(model, "general.architecture", "unknown");
    int64_t params = static_cast<int64_t>(llama_model_n_params(model));
    int32_t n_ctx_train = llama_model_n_ctx_train(model);
    int32_t vocab_size = llama_vocab_n_tokens(llama_model_get_vocab(model));
    bool has_template = llama_model_chat_template(model, nullptr) != nullptr;

    jstring jName = env->NewStringUTF(name.c_str());
    jstring jArch = env->NewStringUTF(arch.c_str());

    jobject obj = env->NewObject(
        cls,
        ctor,
        jName,
        jArch,
        static_cast<jlong>(params),
        static_cast<jint>(n_ctx_train),
        static_cast<jint>(vocab_size),
        static_cast<jboolean>(has_template ? JNI_TRUE : JNI_FALSE)
    );

    env->DeleteLocalRef(jName);
    env->DeleteLocalRef(jArch);
    env->DeleteLocalRef(cls);
    return obj;
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *, void *) {
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *, void *) {
    g_cancel_requested.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    unloadModelLocked();
    llama_backend_free();
}

JNIEXPORT jint JNICALL
Java_com_mcai_local_nativebridge_LlamaBridge_nativeDetectPerformanceCores(JNIEnv *, jobject) {
    return static_cast<jint>(detectPerformanceCores());
}

JNIEXPORT jobject JNICALL
Java_com_mcai_local_nativebridge_LlamaBridge_nativeLoadModel(
    JNIEnv * env,
    jobject,
    jstring jPath,
    jint nCtx,
    jint nBatch,
    jint nThreads,
    jint nGpuLayers
) {
    if (jPath == nullptr) return nullptr;
    const char * rawPath = env->GetStringUTFChars(jPath, nullptr);
    if (rawPath == nullptr) return nullptr;
    std::string path(rawPath);
    env->ReleaseStringUTFChars(jPath, rawPath);

    // Signal any running generation to abort before acquiring the engine lock
    g_cancel_requested.store(true, std::memory_order_release);

    std::lock_guard<std::mutex> lock(g_engine_mutex);
    ensureBackendInitialized();
    unloadModelLocked();

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = std::max(0, static_cast<int32_t>(nGpuLayers));
    mparams.use_mmap = true;

    LOGI("Loading GGUF model: %s", path.c_str());
    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    if (model == nullptr) {
        LOGE("Failed to load GGUF model from %s", path.c_str());
        return nullptr;
    }

    int32_t resolved_threads = nThreads > 0 ? static_cast<int32_t>(nThreads) : detectPerformanceCores();
    int32_t resolved_ctx = std::max(512, static_cast<int32_t>(nCtx));
    int32_t resolved_batch = std::max(32, std::min(resolved_ctx, static_cast<int32_t>(nBatch)));

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(resolved_ctx);
    cparams.n_batch = static_cast<uint32_t>(resolved_batch);
    cparams.n_ubatch = static_cast<uint32_t>(std::min(resolved_batch, 512));
    cparams.n_threads = resolved_threads;
    cparams.n_threads_batch = resolved_threads;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (ctx == nullptr) {
        LOGE("Failed to create llama_context (n_ctx=%d)", resolved_ctx);
        llama_model_free(model);
        return nullptr;
    }

    g_engine.model = model;
    g_engine.ctx = ctx;
    g_engine.vocab = llama_model_get_vocab(model);
    g_engine.model_path = path;
    g_engine.n_ctx = resolved_ctx;
    g_engine.n_batch = resolved_batch;
    g_engine.n_threads = resolved_threads;
    g_engine.n_gpu_layers = mparams.n_gpu_layers;

    LOGI("Model ready (n_ctx=%d, n_batch=%d, n_threads=%d)", resolved_ctx, resolved_batch, resolved_threads);
    return createMetadataObject(env, model, path);
}

JNIEXPORT jboolean JNICALL
Java_com_mcai_local_nativebridge_LlamaBridge_nativeReconfigureContext(
    JNIEnv *,
    jobject,
    jint nCtx,
    jint nBatch,
    jint nThreads
) {
    g_cancel_requested.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    if (g_engine.model == nullptr) {
        return JNI_FALSE;
    }

    freeContextLocked();

    int32_t resolved_threads = nThreads > 0 ? static_cast<int32_t>(nThreads) : detectPerformanceCores();
    int32_t resolved_ctx = std::max(512, static_cast<int32_t>(nCtx));
    int32_t resolved_batch = std::max(32, std::min(resolved_ctx, static_cast<int32_t>(nBatch)));

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(resolved_ctx);
    cparams.n_batch = static_cast<uint32_t>(resolved_batch);
    cparams.n_ubatch = static_cast<uint32_t>(std::min(resolved_batch, 512));
    cparams.n_threads = resolved_threads;
    cparams.n_threads_batch = resolved_threads;

    llama_context * ctx = llama_init_from_model(g_engine.model, cparams);
    if (ctx == nullptr) {
        return JNI_FALSE;
    }

    g_engine.ctx = ctx;
    g_engine.n_ctx = resolved_ctx;
    g_engine.n_batch = resolved_batch;
    g_engine.n_threads = resolved_threads;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_mcai_local_nativebridge_LlamaBridge_nativeUnloadModel(JNIEnv *, jobject) {
    g_cancel_requested.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    unloadModelLocked();
    LOGI("Model unloaded cleanly");
}

JNIEXPORT void JNICALL
Java_com_mcai_local_nativebridge_LlamaBridge_nativeStopGeneration(JNIEnv *, jobject) {
    g_cancel_requested.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_mcai_local_nativebridge_LlamaBridge_nativeGenerateChat(
    JNIEnv * env,
    jobject,
    jstring jSystemPrompt,
    jobjectArray jMessages,
    jint nPredict,
    jfloat temperature,
    jfloat topP,
    jint topK,
    jfloat repeatPenalty,
    jobject jCallback
) {
    if (jCallback == nullptr) return;

    jclass cbClass = env->GetObjectClass(jCallback);
    jmethodID onTokenMid = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
    jmethodID onTelemetryMid = env->GetMethodID(cbClass, "onTelemetry", "(DDDIIII)V");
    jmethodID onCompletedMid = env->GetMethodID(cbClass, "onCompleted", "(Ljava/lang/String;)V");
    jmethodID onErrorMid = env->GetMethodID(cbClass, "onError", "(Ljava/lang/String;)V");

    auto emitError = [&](const char * msg) {
        jstring jMsg = env->NewStringUTF(msg);
        env->CallVoidMethod(jCallback, onErrorMid, jMsg);
        env->DeleteLocalRef(jMsg);
    };

    auto emitCompleted = [&](const char * reason) {
        jstring jReason = env->NewStringUTF(reason);
        env->CallVoidMethod(jCallback, onCompletedMid, jReason);
        env->DeleteLocalRef(jReason);
    };

    // Extract Kotlin strings & chat history before acquiring inference lock
    std::string system_prompt;
    if (jSystemPrompt != nullptr) {
        const char * s = env->GetStringUTFChars(jSystemPrompt, nullptr);
        if (s != nullptr) {
            system_prompt.assign(s);
            env->ReleaseStringUTFChars(jSystemPrompt, s);
        }
    }

    std::vector<ChatEntry> history;
    if (jMessages != nullptr) {
        jsize len = env->GetArrayLength(jMessages);
        jclass msgClass = env->FindClass("com/mcai/local/nativebridge/NativeChatMessage");
        jfieldID roleFid = env->GetFieldID(msgClass, "role", "Ljava/lang/String;");
        jfieldID contentFid = env->GetFieldID(msgClass, "content", "Ljava/lang/String;");

        for (jsize i = 0; i < len; ++i) {
            jobject msgObj = env->GetObjectArrayElement(jMessages, i);
            if (msgObj == nullptr) continue;

            auto jRole = static_cast<jstring>(env->GetObjectField(msgObj, roleFid));
            auto jContent = static_cast<jstring>(env->GetObjectField(msgObj, contentFid));

            ChatEntry entry;
            if (jRole != nullptr) {
                const char * r = env->GetStringUTFChars(jRole, nullptr);
                if (r != nullptr) {
                    entry.role.assign(r);
                    env->ReleaseStringUTFChars(jRole, r);
                }
                env->DeleteLocalRef(jRole);
            }
            if (jContent != nullptr) {
                const char * c = env->GetStringUTFChars(jContent, nullptr);
                if (c != nullptr) {
                    entry.content.assign(c);
                    env->ReleaseStringUTFChars(jContent, c);
                }
                env->DeleteLocalRef(jContent);
            }

            env->DeleteLocalRef(msgObj);
            history.push_back(std::move(entry));
        }
        env->DeleteLocalRef(msgClass);
    }

    std::lock_guard<std::mutex> lock(g_engine_mutex);
    if (g_engine.model == nullptr || g_engine.ctx == nullptr || g_engine.vocab == nullptr) {
        emitError("No GGUF model is loaded.");
        env->DeleteLocalRef(cbClass);
        return;
    }

    g_cancel_requested.store(false, std::memory_order_release);
    g_is_generating.store(true, std::memory_order_release);

    // Format prompt and automatically trim oldest non-system turns if prompt nears n_ctx
    std::vector<llama_token> prompt_tokens;
    size_t trim_start = 0;
    const int32_t max_prompt_budget = std::max(256, g_engine.n_ctx - 128);

    while (true) {
        std::vector<ChatEntry> slice(history.begin() + static_cast<std::ptrdiff_t>(trim_start), history.end());
        std::string formatted = formatPromptWithTemplate(g_engine.model, system_prompt, slice);
        prompt_tokens = tokenizeText(g_engine.vocab, formatted, true);

        if (static_cast<int32_t>(prompt_tokens.size()) <= max_prompt_budget || trim_start + 1 >= history.size()) {
            break;
        }
        // Drop oldest user/assistant pair (or single message) to preserve system prompt & recent turns
        trim_start += (trim_start + 2 < history.size()) ? 2 : 1;
    }

    if (prompt_tokens.empty()) {
        g_is_generating.store(false, std::memory_order_release);
        emitError("Failed to tokenize prompt.");
        env->DeleteLocalRef(cbClass);
        return;
    }

    if (static_cast<int32_t>(prompt_tokens.size()) >= g_engine.n_ctx - 8) {
        g_is_generating.store(false, std::memory_order_release);
        emitError("Prompt exceeds configured n_ctx window. Increase n_ctx or shorten message.");
        env->DeleteLocalRef(cbClass);
        return;
    }

    // Reset KV/memory cache cleanly before evaluating the formatted turn sequence
    llama_memory_clear(llama_get_memory(g_engine.ctx), true);

    using clock = std::chrono::steady_clock;
    const auto t_start = clock::now();

    // Chunked prefill across n_batch
    const int32_t prompt_count = static_cast<int32_t>(prompt_tokens.size());
    for (int32_t offset = 0; offset < prompt_count; offset += g_engine.n_batch) {
        if (g_cancel_requested.load(std::memory_order_acquire)) {
            g_is_generating.store(false, std::memory_order_release);
            emitCompleted("cancelled");
            env->DeleteLocalRef(cbClass);
            return;
        }

        int32_t chunk = std::min(g_engine.n_batch, prompt_count - offset);
        llama_batch batch = llama_batch_get_one(prompt_tokens.data() + offset, chunk);
        if (llama_decode(g_engine.ctx, batch) != 0) {
            g_is_generating.store(false, std::memory_order_release);
            emitError("llama_decode failed during prompt evaluation.");
            env->DeleteLocalRef(cbClass);
            return;
        }
    }

    const auto t_prefill_end = clock::now();
    const double prefill_ms = std::chrono::duration<double, std::milli>(t_prefill_end - t_start).count();
    const double prompt_tok_per_sec = prefill_ms > 0.1 ? (prompt_count * 1000.0 / prefill_ms) : 0.0;

    // Build modular sampler chain
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(64, repeatPenalty, 0.0f, 0.0f));
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(std::max(1, static_cast<int32_t>(topK))));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(std::clamp(static_cast<float>(topP), 0.05f, 1.0f), 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    int32_t n_past = prompt_count;
    int32_t generated_tokens = 0;
    double ttft_ms = prefill_ms;
    auto t_gen_start = t_prefill_end;
    std::string utf8_buffer;
    std::string finish_reason = "eos";

    while (!g_cancel_requested.load(std::memory_order_acquire)) {
        if (nPredict >= 0 && generated_tokens >= nPredict) {
            finish_reason = "length";
            break;
        }
        if (n_past >= g_engine.n_ctx) {
            finish_reason = "context_limit";
            break;
        }

        llama_token new_token = llama_sampler_sample(smpl, g_engine.ctx, -1);
        if (llama_vocab_is_eog(g_engine.vocab, new_token)) {
            finish_reason = "eos";
            break;
        }

        if (generated_tokens == 0) {
            auto t_first = clock::now();
            ttft_ms = std::chrono::duration<double, std::milli>(t_first - t_start).count();
            t_gen_start = t_first;
        }

        char piece_buf[256];
        int32_t piece_len = llama_token_to_piece(
            g_engine.vocab,
            new_token,
            piece_buf,
            sizeof(piece_buf),
            0,
            true
        );

        if (piece_len > 0) {
            utf8_buffer.append(piece_buf, static_cast<size_t>(piece_len));
            std::string ready_utf8 = popCompleteUtf8(utf8_buffer);
            if (!ready_utf8.empty()) {
                jstring jPiece = env->NewStringUTF(ready_utf8.c_str());
                env->CallVoidMethod(jCallback, onTokenMid, jPiece);
                env->DeleteLocalRef(jPiece);
            }
        }

        ++generated_tokens;

        // Emit telemetry on first token and every 4 tokens thereafter
        if (generated_tokens == 1 || (generated_tokens % 4) == 0) {
            auto now = clock::now();
            double gen_ms = std::chrono::duration<double, std::milli>(now - t_gen_start).count();
            double tok_per_sec = (generated_tokens > 1 && gen_ms > 1.0)
                ? ((generated_tokens - 1) * 1000.0 / gen_ms)
                : 0.0;

            env->CallVoidMethod(
                jCallback,
                onTelemetryMid,
                static_cast<jdouble>(tok_per_sec),
                static_cast<jdouble>(ttft_ms),
                static_cast<jdouble>(prompt_tok_per_sec),
                static_cast<jint>(prompt_count),
                static_cast<jint>(generated_tokens),
                static_cast<jint>(n_past + 1),
                static_cast<jint>(g_engine.n_ctx)
            );
        }

        llama_batch next_batch = llama_batch_get_one(&new_token, 1);
        if (llama_decode(g_engine.ctx, next_batch) != 0) {
            finish_reason = "decode_error";
            break;
        }
        ++n_past;
    }

    if (g_cancel_requested.load(std::memory_order_acquire)) {
        finish_reason = "cancelled";
    }

    // Flush any trailing bytes safely
    if (!utf8_buffer.empty()) {
        jstring jTail = env->NewStringUTF(utf8_buffer.c_str());
        env->CallVoidMethod(jCallback, onTokenMid, jTail);
        env->DeleteLocalRef(jTail);
    }

    // Final exact telemetry snapshot
    auto t_end = clock::now();
    double total_gen_ms = std::chrono::duration<double, std::milli>(t_end - t_gen_start).count();
    double final_tok_per_sec = (generated_tokens > 1 && total_gen_ms > 1.0)
        ? ((generated_tokens - 1) * 1000.0 / total_gen_ms)
        : (generated_tokens == 1 ? 1000.0 / std::max(1.0, prefill_ms) : 0.0);

    env->CallVoidMethod(
        jCallback,
        onTelemetryMid,
        static_cast<jdouble>(final_tok_per_sec),
        static_cast<jdouble>(ttft_ms),
        static_cast<jdouble>(prompt_tok_per_sec),
        static_cast<jint>(prompt_count),
        static_cast<jint>(generated_tokens),
        static_cast<jint>(n_past),
        static_cast<jint>(g_engine.n_ctx)
    );

    llama_sampler_free(smpl);
    g_is_generating.store(false, std::memory_order_release);

    if (finish_reason == "decode_error") {
        emitError("llama_decode failed mid-generation.");
    } else {
        emitCompleted(finish_reason.c_str());
    }

    env->DeleteLocalRef(cbClass);
}

} // extern "C"
