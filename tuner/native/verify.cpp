#include "llama.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstdint>
#include <iostream>
#include <iomanip>
#include <memory>
#include <string>
#include <vector>

static bool read_u32(uint32_t &value) {
    unsigned char bytes[4];
    if (!std::cin.read(reinterpret_cast<char *>(bytes), sizeof(bytes))) return false;
    value = uint32_t(bytes[0]) | uint32_t(bytes[1]) << 8 | uint32_t(bytes[2]) << 16 | uint32_t(bytes[3]) << 24;
    return true;
}

static int tokenize(const char *path) {
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    params.vocab_only = true;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(path, params), llama_model_free);
    if (!model) return EXIT_FAILURE;
    auto *vocabulary = llama_model_get_vocab(model.get());
    uint32_t length;
    while (read_u32(length)) {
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

// Each record has a token count, a first target index, and the token IDs.
// Report negative log probability per target token without exposing any text.
static int score(llama_context *context, int vocab_size) {
    uint32_t length;
    while (read_u32(length)) {
        uint32_t target;
        if (!read_u32(target) || target == 0 || target >= length || length > 256) return EXIT_FAILURE;
        std::vector<llama_token> tokens(length);
        for (auto &token : tokens) {
            uint32_t id;
            if (!read_u32(id) || id >= uint32_t(vocab_size)) return EXIT_FAILURE;
            token = static_cast<llama_token>(id);
        }
        std::vector<int8_t> outputs(length - 1, 0);
        std::fill(outputs.begin() + target - 1, outputs.end(), 1);
        llama_memory_clear(llama_get_memory(context), true);
        auto batch = llama_batch_get_one(tokens.data(), length - 1);
        batch.logits = outputs.data();
        if (llama_decode(context, batch) != 0) return EXIT_FAILURE;

        double loss = 0;
        for (uint32_t i = target; i < length; ++i) {
            const float *logits = llama_get_logits_ith(context, i - 1);
            if (!logits) return EXIT_FAILURE;
            const double maximum = *std::max_element(logits, logits + vocab_size);
            double sum = 0;
            for (int term = 0; term < vocab_size; ++term) sum += std::exp(logits[term] - maximum);
            loss += maximum + std::log(sum) - logits[tokens[i]];
        }
        if (!std::isfinite(loss)) return EXIT_FAILURE;
        std::cout << std::setprecision(12) << loss / (length - target) << '\n';
    }
    return std::cin.eof() && !std::cin.gcount() ? EXIT_SUCCESS : EXIT_FAILURE;
}

int main(int argc, char **argv) {
    const bool scoring = argc == 4 && std::string(argv[1]) == "--score";
    if (argc != 3 && !scoring) return EXIT_FAILURE;
    llama_backend_init();
    if (std::string(argv[1]) == "--tokenize") return tokenize(argv[2]);
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(argv[scoring ? 2 : 1], params), llama_model_free);
    if (!model) return EXIT_FAILURE;
    auto *adapter = llama_adapter_lora_init(model.get(), argv[scoring ? 3 : 2]);
    if (!adapter) return EXIT_FAILURE;
    auto context_params = llama_context_default_params();
    context_params.n_ctx = 512;
    context_params.n_threads = 2;
    context_params.n_threads_batch = 2;
    std::unique_ptr<llama_context, decltype(&llama_free)> context(
        llama_init_from_model(model.get(), context_params), llama_free);
    float scale = 1.f;
    if (!context || llama_set_adapters_lora(context.get(), &adapter, 1, &scale) != 0) return EXIT_FAILURE;
    if (scoring) return score(context.get(), llama_vocab_n_tokens(llama_model_get_vocab(model.get())));
    auto token = llama_vocab_bos(llama_model_get_vocab(model.get()));
    if (llama_decode(context.get(), llama_batch_get_one(&token, 1)) != 0) return EXIT_FAILURE;
    const float *logits = llama_get_logits_ith(context.get(), -1);
    return logits && std::isfinite(logits[0]) ? EXIT_SUCCESS : EXIT_FAILURE;
}
