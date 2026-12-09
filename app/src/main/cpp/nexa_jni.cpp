#include <jni.h>
#include <string>
#include <algorithm>
#include <vector>
#include <mutex>
#include "llama.h"

static std::mutex g_mutex;
static llama_model * g_model = nullptr;
static bool g_loaded = false;

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexa_app_MainActivity_nativeLoadModel(JNIEnv *env, jclass, jstring path) {
    const char * raw = env->GetStringUTFChars(path, nullptr);
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    llama_backend_init();
    llama_model_params params = llama_model_default_params();
    params.use_mmap = true;
    g_model = llama_model_load_from_file(raw, params);
    env->ReleaseStringUTFChars(path, raw);
    g_loaded = (g_model != nullptr);
    return g_loaded ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexa_app_MainActivity_nativeGenerate(JNIEnv *env, jclass, jstring input, jint max_tokens) {
    const char * raw = env->GetStringUTFChars(input, nullptr);
    std::string prompt(raw);
    env->ReleaseStringUTFChars(input, raw);
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model) return env->NewStringUTF("El modelo local no está cargado.");
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = 2048;
    cp.n_batch = 2048;
    cp.n_threads = 4;
    cp.n_threads_batch = 4;
    llama_context * ctx = llama_init_from_model(g_model, cp);
    if (!ctx) return env->NewStringUTF("No se pudo iniciar el contexto de inferencia.");
    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    std::vector<llama_token> tokens(4096);
    int n = llama_tokenize(vocab, prompt.c_str(), (int32_t)prompt.size(),
                           tokens.data(), (int32_t)tokens.size(), true, true);
    if (n < 0) {
        tokens.resize((size_t)(-n));
        n = llama_tokenize(vocab, prompt.c_str(), (int32_t)prompt.size(),
                           tokens.data(), (int32_t)tokens.size(), true, true);
    }
    if (n <= 0) { llama_free(ctx); return env->NewStringUTF("No se pudo procesar el mensaje."); }
    if (n > 1700) { tokens.erase(tokens.begin(), tokens.begin() + (n - 1700)); n = 1700; }
    tokens.resize((size_t)n);
    llama_batch batch = llama_batch_get_one(tokens.data(), (int32_t)tokens.size());
    if (llama_decode(ctx, batch) != 0) {
        llama_free(ctx);
        return env->NewStringUTF("No se pudo evaluar el contexto.");
    }
    llama_sampler * sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    std::string output;
    char piece[1024];
    const int limit = std::max(1, std::min((int)max_tokens, 512));
    for (int i = 0; i < limit; ++i) {
        llama_token token = llama_sampler_sample(sampler, ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        int len = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, true);
        if (len > 0) output.append(piece, (size_t)len);
        if (output.find("<|im_end|>") != std::string::npos ||
            output.find("<|endoftext|>") != std::string::npos) break;
        batch = llama_batch_get_one(&token, 1);
        if (llama_decode(ctx, batch) != 0) break;
    }
    llama_sampler_free(sampler);
    llama_free(ctx);
    const std::string end1 = "<|im_end|>";
    const std::string end2 = "<|endoftext|>";
    size_t pos = output.find(end1); if (pos != std::string::npos) output.resize(pos);
    pos = output.find(end2); if (pos != std::string::npos) output.resize(pos);
    return env->NewStringUTF(output.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexa_app_MainActivity_nativeRelease(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_loaded = false;
}
