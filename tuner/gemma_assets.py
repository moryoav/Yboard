"""Training weights reconstructed from the exact quantized base used by Yboard."""

import hashlib
from pathlib import Path
import shutil
import sys
from urllib.request import urlopen


BASE_SHA256 = "0c4a546e737759fd7c60f4c34704f12cc3273222ba44a5bc3d6ba9d6053a9f9f"
BASE_FILE = "gemma-3-270m-qat-Q4_0.gguf"
BASE_URL = ("https://huggingface.co/ggml-org/gemma-3-270m-qat-GGUF/resolve/"
            "455826a6464d1f352ff560df17f6f9eeec230082/" + BASE_FILE)
CONFIG_URL = "https://huggingface.co/unsloth/gemma-3-270m/resolve/edcf1fe394ee1168e7c5538afd104cfb1f7947e6/config.json"
ASSET_NAMES = (BASE_FILE, "config.json")
PREFIX = "Text message: "

LAYER_NAMES = {
    "attn_q": "self_attn.q_proj",
    "attn_k": "self_attn.k_proj",
    "attn_v": "self_attn.v_proj",
    "attn_output": "self_attn.o_proj",
    "attn_q_norm": "self_attn.q_norm",
    "attn_k_norm": "self_attn.k_norm",
    "attn_norm": "input_layernorm",
    "post_attention_norm": "post_attention_layernorm",
    "ffn_norm": "pre_feedforward_layernorm",
    "post_ffw_norm": "post_feedforward_layernorm",
    "ffn_gate": "mlp.gate_proj",
    "ffn_up": "mlp.up_proj",
    "ffn_down": "mlp.down_proj",
}


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for piece in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(piece)
    return digest.hexdigest()


def fetch(url, target, expected=None):
    if target.is_file() and (expected is None or sha256_file(target) == expected):
        return
    part = target.with_suffix(target.suffix + ".part")
    try:
        with urlopen(url, timeout=90) as response, part.open("wb") as output:
            shutil.copyfileobj(response, output, length=1024 * 1024)
        if expected and sha256_file(part) != expected:
            raise RuntimeError("The Gemma base file failed verification")
        part.replace(target)
    finally:
        part.unlink(missing_ok=True)


def prepare(directory):
    directory.mkdir(parents=True, exist_ok=True)
    fetch(BASE_URL, directory / BASE_FILE, BASE_SHA256)
    fetch(CONFIG_URL, directory / "config.json")
    print("Verified Gemma base and model configuration are ready.", flush=True)


def parameter_name(name):
    if name == "token_embd.weight":
        return "model.embed_tokens.weight"
    if name == "output_norm.weight":
        return "model.norm.weight"
    _, layer, tensor, suffix = name.split(".")
    return f"model.layers.{layer}.{LAYER_NAMES[tensor]}.{suffix}"


def load(directory):
    import gguf
    import torch
    from transformers import Gemma3ForCausalLM, Gemma3TextConfig

    base = directory / BASE_FILE
    if sha256_file(base) != BASE_SHA256:
        raise RuntimeError("The Gemma base does not match Yboard's verified model")
    reader = gguf.GGUFReader(base)
    config = Gemma3TextConfig.from_pretrained(directory)
    config.use_cache = False
    if len(reader.fields["tokenizer.ggml.tokens"].data) != config.vocab_size:
        raise RuntimeError("The model configuration does not match Yboard's Gemma vocabulary")

    model = Gemma3ForCausalLM(config)
    parameters = dict(model.named_parameters())
    with torch.no_grad():
        for tensor in reader.tensors:
            name = parameter_name(tensor.name)
            parameter = parameters.pop(name)
            if tuple(parameter.shape) != tuple(int(size) for size in reversed(tensor.shape)):
                raise RuntimeError("A Gemma training tensor has an unexpected shape")
            if parameter.ndim == 1:
                # GGUF stores Gemma RMSNorm scales after adding one.
                parameter.copy_(torch.from_numpy(gguf.dequantize(tensor.data, tensor.tensor_type) - 1))
            else:
                for start in range(0, parameter.shape[0], 2048):
                    values = gguf.dequantize(tensor.data[start:start + 2048], tensor.tensor_type)
                    parameter[start:start + len(values)].copy_(torch.from_numpy(values.copy()))
    if parameters:
        raise RuntimeError("The Gemma base is missing training tensors")
    model.tie_weights()
    return model


if __name__ == "__main__":
    prepare(Path(sys.argv[1]))
