"""Export Telegram's pinned en-ru-uk Zipformer checkpoint to the TinyASR TZF3 file format.

The runtime config and vocabulary are provided alongside the original FP32 checkpoint.
The optional end-of-turn head is only available as a separate recovered checkpoint.
See https://huggingface.co/TelegramMessenger/TinyASR/blob/main/train/support/export_tzf2.py
for the format and the symmetric per-row INT8 scheme.
"""
import json
import math
from pathlib import Path
import struct


def tensors(source: Path):
    # Read one tensor at a time from the two checksum-verified F32 safetensors inputs.
    with source.open("rb") as stream:
        header_size, = struct.unpack("<Q", stream.read(8))
        header = json.loads(stream.read(header_size))
        for name, info in header.items():
            if name == "__metadata__" or name.startswith(("simple_am_proj.", "simple_lm_proj.")):
                continue  # Auxiliary projections are only used during training.
            shape = info["shape"]
            start, end = info["data_offsets"]
            if info["dtype"] != "F32" or end - start != 4 * math.prod(shape):
                raise ValueError(f"Unexpected tensor format for {name}")
            stream.seek(8 + header_size + start)
            data = stream.read(end - start)
            if len(data) != end - start:
                raise ValueError(f"Truncated checkpoint at {name}")
            yield name, shape, data


def write_string(out, value):
    data = value.encode("utf-8")
    out.write(struct.pack("<H", len(data)))
    out.write(data)


def align(out):
    out.write(bytes(-out.tell() % 4))


def write_tensor(out, name, shape, data, int8):
    write_string(out, name)
    quantized = int8 and len(shape) >= 2 and not name.endswith(".pos")
    out.write(struct.pack(f"<BB{len(shape)}I", int(quantized), len(shape), *shape))
    if not quantized:
        align(out)
        out.write(data)
        return

    import numpy as np
    rows = np.frombuffer(data, dtype="<f4").reshape(shape[0], -1)
    scales = np.maximum(np.abs(rows).max(axis=1, keepdims=True) / np.float32(127), np.float32(1e-12))
    codes = np.rint(rows / scales).clip(-127, 127).astype(np.int8)
    out.write(struct.pack("<BIB", 8, rows.shape[1], 0))  # One FP32 scale per output row.
    align(out)
    out.write(codes.tobytes())
    align(out)
    out.write(scales.astype("<f4", copy=False).tobytes())


def export(source: Path, destination: Path, size: str):
    config = json.loads((source / "config.json").read_bytes())
    pieces = json.loads((source / "tokens.json").read_bytes())
    if (size not in ("medium", "large") or config["format"] != "TZF3"
            or config["architecture"] != "zipformer" or len(pieces) != config["runtime_config"]["vocab"]):
        raise ValueError("Expected the en-ru-uk Zipformer checkpoint and a medium or large target")

    with destination.open("wb") as out:
        out.write(b"TZF3")
        for group in ("runtime_config", "text_config"):
            out.write(struct.pack("<I", len(config[group])))
            for key, value in config[group].items():
                write_string(out, key)
                if group == "runtime_config":
                    out.write(struct.pack("<i", value))
                else:
                    write_string(out, value)

        count_position = out.tell()
        out.write(bytes(4))
        count = 0
        for checkpoint in ("model.safetensors", "eou_head.dequantized.safetensors"):
            for name, shape, data in tensors(source / checkpoint):
                write_tensor(out, name, shape, data, size == "medium")
                count += 1
        out.write(struct.pack("<I", len(pieces)))
        for piece in pieces:
            write_string(out, piece)
        out.seek(count_position)
        out.write(struct.pack("<I", count))
