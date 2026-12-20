#include <android/log.h>
#include <jni.h>
#include <atomic>
#include <algorithm>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include "llama.h"

#define TAG "DarazaLlama"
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
        for (int32_t i = 0; i < count; ++i) {
            const int32_t index = offset + i;
            batch.token[i] = tokens[index];
            batch.pos[i] = start + index;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = (index == static_cast<int32_t>(tokens.size()) - 1);
        }
        const int result = llama_decode(g_context, batch);
        llama_batch_free(batch);
        if (result != 0) return false;
        if (g_cancel.load(std::memory_order_relaxed)) return false;
    }
    return true;
}

std::vector<llama_token> tokenize(const std::string & text, bool add_bos) {
    const auto * vocab = llama_model_get_vocab(g_model);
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
    if (g_model || g_context) return 2;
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
    if (!g_model || !g_context) return nullptr;
    g_cancel.store(false);
    const char * system_raw = env->GetStringUTFChars(systemPrompt, nullptr);
    const char * user_raw = env->GetStringUTFChars(userPrompt, nullptr);
    std::string prompt = std::string(system_raw) + "\n\nUser: " + user_raw + "\nAssistant:";
    env->ReleaseStringUTFChars(systemPrompt, system_raw);
    env->ReleaseStringUTFChars(userPrompt, user_raw);

    llama_memory_clear(llama_get_memory(g_context), true);
    auto tokens = tokenize(prompt, true);
    const int32_t max_context = static_cast<int32_t>(llama_n_ctx(g_context));
    if (tokens.empty() || static_cast<int32_t>(tokens.size()) >= max_context - 8) return nullptr;
    if (!decode_tokens(tokens, 0)) return nullptr;

    auto * sampler = llama_sampler_init_greedy();
    if (!sampler) return nullptr;
    const auto * vocab = llama_model_get_vocab(g_model);
    std::string output;
    const int32_t limit = std::clamp(static_cast<int32_t>(maxTokens), 1, 512);
    for (int32_t i = 0; i < limit && !g_cancel.load(); ++i) {
        const llama_token token = llama_sampler_sample(sampler, g_context, -1);
        llama_sampler_accept(sampler, token);
        if (llama_vocab_is_eog(vocab, token)) break;
        output += token_piece(token);
        llama_batch batch = llama_batch_init(1, 0, 1);
        batch.token[0] = token;
        batch.pos[0] = static_cast<int32_t>(tokens.size()) + i;
        batch.n_seq_id[0] = 1;
        batch.seq_id[0][0] = 0;
        batch.logits[0] = 1;
        const int result = llama_decode(g_context, batch);
        llama_batch_free(batch);
        if (result != 0) break;
    }
    llama_sampler_free(sampler);
    return env->NewStringUTF(output.c_str());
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
