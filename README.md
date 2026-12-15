# MC AI — Offline Android GGUF Runtime

MC AI is a zero-cloud, offline Android LLM workstation (`com.mcai.local`) built with **Jetpack Compose**, **Android NDK / CMake**, and **`llama.cpp`**. It loads local `.gguf` weights directly from device storage, streams tokens incrementally over JNI with atomic cancellation, supports custom system prompts and `n_predict = -1` continuous generation, and compiles automatically into an `arm64-v8a` APK via GitHub Actions.

---

## Project Layout

- `app/src/main/cpp/CMakeLists.txt` — Fetches `ggml-org/llama.cpp` cleanly via `FetchContent` (with optional `-DLLAMA_CPP_DIR`), disables OpenMP/server/tests bloat, and applies `-O3`, NEON, `fp16`, `dotprod`, and 16 KB ELF page-alignment flags.
- `app/src/main/cpp/jni_bridge.cpp` — Thread-safe JNI wrapper managing `llama_model`, `llama_context`, big-core CPU detection, `llama_chat_apply_template` (with ChatML fallback), chunked `n_batch` prefill, modular `llama_sampler` chains, UTF-8 safe token streaming, and lock-free `std::atomic<bool>` cancellation.
- `app/src/main/java/com/mcai/local/` — Kotlin Jetpack Compose UI, SAF `.gguf` importer with GGUF magic-header validation, DataStore settings persistence, and `InferenceForegroundService` with WakeLock + notification Stop control.
- `.github/workflows/build-apk.yml` — Automated CI pipeline building `arm64-v8a` Debug and Release APKs.

---

## Loading Uncensored / Abliterated GGUF Weights

1. Download any `.gguf` file (including abliterated, fine-tuned, or uncensored models such as Llama-3.1-8B-abliterated, Qwen2.5-7B-Instruct-abliterated, Gemma-2-9B, Mistral-7B, or Phi-3.5-mini) to your phone's `Downloads` folder via USB or browser.
2. Open **MC AI** → tap the **Memory (chip) icon** → **Import .gguf File** and pick the `.gguf` file.
   - MC AI validates the `GGUF` 4-byte magic header (`0x47 0x47 0x55 0x46`) and copies the model into app-private storage so `llama.cpp` can `mmap()` weights at full native I/O speed without Scoped Storage bottlenecks.
   - If a model omits an embedded `tokenizer.chat_template`, `jni_bridge.cpp` automatically falls back to standard ChatML (`<|im_start|>role ... <|im_end|>`).
3. Tap the **Psychology icon** to set an unrestricted custom system prompt, and tap **Tune** to enable **Unlimited Generation (`n_predict = -1`)** or adjust `n_ctx`, `n_threads`, and sampling parameters.

---

## Matching Parameter & Quantization Size to Phone RAM (Avoiding OOM Kills)

Android's Low Memory Killer Daemon (`lmkd`) terminates apps that exceed available physical memory. Always budget **Model File Size + KV Cache (`n_ctx`) + ~1.2 GB OS/App Overhead** below your phone's total RAM:

| Device Total RAM | Safe Available Budget | Recommended Model Size & Quantization | Recommended `n_ctx` |
| :--- | :--- | :--- | :--- |
| **4 GB** | ~1.5 – 1.8 GB | 1B–1.5B (`Q4_K_M` or `Q5_K_M`, ~0.8–1.2 GB) | `2048` |
| **6 GB** | ~2.5 – 3.0 GB | 3B (`Q4_K_M` ~2.0 GB) or 1.5B (`Q8_0`) | `2048 – 4096` |
| **8 GB** | ~4.2 – 4.8 GB | 3B–4B (`Q5_K_M`) or 7B–8B (`IQ3_M` / `Q3_K_M` ~3.4 GB) | `2048 – 4096` |
| **12 GB** | ~7.0 – 8.0 GB | 7B–8B (`Q4_K_M` ~4.7–5.0 GB) or 9B (`IQ4_XS`) | `4096 – 8192` |
| **16 GB+** | ~10.5+ GB | 8B (`Q6_K` / `Q8_0`) or 12B–14B (`Q4_K_M` ~7.5–9.0 GB) | `4096 – 8192` |

### Tips to Prevent OOM Crashes
- **Prefer `Q4_K_M` or `IQ4_XS`**: `Q4_K_M` offers the strongest perplexity-to-RAM ratio on mobile `arm64-v8a`. Avoid `F16` weights on phones.
- **Lower `n_ctx` before shrinking the model**: A 4096–8192 context window on an 8B model can add 500 MB–1.5 GB of KV cache RAM. Dropping `n_ctx` to `2048` frees substantial memory immediately.
- **Keep `n_threads` on Performance Cores**: Leaving `n_threads = 0` (Auto) lets `jni_bridge.cpp` read `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq` and schedule work exclusively on big/prime cores, avoiding slow efficiency-core thread synchronization stalls.

---

## Troubleshooting NDK, CMake & GitHub Actions Builds

1. **`SIGILL` (Illegal Instruction) on Older ARMv8.0 Devices**:
   - `CMakeLists.txt` defaults to `-march=armv8.2-a+fp16+dotprod` (supported on Snapdragon 855+ / Tensor / Dimensity 1000+). If targeting older 2017–2018 ARMv8.0 SoCs (Snapdragon 835/845), remove `+fp16+dotprod` from `MCAI_MARCH` in `CMakeLists.txt` (ggml still dispatches safe NEON kernels).
   - Only pass `-DMCAI_ENABLE_I8MM=ON` for ARMv8.6+ devices (Snapdragon 8 Gen 2/3/Elite, Dimensity 9200+).
2. **CMake `FetchContent` Network Failures in Air-Gapped Environments**:
   - Clone `https://github.com/ggml-org/llama.cpp` locally and pass `-DLLAMA_CPP_DIR=/absolute/path/to/llama.cpp` in `app/build.gradle.kts` `externalNativeBuild.cmake.arguments`.
3. **Unsigned vs. Signed Release APKs in GitHub Actions**:
   - Without secrets configured, `.github/workflows/build-apk.yml` outputs `app-debug.apk` (installable directly via `adb install` or Android file manager) and `app-release-unsigned.apk`.
   - To produce a Play-ready or side-loadable signed release APK automatically in CI, add repository secrets: `ANDROID_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`.
4. **Slow First CI Build**:
   - The first GitHub Actions run compiles `ggml` + `llama.cpp` C++ sources from scratch (~4–7 minutes). Subsequent runs restore `app/.cxx` and Gradle caches via `actions/cache@v4` and `gradle/actions/setup-gradle@v4`.
