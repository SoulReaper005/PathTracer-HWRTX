"""Bake and rank Japan cloud volumes. Requires ModernGL, NumPy and OpenCV."""
from concurrent.futures import ThreadPoolExecutor
from pack_clouds import save_tile, RENDER_SIZE
from cloud_forms import FAMILIES, arrangement, child_profiles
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


def select_pair(near, far):
    # Rank paired views, keeping the major silhouette and seed identical across LODs.
    groups = []
    edge = np.abs(np.arange(64) - 31.5) >= 20
    for family, (name, count, _) in enumerate(FAMILIES):
        seeds, vectors = [], []
        for seed in range(family, 512, len(FAMILIES)):
            a, b = near(seed), far(seed)
            corners = a[:, 23:, :]
            if corners[edge][:, :, edge].min() != 255:
                continue
            if any(min(v[-1].min(), v[0].min(), v[:, -1].min(), v[:, :, 0].min(), v[:, :, -1].min()) < 158 for v in (a, b)):
                continue
            seeds.append(seed)
            vectors.append(np.concatenate([descriptor(v)[1] for v in (a, b)]))
        if len(seeds) < count:
            raise ValueError(f"{name}: only {len(seeds)} valid candidates for {count} forms")
        vectors = np.stack(vectors)
        dist = np.full(len(seeds), np.inf)
        chosen = []
        for _ in range(count):
            index = int(dist.argmax())
            chosen.append(seeds[index])
            dist = np.minimum(dist, ((vectors-vectors[index])**2).sum(axis=1))
            dist[index] = -1
        groups.append(chosen)
    # Both 80-shape queues are streamed in order. Interleave families in each.
    ids = []
    for parity in (0, 1):
        ordered = [((j + .5) / (len(group) // 2), seed) for group in groups
                   for j, seed in enumerate(group[parity::2])]
        ids.extend(seed for _, seed in sorted(ordered))
    return ids


def select_rare(render):
    ids = []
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


def detailed_shape(source, distant=False):
    source = source.replace("const uint GRAND_MIN = 12u;", "const uint GRAND_MIN = 10u;")
    source = source.replace("to_center - child.w - grand_blend", "to_center - child.w * 1.12 - grand_blend")
    source = source.replace("to_center - parent.w - child_blend", "to_center - parent.w * 1.06 - child_blend")
    sphere = "length(p - child.xyz - cloud_fibonacci(g, count, spin) * (child.w - radius)) - radius"
    if sphere not in source:
        raise ValueError("Missing third-level sphere in cloud_shape.glsl")
    source = source.replace(sphere, "cloud_buds(p - child.xyz - cloud_fibonacci(g, count, spin) * (child.w - radius), radius, id, key * 32u + g, twig, grand_blend)")
    source = source.replace("float cloud_twig(", """
float cloud_buds(vec3 delta, float r, uint id, uint key, float nearest, float blend) {
    float distanceToCenter = length(delta);
    if (distanceToCenter - r > nearest + blend + 0.40 * r)
        return nearest + blend;
    float d = distanceToCenter - 0.76 * r;
    float spin = cloud_hash(id, 50000u + key) * 2.0 * CLOUD_PI;
    for (uint i = 0u; i < 13u; ++i) {
        float small = r * (0.32 + 0.13 * cloud_hash(id, 70000u + key * 13u + i));
        vec3 center = cloud_fibonacci(i, 13u, spin) * (1.20 * r - small);
        d = cloud_smooth_min(d, length(delta - center) - small, r * 0.18);
    }
    return d;
}

float cloud_twig(""")
    smooth_min = "float cloud_smooth_min(float a, float b, float k) {"
    if distant:
        return source
    if smooth_min not in source:
        raise ValueError("Missing sphere blending function in cloud_shape.glsl")
    source = source.replace(smooth_min, smooth_min + "\n    k *= 1.5;", 1)
    return source


def make_shader(ctx, source):
    child = "vec3 center = parent.xyz + cloud_fibonacci(j, count, spin) * (parent.w - radius);"
    if child not in source:
        raise ValueError("Missing second-level sphere in cloud_shape.glsl")
    source = source.replace(child, """
        vec3 direction = cloud_fibonacci(j, count, spin);
        float reach = parent.w;
        if (id < 512u) {
            vec4 bias = profiles[k];
            direction = normalize(direction + bias.xyz);
            float alignment = dot(direction, bias.xyz);
            radius *= 1.0 + 0.18 * alignment;
            reach *= 1.0 + (0.12 + 0.06 * bias.w) * alignment;
        }
        vec3 center = parent.xyz + direction * (reach - radius);
    """)
    end = "p += (warp - 0.5) * CLOUD_WARP;"
    warp = source[source.index("vec3 q = p / CLOUD_WARP_SIZE"):source.index(end) + len(end)]
    return ctx.compute_shader("""
#version 430
layout(local_size_x=8, local_size_y=4, local_size_z=8) in;
layout(binding=0, r8) uniform writeonly image3D atlas;
layout(binding=0) uniform sampler3D warp;
const uint CLOUD_ROUND_PROTOTYPES = 256u;
uniform uint id;
uniform int partCount;
uniform vec4 parts[20];
uniform vec4 profiles[20];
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
        vec3 original = p;
        """ + warp + """
        for (int i = 0; i < partCount; ++i)
            d = cloud_lobe(p, parts[i], id, uint(i), d, CLOUD_BLEND, -0.15, 0.15);
        p = original;
    }
    if (abs(d) < 0.12) {
        vec3 e = p * (2500.0 / 800.0);
        float strength = 0.11;
#ifdef DISTANT
        vec3 s = p * (2500.0 / 1600.0) + cloud_hash(id, 392u);
        vec3 swirl = vec3(noise_value(s,0),noise_value(s+vec3(.43,.17,.61),0),noise_value(s+vec3(.19,.83,.37),0)) - 0.5;
        e += swirl * 0.2;
        strength = 0.055;
#endif
        mat3 rot = mat3(0,.8,.6,-.8,.36,-.48,-.6,-.48,.64);
        float rag = 0.65 * noise_value(e,0) + 0.35 * noise_value(rot * e * 2.37,0);
        d += (rag - 0.45) * strength * (1.0 - smoothstep(0.06,0.12,abs(d)));
    }
    imageStore(atlas, voxel, vec4(clamp(d / 0.3 + 0.5, 0.0, 1.0)));
}
""")

def main():
    source = (Path(sys.argv[1]) / "cloud_shape.glsl").read_text(encoding="utf8")
    ctx = moderngl.create_standalone_context(require=430)
    near = make_shader(ctx, detailed_shape(source))
    distant = make_shader(ctx, "#define DISTANT\n" + detailed_shape(source, distant=True))
    noise = np.random.default_rng(42).integers(256, size=(8, 8, 8), dtype=np.uint8)
    warp = ctx.texture3d(noise.shape, 1, noise.tobytes())
    warp.use(0)

    def renderer(shader, size):
        dims = (size, size * 9 // 16, size)
        volume = ctx.texture3d(dims, 1, dtype="f1")
        shader['dims'].value = dims

        def render(seed):
            volume.bind_to_image(0, read=False, write=True)
            shader['id'].value = seed
            parts = lobes((seed-512)//16, seed) if seed >= 512 else arrangement(seed)
            shader['partCount'].value = len(parts)
            shader['parts'].write(np.pad(parts, ((0, 20-len(parts)), (0, 0))).tobytes())
            if seed < 512:
                profiles = child_profiles(seed, parts)
                shader['profiles'].write(np.pad(profiles, ((0, 20-len(parts)), (0, 0))).tobytes())
            shader.run(size//8, dims[1]//4, size//8)
            ctx.memory_barrier()
            return np.frombuffer(volume.read(), np.uint8).reshape(dims[::-1])
        return render

    low = renderer(near, 64)
    ids = select_pair(low, renderer(distant, 64))
    distant_ids = ids.copy()
    if "--ordinary" not in sys.argv:
        rare_far = make_shader(ctx, "#define DISTANT\n" + source)
        ids.extend(select_rare(low))
        distant_ids.extend(select_rare(renderer(rare_far, 64)))
    render = renderer(near, RENDER_SIZE)
    render_far = renderer(distant, 128)
    if "--ordinary" not in sys.argv:
        render_rare_far = renderer(rare_far, 128)
    with ThreadPoolExecutor(max_workers=4) as workers:
        pending = []
        for i, seed in enumerate(ids):
            if len(pending) >= 4:
                pending.pop(0).result()
            far = render_rare_far if seed >= 512 else render_far
            pending.append(workers.submit(save_tile, i, render(seed), far(distant_ids[i])))
            if i % 10 == 0:
                print(i, flush=True)
        for task in pending:
            task.result()
    print(len(ids), "tiles baked")


if __name__ == "__main__":
    main()
