"""Cuts Gemma 3 270M to English and Hebrew. The result is the model file that Yboard downloads.

Gemma cuts text into 262,144 word pieces for many languages, and most of its file is a table with one row for each piece.
This keeps the rows that English and Hebrew need. Nothing is trained, and no other weight changes.

    python scripts/trim-gemma.py gemma-3-270m-qat-Q4_0.gguf gemma-3-270m-qat-Q4_0-en-he.gguf

It takes about a minute and needs llama.cpp's gguf package (its gguf-py folder, in the version that
app/src/main/cpp/CMakeLists.txt names). docs/predictions.md says where the first file comes from.
"""
import hashlib
import heapq
import re
import sys
from pathlib import Path

import numpy as np
from gguf import GGUFReader, GGUFValueType, GGUFWriter, TokenType

SOURCE_SHA256 = "0c4a546e737759fd7c60f4c34704f12cc3273222ba44a5bc3d6ba9d6053a9f9f"
DICTIONARIES = Path(__file__).parent.parent / "app/src/main/assets/dict"

FIXED = 512  # Control pieces, single bytes and runs of spaces. Their numbers must not change.
COMMON_LATIN = 40_000  # The table starts with the common pieces, so these are the most useful ones.
LONGEST_SIGNS = 6
LATIN = re.compile(r"^▁?[A-Za-z]+$")
HEBREW = re.compile(r"^▁?[\u0591-\u05f4]+$")
SIGNS = re.compile(r"^▁*[\d\W_]+$")
OTHER_SCRIPTS = re.compile(r"[\u0370-\u058f\u0600-\u1fff\u2c00-\u2dff\u3040-\ud7ff\uf900-\ufaff]")


def pieces_for(text, index, scores):
    """All pieces that llama.cpp needs for [text]: the final ones and those it joins on the way to them."""
    symbols, needed, queue = list(text), set(), []
    left, right = [*range(-1, len(symbols) - 1)], [*range(1, len(symbols)), -1]

    def look(a, b):
        if a >= 0 and b >= 0 and (piece := index.get(symbols[a] + symbols[b])) is not None:
            heapq.heappush(queue, (-scores[piece], a, b, len(symbols[a]) + len(symbols[b]), piece))

    for b in range(1, len(symbols)):
        look(b - 1, b)
    while queue:
        _, a, b, size, piece = heapq.heappop(queue)
        if not symbols[a] or not symbols[b] or len(symbols[a]) + len(symbols[b]) != size:
            continue  # One of the two was joined with its other neighbour in the meantime.
        symbols[a] += symbols[b]
        symbols[b] = ""
        needed.add(piece)
        right[a] = right[b]
        if right[b] >= 0:
            left[right[b]] = a
        look(left[a], a)
        look(a, right[a])
    return needed | {index[symbol] for symbol in symbols if symbol and symbol in index}


def choose(tokens, scores, types):
    """The numbers of the pieces to keep, in their old order."""
    index = {}
    for i, token in enumerate(tokens):
        index.setdefault(token, i)
    keep = set(range(FIXED)) | {i for i, t in enumerate(types) if t not in (TokenType.NORMAL, TokenType.UNUSED)}
    for language in "en", "he":
        for line in (DICTIONARIES / f"{language}.tsv").read_text("utf-8").splitlines():
            word = line.split("\t")[0].strip()
            for form in {word, word.capitalize()} if language == "en" else {word}:
                if form:
                    keep |= pieces_for("▁" + form, index, scores)
    latin = 0
    for i, token in enumerate(tokens):
        if types[i] != TokenType.NORMAL:
            continue
        foreign = OTHER_SCRIPTS.search(token)
        if HEBREW.match(token) or not foreign and (
            len(token.replace("▁", "")) <= 1 or len(token) <= LONGEST_SIGNS and SIGNS.match(token)
        ):
            keep.add(i)
        elif latin < COMMON_LATIN and LATIN.match(token):
            keep.add(i)
            latin += 1
    for i in [i for i in keep if types[i] == TokenType.NORMAL and len(tokens[i]) > 2]:
        keep |= pieces_for(tokens[i], index, scores)
    return sorted(keep)


def checksum(path):
    digest = hashlib.sha256()
    with open(path, "rb") as file:
        while block := file.read(1 << 20):
            digest.update(block)
    return digest.hexdigest()


def main(source, target):
    if checksum(source) != SOURCE_SHA256:
        sys.exit(f"{source} is not the expected Gemma 3 270M file.")
    reader = GGUFReader(source)
    lists = {name: reader.fields[f"tokenizer.ggml.{name}"].contents() for name in ("tokens", "scores", "token_type")}
    keep = choose(lists["tokens"], lists["scores"], lists["token_type"])

    writer = GGUFWriter(target, reader.fields["general.architecture"].contents())
    for key, field in reader.fields.items():
        if key.startswith("GGUF.") or key == "general.architecture":
            continue  # The writer adds these itself.
        values = lists.get(key.removeprefix("tokenizer.ggml."))
        kind = field.types[0]
        writer.add_key_value(
            key, field.contents() if values is None else [values[i] for i in keep],
            kind, field.types[-1] if kind == GGUFValueType.ARRAY else None,
        )
    writer.add_description(
        f"Modified by Yboard, https://github.com/moryoav/Yboard: the word table was cut from {len(lists['tokens']):,} to "
        f"{len(keep):,} pieces for English and Hebrew. No weights were trained or changed. Gemma is provided under and "
        "subject to the Gemma Terms of Use found at gemma.ai/resources/terms"
    )
    for tensor in reader.tensors:
        data = tensor.data
        if tensor.name == "token_embd.weight":
            data = np.ascontiguousarray(data[np.array(keep)])
        writer.add_tensor(tensor.name, data, raw_shape=data.shape, raw_dtype=tensor.tensor_type)
    writer.write_header_to_file()
    writer.write_kv_data_to_file()
    writer.write_tensors_to_file()
    writer.close()
    print(f"{len(keep):,} of {len(lists['tokens']):,} pieces, {Path(target).stat().st_size:,} bytes, SHA-256 {checksum(target)}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(*sys.argv[1:])
