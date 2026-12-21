#include <android/log.h>
#include <jni.h>
#include <atomic>
#include <algorithm>
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include "llama.h"

#define TAG "DarazaLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {
std::mutex g_mutex;
llama_model * g_model = nullptr;
llama_context * g_context = nullptr;
std::atomic_bool g_cancel{false};

bool abort_callback(void *) { return g_cancel.load(std::memory_order_relaxed); }

bool decode_tokens(const std::vector<llama_token> & tokens, int32_t start) {
    constexpr int32_t batch_size = 256;
    for (int32_t offset = 0; offset < static_cast<int32_t>(tokens.size()); offset += batch_size) {
        const int32_t count = std::min(batch_size, static_cast<int32_t>(tokens.size()) - offset);
        llama_batch batch = llama_batch_init(count, 0, 1);
        batch.n_tokens = count;
        for (int32_t i = 0; i < count; ++i) {
            const int32_t index = offset + i;
            batch.token[i] = tokens[index];
            batch.pos[i] = start + index;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = (index == static_cast<int32_t>(tokens.size()) - 1) ? 1 : 0;
        }
        const int result = llama_decode(g_context, batch);
        llama_batch_free(batch);
        if (result != 0) {
            LOGE("decode_tokens failed at offset=%d count=%d result=%d", offset, count, result);
            return false;
        }
        if (g_cancel.load(std::memory_order_relaxed)) return false;
    }
    return true;
}

std::string format_chat_prompt(const char * system_raw, const char * user_raw) {
    const std::string sys = system_raw ? system_raw : "";
    const std::string usr = user_raw ? user_raw : "";
    const char * tmpl = g_model ? llama_model_chat_template(g_model, nullptr) : nullptr;
    if (tmpl && tmpl[0] != '\0') {
        // Gemma-family templates (<start_of_turn>) omit or reject separate system roles; fold instructions into the user turn.
        const bool fold_into_user = std::strstr(tmpl, "<start_of_turn>") != nullptr;
        const std::string primary_user = (!sys.empty() && fold_into_user) ? (sys + "\n\n" + usr) : usr;
        std::vector<llama_chat_message> msgs;
        if (!sys.empty() && !fold_into_user) msgs.push_back({"system", sys.c_str()});
        msgs.push_back({"user", primary_user.c_str()});
        std::vector<char> buf(std::max<size_t>(4096, (sys.size() + usr.size()) * 2 + 256));
        int32_t written = llama_chat_apply_template(
            tmpl, msgs.data(), msgs.size(), true, buf.data(), static_cast<int32_t>(buf.size()));
        if (written < 0 && !sys.empty() && !fold_into_user) {
            const std::string combined = sys + "\n\n" + usr;
            std::vector<llama_chat_message> user_only = {{"user", combined.c_str()}};
            written = llama_chat_apply_template(
                tmpl, user_only.data(), user_only.size(), true, buf.data(), static_cast<int32_t>(buf.size()));
            if (written > static_cast<int32_t>(buf.size())) {
                buf.resize(static_cast<size_t>(written) + 1);
                written = llama_chat_apply_template(
                    tmpl, user_only.data(), user_only.size(), true, buf.data(), static_cast<int32_t>(buf.size()));
            }
        } else if (written > static_cast<int32_t>(buf.size())) {
            buf.resize(static_cast<size_t>(written) + 1);
            written = llama_chat_apply_template(
                tmpl, msgs.data(), msgs.size(), true, buf.data(), static_cast<int32_t>(buf.size()));
        }
        if (written > 0) return std::string(buf.data(), static_cast<size_t>(written));
    }
    if (sys.empty()) return "User: " + usr + "\nAssistant:";
    return sys + "\n\nUser: " + usr + "\nAssistant:";
}

std::string sanitize_utf8(const std::string & input) {
    std::string out;
    out.reserve(input.size());
    size_t i = 0;
    while (i < input.size()) {
        const unsigned char c = static_cast<unsigned char>(input[i]);
        size_t len = 1;
        if ((c & 0x80) == 0) len = 1;
        else if ((c & 0xE0) == 0xC0) len = 2;
        else if ((c & 0xF0) == 0xE0) len = 3;
        else if ((c & 0xF8) == 0xF0) len = 4;
        else { ++i; continue; }
        if (i + len > input.size()) break;
        bool valid = true;
        for (size_t j = 1; j < len; ++j) {
            if ((static_cast<unsigned char>(input[i + j]) & 0xC0) != 0x80) { valid = false; break; }
        }
        if (valid) { out.append(input, i, len); i += len; }
        else { ++i; }
    }
    return out;
}

std::vector<llama_token> tokenize(const std::string & text) {
    const auto * vocab = llama_model_get_vocab(g_model);
    const bool add_bos = llama_vocab_get_add_bos(vocab);
    int32_t capacity = std::max<int32_t>(128, static_cast<int32_t>(text.size() * 2 + 16));
    std::vector<llama_token> result(capacity);
    int32_t count = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), result.data(), capacity, add_bos, true);
    if (count < 0) {
        result.resize(-count);
        count = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), result.data(), -count, add_bos, true);
    }
    if (count < 0) return {};
    result.resize(count);
    return result;
}

std::string token_piece(llama_token token) {
    const auto * vocab = llama_model_get_vocab(g_model);
    char buffer[512];
    const int32_t count = llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, false);
    return count > 0 ? std::string(buffer, count) : std::string();
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_daraza_app_ai_local_NativeLlama_nativeAvailable(JNIEnv *, jobject) { return JNI_TRUE; }

