"""Convert bake_clouds.py output into independently streamable BC4 tiles."""
import gzip
from pathlib import Path

import numpy as np

SIZE = 384
HEIGHT = SIZE * 9 // 16


def encode(data):
    depth, height, width = data.shape
    volume = data.reshape(depth, height // 4, 4, width // 4, 4)
    blocks = volume.transpose(0, 1, 3, 2, 4).reshape(-1, 16).astype(np.int16)
    high, low = blocks.max(1), blocks.min(1)
    span = (high - low)[:, None]
    level = ((high[:, None] - blocks) * 7 + span // 2) // np.maximum(span, 1)
    indices = np.where(level == 0, 0, np.where(level == 7, 1, level + 1)).astype(np.uint64)
    shifts = np.arange(16, dtype=np.uint64) * 3 + 16
    words = high.astype(np.uint64) | (low.astype(np.uint64) << 8) | np.sum(indices << shifts, axis=1)
    return words.astype("<u8").tobytes()


def combine(near, far):
    blocks = np.frombuffer(near, np.uint8).reshape(SIZE, HEIGHT // 4, SIZE // 4, 8).copy()
    legacy = np.frombuffer(far, np.uint8).reshape(128, 18, 32, 8)
    # Store quadrants in empty upper corners. Overlap one BC4 block at each filter seam.
    for z, src_z in ((0, 0), (316, 60)):
        for x, src_x in ((0, 0), (79, 15)):
            corner = blocks[z:z+68, -18:, x:x+17]
            if corner[..., 1].min() != 255:
                raise ValueError("Cloud intersects the reserved high corners")
            corner[:] = legacy[src_z:src_z+68, :, src_x:src_x+17]
    return blocks.tobytes()


def save_blocks(index, near, far):
    dest = Path(__file__).resolve().parents[1] / "common/src/main/resources/assets/pathtracer/luts/clouds"
    dest.mkdir(exist_ok=True)
    path = dest / f"{index}.bc4.gz"
    tmp = path.with_suffix(".tmp")
    with tmp.open("wb") as stream, gzip.GzipFile(filename="", fileobj=stream, mode="wb", compresslevel=3, mtime=0) as out:
        out.write(combine(near, far))
    tmp.replace(path)


def save_tile(index, volume, distant):
    near = b"".join(encode(volume[z:z + 16]) for z in range(0, SIZE, 16))
    save_blocks(index, near, encode(distant))
