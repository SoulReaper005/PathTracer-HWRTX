"""Convert bake_clouds.py output into independently streamable BC4 tiles."""
import gzip
from pathlib import Path

import numpy as np


def encode(data):
    volume = np.frombuffer(data, np.uint8).reshape(128, 18, 4, 32, 4)
    blocks = volume.transpose(0, 1, 3, 2, 4).reshape(-1, 16).astype(np.int16)
    high, low = blocks.max(1), blocks.min(1)
    span = (high - low)[:, None]
    level = ((high[:, None] - blocks) * 7 + span // 2) // np.maximum(span, 1)
    indices = np.where(level == 0, 0, np.where(level == 7, 1, level + 1)).astype(np.uint64)
    shifts = np.arange(16, dtype=np.uint64) * 3 + 16
    words = high.astype(np.uint64) | (low.astype(np.uint64) << 8) | np.sum(indices << shifts, axis=1)
    return words.astype("<u8").tobytes()


if __name__ == "__main__":
    root = Path(__file__).resolve().parents[1]
    dest = root / "src/main/resources/assets/pathtracer/luts/clouds"
    dest.mkdir(exist_ok=True)
    with gzip.open(root / "build/realtest/clouds-172.r8.gz") as source:
        for index in range(172):
            tile = encode(source.read(128 * 72 * 128))
            (dest / f"{index}.bc4.gz").write_bytes(gzip.compress(tile, compresslevel=5, mtime=0))
        assert not source.read(1)