extern "C" JNIEXPORT void JNICALL
Java_com_daraza_app_ai_local_NativeLlama_nativeInit(JNIEnv *, jobject) {
    std::lock_guard lock(g_mutex);
    llama_log_set([](enum ggml_log_level level, const char * text, void *) {
        if (level == GGML_LOG_LEVEL_ERROR) LOGE("%s", text);
    }, nullptr);
    llama_backend_init();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_daraza_app_ai_local_NativeLlama_nativeLoad(JNIEnv * env, jobject, jstring path, jint contextSize, jint threads) {
    std::lock_guard lock(g_mutex);
    if (g_context) {
        llama_free(g_context);
        g_context = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    const char * raw = env->GetStringUTFChars(path, nullptr);
    llama_model_params model_params = llama_model_default_params();
    g_model = llama_model_load_from_file(raw, model_params);
    env->ReleaseStringUTFChars(path, raw);
    if (!g_model) return 1;

    llama_context_params params = llama_context_default_params();
    params.n_ctx = std::clamp(contextSize, 512, 2048);
    params.n_batch = 256;
    params.n_ubatch = 256;
    params.n_threads = std::clamp(threads, 1, 8);
    params.n_threads_batch = params.n_threads;
    params.abort_callback = abort_callback;
    g_context = llama_init_from_model(g_model, params);
    if (!g_context) {
        llama_model_free(g_model);
        g_model = nullptr;
        return 3;
    }
    g_cancel.store(false);
    return 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_daraza_app_ai_local_NativeLlama_nativeGenerate(JNIEnv * env, jobject, jstring systemPrompt, jstring userPrompt, jint maxTokens) {
    std::lock_guard lock(g_mutex);
    if (!g_model || !g_context) {
        LOGE("nativeGenerate: model or context is null");
        return nullptr;
    }
    g_cancel.store(false);
    const char * system_raw = env->GetStringUTFChars(systemPrompt, nullptr);
    const char * user_raw = env->GetStringUTFChars(userPrompt, nullptr);
    const std::string prompt = format_chat_prompt(system_raw, user_raw);
    env->ReleaseStringUTFChars(systemPrompt, system_raw);
    env->ReleaseStringUTFChars(userPrompt, user_raw);

    llama_memory_clear(llama_get_memory(g_context), true);
    auto tokens = tokenize(prompt);
    const int32_t max_context = static_cast<int32_t>(llama_n_ctx(g_context));
    if (tokens.empty()) {
        LOGE("nativeGenerate: tokenize returned 0 tokens");
        return nullptr;
    }
    if (static_cast<int32_t>(tokens.size()) >= max_context - 8) {
        LOGE("nativeGenerate: prompt length %zu exceeds max_context %d", tokens.size(), max_context);
        return nullptr;
    }
    const auto t_start = std::chrono::steady_clock::now();
    if (!decode_tokens(tokens, 0)) return nullptr;
    const auto t_prompt = std::chrono::steady_clock::now();

    auto * sampler = llama_sampler_init_greedy();
    if (!sampler) {
        LOGE("nativeGenerate: llama_sampler_init_greedy returned null");
        return nullptr;
    }
    const auto * vocab = llama_model_get_vocab(g_model);
    std::string output;
    const int32_t available = max_context - static_cast<int32_t>(tokens.size()) - 1;
    const int32_t limit = std::min(std::clamp(static_cast<int32_t>(maxTokens), 1, 512), std::max<int32_t>(1, available));
    int32_t generated = 0;
    for (int32_t i = 0; i < limit && !g_cancel.load(std::memory_order_relaxed); ++i) {
        const llama_token token = llama_sampler_sample(sampler, g_context, -1);
        llama_sampler_accept(sampler, token);
        if (llama_vocab_is_eog(vocab, token)) break;
        output += token_piece(token);
        ++generated;
        if (i + 1 >= limit) break;
        llama_batch batch = llama_batch_init(1, 0, 1);
        batch.n_tokens = 1;
        batch.token[0] = token;
        batch.pos[0] = static_cast<int32_t>(tokens.size()) + i;
        batch.n_seq_id[0] = 1;
        batch.seq_id[0][0] = 0;
        batch.logits[0] = 1;
        const int result = llama_decode(g_context, batch);
        llama_batch_free(batch);
        if (result != 0) {
            LOGE("nativeGenerate: llama_decode failed at step %d result=%d", i, result);
            break;
        }
    }
    llama_sampler_free(sampler);
    const auto t_end = std::chrono::steady_clock::now();
    const auto prompt_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_prompt - t_start).count();
    const auto gen_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_end - t_prompt).count();
    LOGW("nativeGenerate: prompt=%zu tok in %lld ms, generated=%d tok in %lld ms, out_bytes=%zu",
        tokens.size(), static_cast<long long>(prompt_ms), generated, static_cast<long long>(gen_ms), output.size());
    if (g_cancel.load(std::memory_order_relaxed)) return nullptr;
    const std::string safe_output = sanitize_utf8(output);
    return env->NewStringUTF(safe_output.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_daraza_app_ai_local_NativeLlama_nativeCancel(JNIEnv *, jobject) { g_cancel.store(true); }

extern "C" JNIEXPORT void JNICALL
Java_com_daraza_app_ai_local_NativeLlama_nativeUnload(JNIEnv *, jobject) {
    std::lock_guard lock(g_mutex);
    g_cancel.store(true);
    if (g_context) llama_free(g_context);
    if (g_model) llama_model_free(g_model);
    g_context = nullptr;
    g_model = nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_daraza_app_ai_local_NativeLlama_nativeShutdown(JNIEnv *, jobject) {
    std::lock_guard lock(g_mutex);
    if (g_context) llama_free(g_context);
    if (g_model) llama_model_free(g_model);
    g_context = nullptr;
    g_model = nullptr;
    llama_backend_free();
}
