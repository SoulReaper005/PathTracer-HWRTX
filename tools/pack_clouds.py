"""Convert bake_clouds.py output into independently streamable BC4 tiles."""
import lzma
from pathlib import Path

import numpy as np

RENDER_SIZE = 384
SIZE = RENDER_SIZE // 2
HEIGHT = SIZE * 9 // 16
XZ_FILTERS = [{"id": lzma.FILTER_LZMA2, "preset": 6, "pb": 0}]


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


def planes(data):
    """Encode a volume and group its blocks into byte planes, which compress better. CloudTiles.java reverses this."""
    depth, height, width = data.shape
    words = np.frombuffer(encode(data), "<u8")
    high = (words & 255).astype(np.int16)
    span = high - (words >> 8 & 255).astype(np.int16)
    index = np.stack([words >> (16 + 3 * i) & 7 for i in range(16)]).astype(np.uint8)
    level = np.where(index == 0, 0, np.where(index == 1, 7, index - 1)).astype(np.uint8)
    rows = high.reshape(depth, height // 4, width // 4)
    delta = np.diff(np.diff(rows, axis=2, prepend=0), axis=1, prepend=0)
    return delta.astype(np.uint8).tobytes() + span.astype(np.uint8).tobytes() + (level[0::2] | level[1::2] << 4).tobytes()


def pack_tile(volume, distant):
    """Halve the rendered volume to SIZE and pack it with the distant one."""
    halves = volume.reshape(SIZE, 2, HEIGHT, 2, SIZE, 2).sum(axis=(1, 3, 5), dtype=np.uint16)
    near = np.rint(halves / 8).astype(np.uint8)
    return lzma.compress(planes(near) + planes(distant), check=lzma.CHECK_CRC32, filters=XZ_FILTERS)


def save_tile(index, volume, distant):
    dest = Path(__file__).resolve().parents[1] / "common/src/main/resources/assets/pathtracer/luts/clouds"
    dest.mkdir(exist_ok=True)
    path = dest / f"{index}.bc4.xz"
    tmp = path.with_suffix(".tmp")
    tmp.write_bytes(pack_tile(volume, distant))
    tmp.replace(path)
