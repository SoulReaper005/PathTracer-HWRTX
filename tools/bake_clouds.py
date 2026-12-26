"""Bake and rank Japan cloud volumes. Requires ModernGL, NumPy and OpenCV."""
import gzip
from pathlib import Path
import sys

import cv2
import moderngl
import numpy as np

NAMES = ("ring", "tilted-ring", "arch", "double-ring", "crescent", "spiral",
         "wave", "mushroom", "anvil", "twin-peaks", "star", "helix")


def lobes(kind, seed):
    rng = np.random.default_rng(seed)
    t = np.arange(20) / 20
    a = 2 * np.pi * t
    c, s = np.cos(a), np.sin(a)
    u = t / t[-1]
    x = 1.24 * u - 0.62
    if kind == 0:
        shape = .56*c, .26+.04*np.sin(3*a), .51*s, .22
    elif kind == 1:
        shape = .55*c, .56+.35*s, .31*s, .185
    elif kind == 2:
        shape = .58*np.cos(np.pi*u), .18+.64*np.sin(np.pi*u), .15*s, .19
    elif kind == 3:
        shape = .34*np.sign(c)+.305*np.cos(2*a)*np.sign(c), .24+.06*s, .34*np.sin(2*a), .155
    elif kind == 4:
        b = (u-.5)*4.65
        shape = .53*np.cos(b)-.08, .27+.07*c, .57*np.sin(b), .12+.17*np.sin(np.pi*u)
    elif kind == 5:
        b = a*1.52
        shape = (.065+.67*t)*np.cos(b), .41-.24*t, (.065+.67*t)*np.sin(b), .175-.05*t
    elif kind == 6:
        shape = x, .51+.28*np.sin(a*1.45), .2*s, .185
    elif kind == 7:
        shape = np.where(t<.3,0,.49*np.cos(a/.7)), np.where(t<.3,.16+t*2,.76), np.where(t<.3,0,.36*np.sin(a/.7)), .255
    elif kind == 8:
        shape = x, .77-.57*np.maximum(0,1-abs(x+.22)*3), .13*s, .24-.1*x
    elif kind == 9:
        shape = x, .25+.57*np.exp(-((abs(x)-.34)/.14)**2), .11*c, .21
    elif kind == 10:
        b = np.floor(t*5)*np.pi*.4
        r = .09 + (np.arange(20)%4)*.19
        shape = r*np.cos(b), .35-.14*r, r*np.sin(b), .23-.14*r
    else:
        shape = .32*np.cos(1.7*a), .17+.8*t, .32*np.sin(1.7*a), .185
    points = np.column_stack(np.broadcast_arrays(*shape))
    points += rng.uniform(-1, 1, points.shape) * [.043, .048, .043, .032]
    return np.ascontiguousarray(points, dtype='f4')


def descriptor(data):
    solid = data < 119
    views = [solid.any(axis=i).astype('uint8') for i in (1, 0, 2)]
    feature = np.concatenate([cv2.resize(v.astype('f'), (16, 16), interpolation=cv2.INTER_AREA).ravel() for v in views])
    return views, feature


def holes(view):
    _, _, stats, _ = cv2.connectedComponentsWithStats(1 - view)
    return sorted(stats[2:, 4], reverse=True)


def select(render):
    ids = []
    for start in [0, 256]:
        vectors = np.stack([descriptor(render(i))[1] for i in range(start, start+256)])
        chosen = list(range(16))
        dist = np.full(256, np.inf)
        for i in range(80):
            if i == len(chosen):
                chosen.append(int(dist.argmax()))
            dist = np.minimum(dist, ((vectors-vectors[chosen[i]])**2).sum(axis=1))
        ids.extend(start+i for i in chosen)
    for k, name in enumerate(NAMES):
        def score(seed):
            data = render(seed)
            views, _ = descriptor(data)
            top, front, side = views
            sizes = holes(front if k == 1 else top)
            mass = (data < 119).mean()
            if k in (0, 1, 3):
                return (sizes+[0, 0])[int(k == 3)] + 1000*mass
            silhouettes = [cv2.arcLength(max(cv2.findContours(v, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)[0],
                                              key=cv2.contourArea), True) for v in views]
            return sum(silhouettes) + 600*mass
        ids.append(max(range(512+16*k, 528+16*k), key=score))
    return ids


