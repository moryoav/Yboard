"""Run one bounded CPU LoRA job and export a llama.cpp-compatible adapter."""

import argparse
import json
import math
from pathlib import Path
import random
import subprocess
import struct
import sys
import tempfile
import time

from gemma_assets import BASE_FILE, PREFIX, load


def add_adapter(model):
    from peft import LoraConfig, TaskType, get_peft_model

    return get_peft_model(model, LoraConfig(
        task_type=TaskType.CAUSAL_LM, r=8, lora_alpha=16, target_modules=["q_proj", "v_proj"],
    ))


def tokenize(assets, texts, *, quiet=False):
    data = bytearray()
    for text in texts:
        encoded = text.encode("utf-8")
        data.extend(struct.pack("<I", len(encoded)))
        data.extend(encoded)
    result = subprocess.run(
        ["verify-adapter", "--tokenize", str(assets / BASE_FILE)],
        input=data, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL if quiet else None, check=True, timeout=90,
    )
    sequences = [[int(token) for token in line.split()] for line in result.stdout.splitlines()]
    if len(sequences) != len(texts):
        raise RuntimeError("The Gemma tokenizer returned an incomplete result")
    return sequences


def examples(sequences, prefix):
    for ids in sequences:
        common = 0
        for expected, actual in zip(prefix, ids):
            if expected != actual:
                break
            common += 1
        labels = [-100] * common + ids[common:]
        for start in range(0, len(ids), 80):
            context, end = max(0, start - 16), start + 80
            targets = [-100] * (start - context) + labels[start:end]
            if any(target != -100 for target in targets[1:]):
                yield ids[context:end], targets


def loss_for(model, example):
    import torch

    tokens, targets = example
    return model(input_ids=torch.tensor([tokens]), labels=torch.tensor([targets]), use_cache=False).loss


def evaluate(model, examples):
    import torch

    if not examples:
        return None
    model.eval()
    with torch.inference_mode():
        average = sum(float(loss_for(model, example)) for example in examples) / len(examples)
    if not math.isfinite(average):
        raise RuntimeError("Gemma produced an invalid evaluation loss")
    return round(average, 4)


def export_adapter(model, assets, target):
    with tempfile.TemporaryDirectory(dir=target.parent) as staging:
        adapter_dir = Path(staging) / "peft"
        model.save_pretrained(adapter_dir, safe_serialization=True)
        result = Path(staging) / "personal.gguf"
        subprocess.run([
            sys.executable, "/opt/llama/convert_lora_to_gguf.py",
            "--base", str(assets), "--outtype", "f16", "--outfile", str(result), str(adapter_dir),
        ], check=True, timeout=90)
        subprocess.run(["verify-adapter", str(assets / BASE_FILE), str(result)], check=True, timeout=90)
        result.replace(target)


def train(args):
    import torch

    torch.set_num_threads(args.threads)
    torch.manual_seed(174)
    rng = random.Random(174)
    texts = json.loads(args.corpus.read_text(encoding="utf-8"))
    rng.shuffle(texts)
    holdout_count = 0 if args.external_benchmark or len(texts) < 2 else min(8, max(1, len(texts) // 10))
    base = load(args.assets)
    prefix, *sequences = tokenize(args.assets, [PREFIX.rstrip()] + [PREFIX + text for text in texts])
    heldout = list(examples(sequences[:holdout_count], prefix))[:8]
    groups = [list(examples([sequence], prefix)) for sequence in sequences[holdout_count:]]
    groups = [group for group in groups if group]
    if not groups:
        raise ValueError("No text suitable for language model training")
    batches = [example for group in groups for example in group]
    base_loss = evaluate(base, heldout)
    model = add_adapter(base)
    model.train()
    parameters = [param for param in model.parameters() if param.requires_grad]
    optimizer = torch.optim.AdamW(parameters, lr=0.0001)
    started = time.monotonic()
    deadline = started + args.seconds
    steps = 0
    for _ in range(3):
        if args.external_benchmark:
            batches = [rng.choice(group) for group in groups]
        rng.shuffle(batches)
        for example in batches:
            if steps >= args.steps or (steps and time.monotonic() >= deadline):
                break
            optimizer.zero_grad(set_to_none=True)
            loss = loss_for(model, example)
            if not torch.isfinite(loss):
                raise RuntimeError("Gemma produced an invalid training loss")
            loss.backward()
            torch.nn.utils.clip_grad_norm_(parameters, 1.0, error_if_nonfinite=True)
            optimizer.step()
            steps += 1
            if steps == 1 or steps % 10 == 0:
                print(f"Training step {steps}", flush=True)
        if steps >= args.steps or time.monotonic() >= deadline:
            break
    training_seconds = round(time.monotonic() - started, 1)
    adapted_loss = evaluate(model, heldout)
    export_adapter(model, args.assets, args.artifact)
    stats = {
        "drafts": len(texts), "steps": steps, "training_seconds": training_seconds,
        "heldout_sequences": len(heldout), "base_loss": base_loss, "adapted_loss": adapted_loss,
    }
    part = args.stats.with_suffix(".part")
    part.write_text(json.dumps(stats), encoding="utf-8")
    part.replace(args.stats)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--external-benchmark", action="store_true")
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--artifact", type=Path, required=True)
    parser.add_argument("--stats", type=Path, required=True)
    parser.add_argument("--threads", type=int, required=True)
    parser.add_argument("--seconds", type=int, required=True)
    parser.add_argument("--steps", type=int, required=True)
    train(parser.parse_args())
