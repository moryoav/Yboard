"""Compare exported adapters on the same held-out next words with llama.cpp."""

from itertools import islice
import math
import re
import statistics
import struct
import subprocess

from gemma_assets import BASE_FILE, PREFIX
from training import tokenize


APP_NAMES = {"com.whatsapp": "WhatsApp", "com.openai.chatgpt": "ChatGPT/Codex"}
WORD = re.compile(r"[^\W\d_]+(?:['’][^\W\d_]+)*")
MIN_HOLDOUT = 6


def next_words(text):
    for match in islice(WORD.finditer(text), 2, None, 3):
        start = max(0, match.start() - 192)
        yield PREFIX + text[start:match.start()].rstrip(), PREFIX + text[start:match.end()]


def benchmark_inputs(assets, heldout):
    examples = [(app, prefix, full) for app, text in heldout
                for prefix, full in islice(next_words(text), 3)]
    if not examples:
        raise ValueError("No held-out next words are available")
    tokenized = iter(tokenize(assets, [text for _, prefix, full in examples for text in (prefix, full)], quiet=True))
    records = bytearray()
    groups = []
    for app, _, _ in examples:
        prefix, complete = next(tokenized), next(tokenized)
        if not 1 <= len(prefix) < len(complete) <= 256 or complete[:len(prefix)] != prefix:
            continue
        records.extend(struct.pack(f"<II{len(complete)}I", len(complete), len(prefix), *complete))
        groups.append(app)
    if any(groups.count(app) < MIN_HOLDOUT for app in APP_NAMES):
        raise ValueError("Both apps need enough held-out next words")
    return records, groups


def score(assets, adapter, records, groups):
    output = subprocess.run(
        ["verify-adapter", "--score", str(assets / BASE_FILE), str(adapter)],
        input=records, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True, timeout=240,
    )
    losses = [float(line) for line in output.stdout.splitlines()]
    if len(losses) != len(groups) or not all(math.isfinite(loss) and loss >= 0 for loss in losses):
        raise ValueError("The held-out evaluation returned incomplete results")
    return {app: statistics.fmean(loss for group, loss in zip(groups, losses) if group == app)
            for app in APP_NAMES}


def beats_current(current, candidate):
    return all(candidate[app] <= current[app] for app in APP_NAMES) and any(
        current[app] - candidate[app] >= 0.001 for app in APP_NAMES
    )


def compare(assets, baseline, candidate, heldout):
    records, groups = benchmark_inputs(assets, heldout)
    current = score(assets, baseline, records, groups)
    trained = score(assets, candidate, records, groups)
    details = " · ".join(f"{name} {current[app]:.3f} → {trained[app]:.3f}" for app, name in APP_NAMES.items())
    return beats_current(current, trained), f"Next-word loss · {details}"
