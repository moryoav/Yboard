#include "llama.h"
#include <cmath>
#include <cstdlib>
#include <cstdint>
#include <iostream>
#include <memory>
#include <string>
#include <vector>

static int tokenize(const char *path) {
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    params.vocab_only = true;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(path, params), llama_model_free);
    if (!model) return EXIT_FAILURE;
    auto *vocabulary = llama_model_get_vocab(model.get());
    unsigned char length_bytes[4];
    while (std::cin.read(reinterpret_cast<char *>(length_bytes), 4)) {
        auto length = uint32_t(length_bytes[0]) | uint32_t(length_bytes[1]) << 8 |
                      uint32_t(length_bytes[2]) << 16 | uint32_t(length_bytes[3]) << 24;
        if (!length || length > 1024 * 1024) return EXIT_FAILURE;
        std::string message(length, '\0');
        if (!std::cin.read(message.data(), length)) return EXIT_FAILURE;
        int count = llama_tokenize(vocabulary, message.data(), length, nullptr, 0, true, false);
        if (count >= 0) return EXIT_FAILURE;
        std::vector<llama_token> tokens(-count);
        count = llama_tokenize(vocabulary, message.data(), length, tokens.data(), tokens.size(), true, false);
        if (count <= 0) return EXIT_FAILURE;
        for (int i = 0; i < count; ++i) {
            if (i) std::cout << ' ';
            std::cout << tokens[i];
        }
        std::cout << '\n';
    }
    return std::cin.eof() && !std::cin.gcount() ? EXIT_SUCCESS : EXIT_FAILURE;
}

int main(int argc, char **argv) {
    if (argc != 3) return EXIT_FAILURE;
    llama_backend_init();
    if (std::string(argv[1]) == "--tokenize") return tokenize(argv[2]);
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(argv[1], params), llama_model_free);
    if (!model) return EXIT_FAILURE;
    auto *adapter = llama_adapter_lora_init(model.get(), argv[2]);
    if (!adapter) return EXIT_FAILURE;
    auto context_params = llama_context_default_params();
    context_params.n_ctx = 512;
    context_params.n_threads = 2;
    context_params.n_threads_batch = 2;
    std::unique_ptr<llama_context, decltype(&llama_free)> context(
        llama_init_from_model(model.get(), context_params), llama_free);
    float scale = 1.f;
    if (!context || llama_set_adapters_lora(context.get(), &adapter, 1, &scale) != 0) return EXIT_FAILURE;
    auto token = llama_vocab_bos(llama_model_get_vocab(model.get()));
    if (llama_decode(context.get(), llama_batch_get_one(&token, 1)) != 0) return EXIT_FAILURE;
    const float *logits = llama_get_logits_ith(context.get(), -1);
    return logits && std::isfinite(logits[0]) ? EXIT_SUCCESS : EXIT_FAILURE;
}
