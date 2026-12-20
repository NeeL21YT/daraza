# llama.cpp Android integration research

Sources:
- https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md
- https://github.com/ggml-org/llama.cpp/tree/master/examples/llama.android

Official Android guidance says to build with Android NDK/CMake using `GGML_NATIVE=OFF`, `GGML_OPENMP=OFF`, `GGML_LLAMAFILE=OFF`, and `LLAMA_OPENSSL=OFF` for portable Android cross-compilation. The upstream Android binding currently uses an Android library module with CMake, `ndkVersion = 29.0.13113456`, ABIs `arm64-v8a` and `x86_64`, and links the `llama` and `llama-common` targets.

The upstream maintained binding exposes a Kotlin `InferenceEngine` with model load/unload, system prompt, streaming user-prompt generation, benchmark, state flow, and cleanup. Its JNI bridge calls `llama_model_load_from_file`, creates a context, tokenizes/decodes prompts, samples tokens, and frees the model/context. The binding loads CPU backend variants from the native library directory and runs inference off the UI thread through Kotlin coroutines.

Current Daraza has no NDK/CMake/native module installed. It already has a downloadable GGUF manager at `app/src/main/java/com/daraza/app/ai/local/LocalModelManager.kt`, storing models in app-private `filesDir/local-models`. No model files are bundled in the APK.
