"""Prepare Russian FLEURS fixtures and score TinyASR and transcribe-cli batch output."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tarfile
import wave

# google/fleurs, ru_ru test, CC BY 4.0, https://huggingface.co/datasets/google/fleurs
REV = "70bb2e84b976b7e960aa89f1c648e09c59f894dd"
FILES = {"test.tsv": "cd54f261220f49afbb4c128633a737eca4a22f6c0a8233d3cc891478d06676e6",
         "test.tar.gz": "8a0d6a0d23c3421f50c575bcf65d875cd19dadae2f7cabb415024f81b65178b1"}


def prepare(corpus, output, count, skip=0):
    import numpy as np
    for name, digest in FILES.items():
        with (corpus / name).open("rb") as f:
            if hashlib.file_digest(f, "sha256").hexdigest() != digest:
                raise ValueError(f"Wrong {name}, expected google/fleurs {REV}")
    selected = {}
    seen = set()
    for line in (corpus / "test.tsv").read_text(encoding="utf-8").splitlines():
        ident, filename, raw, normalized, _, samples, _ = line.split("\t")
        if ident in seen or normalized in seen:
            continue
        seen.update((ident, normalized))
        if skip:
            skip -= 1
            continue
        selected[filename] = dict(id=ident, source=filename, reference=raw, samples=int(samples),
                                  wav=f"{len(selected):03}.wav")
        if len(selected) == count:
            break
    if len(selected) != count:
        raise ValueError("Insufficient unique references")
    output.mkdir(parents=True, exist_ok=True)
    found = set()
    with tarfile.open(corpus / "test.tar.gz", "r|gz") as archive:
        for member in archive:
            name = Path(member.name).name
            if name not in selected:
                continue
            row = selected[name]
            buf = archive.extractfile(member).read()
            if buf[20:28] != b"\x03\0\x01\0\x80\x3e\0\0" or buf[50:54] != b"data":
                raise ValueError(f"Unexpected WAV header in {name}")
            samples = np.frombuffer(buf, '<f4', count=row["samples"], offset=58)
            pcm = np.clip(np.rint(samples * 32768), -32768, 32767).astype('<i2')
            with wave.open(str(output / row["wav"]), "wb") as target:
                target.setparams((1, 2, 16000, 0, 'NONE', 'NONE'))
                target.writeframes(pcm.tobytes())
            found.add(name)
    if found != selected.keys():
        raise ValueError("Missing fixtures")
    (output / "paths.txt").write_text("".join(row["wav"] + "\n" for row in selected.values()))
    (output / "references.json").write_text(json.dumps(list(selected.values()), ensure_ascii=False))
    print("Clips", len(selected), "audio seconds", sum(row['samples'] for row in selected.values()) / 16000)


def words(s):
    return re.findall(r"[^\W_]+", s.casefold().replace("ё", "е"))


def distance(a, b):
    costs = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        next_costs = [i]
        for j, y in enumerate(b, 1):
            next_costs.append(min(next_costs[-1] + 1, costs[j] + 1, costs[j - 1] + (x != y)))
        costs = next_costs
    return costs[-1]


def score(fixtures, result, count):
    refs = json.loads((fixtures / "references.json").read_text())[:count]
    if len(refs) != count:
        raise ValueError(f"Expected {count} references, found {len(refs)}")
    lines = [json.loads(s) for s in result.read_text().splitlines() if s.strip()]
    if lines and isinstance(lines[0], dict) and lines[0].get("type") == "batch_header":
        lines.pop(0)
    errors = total = exact = empty = 0
    for ref, row in zip(refs, lines, strict=True):
        if isinstance(row, dict):
            if row.get("error") or Path(row["file"]).name != ref["wav"]:
                raise ValueError(f"Unexpected result for {ref['wav']}")
            text = row["text"]
        else:
            text = ""
            for chunk in row:
                for word in chunk:
                    text += ("" if word.get("join") else " ") + word["text"]
        a, b = words(ref["reference"]), words(text)
        total += len(a)
        errors += distance(a, b)
        exact += a == b
        empty += not b
    metrics = dict(model=result.stem, clips=len(refs), seconds=sum(r["samples"] for r in refs) / 16000,
                   words=total, errors=errors, wer_pct=round(100 * errors / total, 2),
                   exact=exact, empty=empty)
    log = result.with_suffix(".log")
    if log.is_file():
        timings = log.read_text()
        elapsed = re.search(r"^Real time \(s\): ([\d.]+)", timings, re.MULTILINE)
        peak = re.search(r"^Max RSS \(KiB\): (\d+)", timings, re.MULTILINE)
        if elapsed and peak:
            metrics.update(elapsed_s=float(elapsed[1]), max_rss_kib=int(peak[1]))
    return metrics


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fixtures", type=Path)
    parser.add_argument("--corpus", type=Path, help="directory with the pinned test.tsv and test.tar.gz")
    parser.add_argument("--count", type=int, default=100)
    parser.add_argument("--skip", type=int, default=0, help="skip this many distinct sentences during preparation")
    parser.add_argument("--results", nargs="+", type=Path)
    args = parser.parse_args()
    if args.skip < 0 or (args.skip and not args.corpus):
        parser.error("--skip requires --corpus and a nonnegative offset")
    if args.count < 1 or not (args.results or args.corpus):
        parser.error("Provide --corpus or --results and a positive clip count")
    if args.corpus:
        prepare(args.corpus, args.fixtures, args.count, args.skip)
    for result in args.results or []:
        print(json.dumps(score(args.fixtures, result, args.count)))
