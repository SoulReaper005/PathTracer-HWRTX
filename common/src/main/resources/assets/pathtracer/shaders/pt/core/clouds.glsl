#ifdef PT_VOLUME_CLOUDS
bool traceClouds(vec3 o, vec3 d, float tMax, out float tHit, out vec3 n, out vec3 color) {
	n = vec3(0);
	return pt_trace_volume(o, d, tMax, tHit, color);
}

vec3 cloudRadiance(vec3 n, vec3 color) {
	return color;
}
#else
vec3 cloudRadiance(vec3 n, vec3 color) {
	return pt_cloud(n, color * pt.cloudB.rgb);
}

bool cloudFilled(ivec2 cell, out vec3 color) {
	ivec2 size = textureSize(pt_clouds, 0);
	vec4 t = texelFetch(pt_clouds, ivec2(((cell % size) + size) % size), 0);
	color = t.rgb;
	return t.a > 0.04;
}

#ifndef PT_CLOUD_SHADOW_STRENGTH
#define PT_CLOUD_SHADOW_STRENGTH 0.65
#endif

// Share of a square around the point that clouds cover, with the width of the penumbra in blocks.
float cloudCoverage(vec2 point, float width) {
	vec2 c = point / 12.0 - 0.5;
	ivec2 cell = ivec2(floor(c));
	vec2 f = clamp((c - vec2(cell) - 0.5) * (12.0 / width) + 0.5, 0.0, 1.0);
	vec3 color;
	vec4 filled = vec4(cloudFilled(cell, color), cloudFilled(cell + ivec2(1, 0), color),
		cloudFilled(cell + ivec2(0, 1), color), cloudFilled(cell + ivec2(1, 1), color));
	return mix(mix(filled.x, filled.y, f.x), mix(filled.z, filled.w, f.x), f.y);
}

// Sunlight that passes Minecraft's clouds. Low light crosses several cloud cells, so it takes more samples.
float blockCloudShadow(vec3 o, vec3 d) {
	int mode = int(pt.cloudA.w + 0.5);
	float strength = float(PT_CLOUD_SHADOW_STRENGTH) * smoothstep(0.04, 0.14, d.y);
	if (mode == 0 || strength <= 0.0) return 1.0;
	float top = pt.cloudA.z + (mode == 2 ? 4.0 : 0.0);
	if (o.y >= top) return 1.0;

	float t0 = max(pt.cloudA.z - o.y, 0.0) / d.y, t1 = (top - o.y) / d.y;
	float across = (t1 - t0) * length(d.xz);
	int samples = 1 + min(int(ceil(across / 10.0)), 3);
	float covered = 0.0;
	for (int i = 0; i < samples; i++) {
		float t = samples == 1 ? t0 : mix(t0, t1, float(i) / float(samples - 1));
		vec2 p = o.xz + d.xz * t;
		// Only clouds that are drawn cast shadows.
		float visible = 1.0 - smoothstep(0.85, 1.0, distance(p, pt.camPos.xz) / pt.cloudB.w);
		covered = max(covered, visible * cloudCoverage(p + pt.cloudA.xy, clamp(t * 0.015, 0.5, 8.0)));
	}
	return 1.0 - strength * covered;
}

bool traceClouds(vec3 o, vec3 d, float tMax, out float tHit, out vec3 n, out vec3 color) {
	int mode = int(pt.cloudA.w + 0.5);
	if (mode == 0) return false;
	float yb = pt.cloudA.z, thick = mode == 2 ? 4.0 : 0.0;
	float t0, t1;
	if (abs(d.y) < 1e-6) {
		if (o.y < yb || o.y > yb + thick) return false;
		t0 = 0.0;
		t1 = tMax;
	} else {
		float ta = (yb - o.y) / d.y, tb = (yb + thick - o.y) / d.y;
		t0 = max(min(ta, tb), 0.0);
		t1 = min(max(ta, tb), tMax);
	}
	float horiz = length(d.xz);
	if (horiz > 1e-6) t1 = min(t1, pt.cloudB.w / horiz);
	if (t0 > t1) return false;

	vec2 off = pt.cloudA.xy;
	vec3 p = o + d * t0;
	vec2 c = (p.xz + off) / 12.0;
	ivec2 cell = ivec2(floor(c));

	n = vec3(0.0, d.y > 0.0 ? -1.0 : 1.0, 0.0);
	if (thick == 0.0) {
		tHit = t0;
		return cloudFilled(cell, color);
	}
	vec2 dir = d.xz;
	ivec2 stp = ivec2(sign(dir));
	vec2 tDelta = vec2(abs(dir.x) > 1e-8 ? 12.0 / abs(dir.x) : 1e30, abs(dir.y) > 1e-8 ? 12.0 / abs(dir.y) : 1e30);
	vec2 next = vec2(cell + max(stp, ivec2(0))) * 12.0;
	vec2 tNext = vec2(abs(dir.x) > 1e-8 ? t0 + (next.x - (p.x + off.x)) / dir.x : 1e30,
					  abs(dir.y) > 1e-8 ? t0 + (next.y - (p.z + off.y)) / dir.y : 1e30);
	float t = t0;
	for (int i = 0; i < 160; i++) {
		if (cloudFilled(cell, color)) {
			tHit = t;
			return true;
		}
		if (tNext.x < tNext.y) {
			t = tNext.x;
			tNext.x += tDelta.x;
			cell.x += stp.x;
			n = vec3(-float(stp.x), 0.0, 0.0);
		} else {
			t = tNext.y;
			tNext.y += tDelta.y;
			cell.y += stp.y;
			n = vec3(0.0, 0.0, -float(stp.y));
		}
		if (t > t1) return false;
	}
	return false;
}

#endif

bool traceBounceClouds(vec3 o, vec3 d, float tMax, out float tHit, out vec3 n, out vec3 color) {
#ifdef PT_VOLUME_CLOUDS
	return false;
#else
	return traceClouds(o, d, tMax, tHit, n, color);
#endif
}
