"""Large-scale sphere arrangements for the ordinary VOLT cloud library."""
import numpy as np

# x, height, z, radius. The bottom of the volume trims the lowest lobes.
FAMILIES = (
    ("steps", 28, [
        (-.37,.19,0,.32), (.05,.20,.04,.36), (.46,.16,-.02,.25),
        (-.30,.48,-.03,.31), (-.34,.77,.02,.23), (.10,.49,.08,.23),
        (.40,.31,-.06,.20), (-.18,.18,.36,.25), (.14,.21,-.35,.24)]),
    ("saddle", 24, [
        (-.36,.18,0,.32), (.02,.14,.02,.25), (.38,.16,-.03,.28),
        (-.35,.48,.04,.31), (-.39,.69,0,.21), (.39,.45,-.04,.25),
        (.43,.59,.01,.17), (-.20,.17,-.30,.21), (.23,.15,.30,.21)]),
    ("overhang", 12, [
        (.21,.21,0,.34), (.38,.40,-.03,.28), (.05,.54,0,.32),
        (-.28,.65,.02,.265), (-.51,.64,0,.16), (-.16,.11,0,.145),
        (-.32,.095,0,.12), (.24,.22,.33,.23), (.12,.25,-.32,.22)]),
    ("tower", 24, [
        (-.26,.19,0,.29), (.23,.20,.04,.30), (0,.23,-.27,.28),
        (.10,.20,.29,.26), (0,.48,0,.34), (.065,.77,-.03,.25),
        (-.22,.55,.13,.21), (.28,.43,-.11,.20), (-.12,.69,-.14,.18)]),
    ("leaning", 16, [
        (-.44,.14,0,.235), (-.11,.18,0,.32), (.15,.19,-.06,.24),
        (-.04,.38,.09,.275), (.21,.53,-.01,.31), (.38,.73,.01,.22),
        (-.12,.18,-.32,.21), (.06,.19,.3,.22)]),
    ("dome", 32, [
        (-.37,.17,0,.24), (0,.245,0,.39), (.38,.18,.03,.20),
        (.06,.17,-.30,.23), (-.09,.17,.29,.22), (.10,.39,-.02,.25)]),
    ("torn", 16, [
        (.29,.31,0,.32), (.15,.54,-.03,.25), (.08,.22,.15,.23),
        (-.14,.60,0,.16), (-.36,.68,0,.115), (-.17,.33,-.12,.12),
        (-.38,.35,-.11,.09), (-.11,.13,.14,.15), (-.32,.10,.18,.095),
        (.27,.21,-.30,.175)]),
    ("ridge", 8, [
        (-.49,.145,-.06,.185), (-.23,.20,.05,.255), (.08,.16,.09,.20),
        (.37,.19,-.05,.235), (.56,.12,-.12,.135), (.08,.13,-.17,.20)]),
)


def arrangement(seed):
    family = seed % len(FAMILIES)
    rng = np.random.default_rng(seed)
    parts = np.array(FAMILIES[family][2])
    parts[:, 0] *= rng.uniform(.86, 1.09)
    parts[:, 1] *= rng.uniform(.86, 1.11)
    parts[:, 2] *= rng.uniform(.84, 1.21)
    parts[:, 3] *= rng.uniform(.89, 1.10, len(parts))
    parts[:, :3] += rng.uniform(-1, 1, (len(parts), 3)) * [.045, .045, .072]
    parts[:, 0] *= rng.choice([-1, 1])
    parts[:, 1] = np.minimum(parts[:, 1], 1.055 - parts[:, 3])
    # 09. Put a small detached puff in a free sector, with a real air gap in both LODs.
    if (seed // len(FAMILIES)) % 4 == 0:
        angles = np.arange(24) * np.pi / 12
        radius = rng.uniform(.095, .135)
        sites = np.column_stack((.735*np.cos(angles), rng.uniform(.16,.42,24), .735*np.sin(angles)))
        gap = np.linalg.norm(sites[:, None] - parts[:, :3], axis=2) - parts[:, 3] - radius
        candidates = np.flatnonzero(gap.min(1) > .115)
        if len(candidates):
            site = sites[rng.choice(candidates)]
            parts = np.vstack((parts, [*site, radius]))
    return np.ascontiguousarray(parts, dtype='f4')


def child_profiles(seed, parts):
    """Bias the second generation independently on each parent, before fine breakup."""
    family = FAMILIES[seed % len(FAMILIES)][0]
    profile = np.zeros_like(parts)
    x, y, z, radius = parts.T
    side = np.sign(x)
    if family == "steps":
        profile[:, 0] = .25 * np.sign(x - x[4])
        profile[:, 1] = np.where(y > .35, .29, -.09)
    elif family == "saddle":
        profile[:, 0] = np.where(y > .3, side * .43, 0)
        profile[:, 1] = np.where(y > .3, .32, -.18)
    elif family == "overhang":
        profile[:, 0] = .32 * np.sign(x[4]) * (y > .45)
        profile[:, 1] = np.where(y > .45, .34, -.24)
    elif family == "tower":
        profile[:, 1] = np.where(y > .32, .46, .06)
        profile[:, 2] = .24 * np.sign(z)
    elif family == "leaning":
        profile[:, 0] = np.sign(x[5]) * np.where(y > .3, .48, -.12)
        profile[:, 1] = .21
    elif family == "dome":
        profile[:, 1] = .30
        profile[:, 0] = side * .16
    elif family == "torn":
        profile[:, 0] = np.sign(x[4]) * np.where(radius < .18, .57, .12)
        profile[:, 1] = .30 * np.sign(y - .33)
    elif family == "ridge":
        profile[:, 0] = -.12 * side
        profile[:, 1] = np.where(y > .16, .37, -.09)
    profile[:, 3] = np.clip((y - .18) * 2, 0, 1)
    profile[len(FAMILIES[seed % len(FAMILIES)][2]):] = (0, .23, 0, .15)
    return profile
