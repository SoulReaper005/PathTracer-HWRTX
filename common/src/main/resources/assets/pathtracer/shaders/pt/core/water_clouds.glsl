#if defined(PT_CLOUD_COMPOSITE) && defined(PT_CLOUD_MOTION)
#ifndef PT_TRACE_WATER_VOLUME
#define PT_TRACE_WATER_VOLUME(o, d, limit, first, color) pt_trace_volume(o, d, limit, first, color)
#endif

layout(buffer_reference, std430) buffer WaterCloudPixels {
	uvec4 pixels[];
};

bool waterCloudSurface(uvec4 guide) {
	return guide.x != 0u && (guide.z >> 24) != 0u && unpackSnorm4x8(guide.y).y > 0.999
			&& guide.w == packUnorm4x8(vec4(vec3(0.02), 0.022));
}

vec2 waterCloudPhase(uint frame) {
	return vec2(int(frame & 1u), int((frame >> 1u) & 1u)) * 0.5 - 0.25;
}

// Unfold the reflection across a horizontal water plane. The virtual cloud
// projects along the incoming camera ray at the sum of both path lengths.
vec4 accumulateWaterCloud(vec3 color, vec3 ray, float path, float plane, ivec2 size) {
	vec4 current = vec4(color, 1.0);
	if (pt.previousCamera.w <= 0.0 || abs(pt.cloudDriftDelta) > 1.0) return current;
	vec3 previous = ray * path + pt.previousCamera.xyz + vec3(pt.cloudDriftDelta, 0, 0);
	vec4 clip = pt.previousProjection * vec4(previous, 1);
	if (clip.w <= 0.001) return current;
	vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
	if (any(lessThan(uv, vec2(0))) || any(greaterThanEqual(uv, vec2(1)))) return current;
	vec2 pos = (uv * vec2(pt.resolution.xy) - pt.jitter.zw - waterCloudPhase(pt.frameIndex - 1u)) * 0.5 - 0.5;
	ivec2 base = ivec2(floor(pos));
	vec2 f = fract(pos);
	float distance = length(previous);
	vec3 history = vec3(0);
	float count = 0.0;
	for (int i = 0; i < 4; ++i) {
		ivec2 offset = ivec2(i & 1, i >> 1);
		ivec2 tap = base + offset;
		if (any(lessThan(tap, ivec2(0))) || any(greaterThanEqual(tap, size))) continue;
		uvec4 old = WaterCloudPixels(pt.previousWaterCloudAddr).pixels[pixelIndex(tap, size.x)];
		float depth = uintBitsToFloat(old.z);
		if (depth <= 0.0 || abs(uintBitsToFloat(old.w) - plane) > 0.06) continue;
		float error = abs(distance - depth) / max(distance, 1.0);
		vec4 value = vec4(unpackHalf2x16(old.x), unpackHalf2x16(old.y));
		vec2 w = mix(1.0 - f, f, vec2(offset));
		float weight = w.x * w.y * value.a * (1.0 - smoothstep(0.01, 0.05, error));
		history += value.rgb * weight;
		count += weight;
	}
	if (count <= 0.0) return current;
	vec3 margin = 0.1 * color + 0.015;
	vec3 bounded = clamp(history / count, color - margin, color + margin);
	return vec4(mix(color, bounded, count / (count + 1.0)), min(count + 1.0, 5.0));
}

void renderWaterClouds(ivec2 hp, ivec2 size) {
	ivec2 full = ivec2(pt.resolution.xy);
	int index = pixelIndex(hp, size.x);
	WaterCloudPixels target = WaterCloudPixels(pt.currentWaterCloudAddr);
	target.pixels[index] = uvec4(0, 0, 0, floatBitsToUint(1e20));
	// Find a water receiver even at a partially covered shoreline or odd image edge.
	float planeY = 0.0;
	for (int i = 0; i < 4; ++i) {
		ivec2 p = 2 * hp + ivec2(i & 1, i >> 1);
		if (any(greaterThanEqual(p, full))) continue;
		uvec4 guide = SurfacePixels(pt.surfacesAddr).pixels[pixelIndex(p, full.x)].reflection;
		if (!waterCloudSurface(guide)) continue;
		planeY = cameraDirection(p).y * uintBitsToFloat(guide.x);
		break;
	}
	if (planeY >= 0.0 || pt.camPos.y + planeY >= pt.cloudA.z) return;
	vec2 jitter = pt.jitter.xy + 0.5 + waterCloudPhase(pt.frameIndex);
	vec3 ray = cameraDirectionAt(2 * hp, pt.invViewProj, jitter);
	if (ray.y >= -1e-6) return;
	float depth = planeY / ray.y;
	vec3 origin = pt.camPos.xyz + ray * depth;
	origin.y += surfaceOffset(origin);
	float plane = pt.cameraAltitude + planeY;
	float first;
	vec3 color;
	pt_indirectSky = false;
	pt_reflectedSky = true;
	if (!PT_TRACE_WATER_VOLUME(origin, ray * vec3(1, -1, 1), 8192.0, first, color)) {
		target.pixels[index] = uvec4(0, 0, 0, floatBitsToUint(plane));
		return;
	}
	float path = depth + first;
	vec4 value = accumulateWaterCloud(color, ray, path, plane, size);
	target.pixels[index] = uvec4(packHalf2x16(value.rg), packHalf2x16(value.ba), floatBitsToUint(path), floatBitsToUint(plane));
}

bool sampleWaterCloud(ivec2 pixel, vec3 origin, vec3 direction, float limit, out float first, out vec3 color) {
	if (origin.y + direction.y * limit < pt.cloudA.z) return false;
	ivec2 size = (ivec2(pt.resolution.xy) + 1) / 2;
	vec2 pos = (vec2(pixel) - 0.5 - waterCloudPhase(pt.frameIndex)) * 0.5;
	ivec2 base = ivec2(floor(pos));
	vec2 f = fract(pos);
	float plane = pt.cameraAltitude + origin.y - pt.camPos.y - surfaceOffset(origin);
	float sum = 0.0;
	float hits = 0.0;
	float path = 0.0;
	color = vec3(0);
	for (int i = 0; i < 4; ++i) {
		ivec2 offset = ivec2(i & 1, i >> 1);
		ivec2 tap = clamp(base + offset, ivec2(0), size - 1);
		uvec4 v = WaterCloudPixels(pt.currentWaterCloudAddr).pixels[pixelIndex(tap, size.x)];
		if (abs(uintBitsToFloat(v.w) - plane) > 0.06) continue;
		vec2 w = mix(1.0 - f, f, vec2(offset));
		float weight = w.x * w.y;
		sum += weight;
		if (v.z == 0u) continue;
		hits += weight;
		path += weight * uintBitsToFloat(v.z);
		color += weight * vec3(unpackHalf2x16(v.x), unpackHalf2x16(v.y).x);
	}
	if (sum == 0.0) return PT_TRACE_WATER_VOLUME(origin, direction, limit, first, color);
	if (hits == 0.0) return false;
	first = path / hits - length(origin - pt.camPos.xyz);
	if (first <= 0.0 || first >= limit) return false;
	if (sum > hits) color += (sum - hits) * pt_sky(direction);
	color /= sum;
	return true;
}
#endif