def main():
    source = (Path(sys.argv[1]) / "cloud_shape.glsl").read_text(encoding="utf8")
    ctx = moderngl.create_standalone_context(require=430)
    shader = ctx.compute_shader("""
#version 430
layout(local_size_x=8, local_size_y=4, local_size_z=8) in;
layout(binding=0, r8) uniform writeonly image3D atlas;
layout(binding=0) uniform sampler3D warp;
const uint CLOUD_ROUND_PROTOTYPES = 256u;
uniform uint id;
uniform vec4 parts[20];
uniform vec3 dims;
const float CLOUD_FAR = 1e5;
float noise_value(vec3 p, float mip) { return textureLod(warp,p,mip).r; }
""" + source + """
void main() {
    ivec3 voxel = ivec3(gl_GlobalInvocationID);
    vec3 uvw = (vec3(voxel) + 0.5) / dims;
    vec3 p = uvw * vec3(2,1.15,2) - vec3(1,0,1);
    float d = CLOUD_FAR;
    if (id >= 512u) {
        for (uint i = 0u; i < 20u; i++)
            d = cloud_lobe(p, parts[i], id, i, d, 0.065, -0.15, 0.15);
    } else {
        d = cloud_prototype(p, id, -0.15, 0.15);
        bool flattened = id >= CLOUD_ROUND_PROTOTYPES;
        vec2 shift = vec2(cloud_hash(id, 505u), cloud_hash(id, 506u)) - 0.5;
        vec4 core = cloud_flatten(vec4(shift.x * 0.14, 0.29, shift.y * 0.14, 0.35), flattened);
        d = cloud_lobe(p, core, id, 14u, d, 0.085, -0.15, 0.15);
        vec4 crown = cloud_flatten(vec4(-shift.x * 0.32, 0.53, -shift.y * 0.32, 0.26), flattened);
        d = cloud_lobe(p, crown, id, 15u, d, 0.07, -0.15, 0.15);
    }
    if (abs(d) < 0.12) {
        vec3 s = p * (2500.0 / 1600.0) + cloud_hash(id, 392u);
        vec3 swirl = vec3(noise_value(s,0),noise_value(s+vec3(.43,.17,.61),0),noise_value(s+vec3(.19,.83,.37),0)) - 0.5;
        vec3 e = p * (2500.0 / 800.0) + swirl * 0.2;
        mat3 rot = mat3(0,.8,.6,-.8,.36,-.48,-.6,-.48,.64);
        float rag = 0.65 * noise_value(e,0) + 0.35 * noise_value(rot * e * 2.37,0);
        d += (rag - 0.45) * 0.055 * (1.0 - smoothstep(0.06,0.12,abs(d)));
    }
    imageStore(atlas, voxel, vec4(clamp(d / 0.3 + 0.5, 0.0, 1.0)));
}
""")
    noise = np.random.default_rng(42).integers(256, size=(8, 8, 8), dtype=np.uint8)
    warp = ctx.texture3d(noise.shape, 1, noise.tobytes())
    warp.use(0)
    def renderer(size):
        dims = (size, size * 9 // 16, size)
        volume = ctx.texture3d(dims, 1, dtype="f1")
        volume.bind_to_image(0, read=False, write=True)
        shader['dims'].value = dims

        def render(seed):
            shader['id'].value = seed
            if seed >= 512:
                shader['parts'].write(lobes((seed-512)//16, seed).tobytes())
            shader.run(size//8, dims[1]//4, size//8)
            ctx.memory_barrier()
            return np.frombuffer(volume.read(), np.uint8).reshape(dims[::-1])
        return render

    ids = select(renderer(64))
    render = renderer(128)
    root = Path(__file__).resolve().parents[1] / "build/realtest"
    root.mkdir(parents=True, exist_ok=True)
    path = root / "clouds-172.r8.gz"
    with gzip.GzipFile(filename=str(path), mode="wb", compresslevel=5, mtime=0) as out:
        for i, seed in enumerate(ids):
            data = render(seed)
            views, _ = descriptor(data)
            assert 0.005 < (data < 119).mean() < 0.6
            if i >= 160:
                print(NAMES[i-160], seed, [holes(view)[:2] for view in views], flush=True)
            out.write(data.tobytes())
    print(len(ids), path.stat().st_size)


if __name__ == "__main__":
    main()
