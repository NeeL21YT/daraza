# Daraza Local AI model downloads

Daraza does not package Gemma, Qwen, GGUF, tokenizer, or voice-model files in the APK. The core app remains usable without local AI and without an internet connection.

Settings now exposes three optional model tiers:

| Tier | Profile | Repository | Target |
|---|---|---|---|
| Lightweight | Gemma 3 270M IT GGUF | `unsloth/gemma-3-270m-it-GGUF` | 3GB+ RAM target |
| Balanced | Qwen3 0.6B GGUF | `Qwen/Qwen3-0.6B-GGUF` | 4GB+ RAM target |
| Advanced | Qwen3 1.7B GGUF | `Qwen/Qwen3-1.7B-GGUF` | 6GB+ RAM target |

The downloader queries the repository file list at download time, selects a published GGUF artifact preferring `Q4_K_M`, and stores it under the app-private `filesDir/local-models` directory. It uses a `.part` file for interrupted downloads, resumes with HTTP Range when supported, reports progress, deletes failed partial files, and verifies the repository's SHA-256 metadata when available. Users can retry, cancel, or delete installed files.

The APK contains only catalog metadata, downloader code, and the llama.cpp native runtime. It does not contain model bytes. Downloading requires internet access; later inference is local-only. The runtime is initialized lazily, loads only one selected app-private GGUF at a time, and unloads it before another model is loaded. Gemini BYOK and Sarvam integrations remain separate and unchanged.

## Native runtime

llama.cpp is pinned as the `third_party/llama.cpp` Git submodule and compiled through Android externalNativeBuild. The Android build uses NDK `29.0.13113456`, CMake `3.31.6`, `GGML_NATIVE=OFF`, `GGML_OPENMP=OFF`, `GGML_LLAMAFILE=OFF`, and `LLAMA_OPENSSL=OFF`. Daraza currently packages native code for `arm64-v8a` and `x86_64`; no GGUF, safetensors, ONNX, or tokenizer model files are packaged.

The Kotlin `LocalInferenceEngine` checks ABI and low-RAM status, keeps the runtime optional, uses a bounded 1,536-token context and at most four CPU threads, caps a generation request at 512 tokens, and exposes cancellation and explicit unload. Native load failures and missing/corrupt paths are reported as state errors. The runtime returns text only; it does not calculate interest, query or write Room, call repositories, or execute financial mutations. Any assistant integration must continue to pass output through the existing intent validator and explicit confirmation workflow.

Users should review each model card and its applicable license/terms before downloading. Qwen's official GGUF repositories identify Apache-2.0 licensing. Gemma artifacts retain Google's Gemma terms and attribution requirements; the app does not relicense or redistribute those model files.

## Remaining local-AI work

Future work can add streamed token callbacks, model-specific chat-template formatting, benchmark telemetry, and UI controls for selecting/loading a downloaded profile. No model should be loaded at application startup, and no local model may write directly to Room or perform financial calculations.
