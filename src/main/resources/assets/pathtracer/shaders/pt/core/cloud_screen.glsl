#if defined(PT_CLOUD_COMPOSITE) && defined(PT_CLOUD_MOTION)
layout(buffer_reference, scalar, buffer_reference_align = 4) buffer CloudPixels {
	uvec3 pixels[];
};

void renderCloudPixel(ivec2 pixel) {
	ivec2 size = ivec2(pt.cloudSize);
	if (any(greaterThanEqual(pixel, size))) return;
	vec2 uv = (vec2(pixel) + 0.5) / pt.cloudSize + pt.jitter.xy / vec2(pt.resolution.xy);
	vec4 ray = pt.invViewProj * vec4(uv * 2.0 - 1.0, 0.5, 1.0);
	vec3 dir = normalize(ray.xyz / ray.w);
	float first, through, inverseDepth;
	vec3 color;
	uvec3 packed = uvec3(0);
	if (pt_cloud_volume(pt.camPos.xyz, dir, 8192.0, first, color, through, inverseDepth)) {
		packed = uvec3(packHalf2x16(color.rg), packHalf2x16(vec2(color.b, 1.0 - through)),
				packHalf2x16(vec2(first, min(65504.0, inverseDepth))));
	}
	CloudPixels(pt.cloudPixelsAddr).pixels[pixelIndex(pixel, size.x)] = packed;
}

bool sampleCloudPixel(ivec2 pixel, vec3 orig, vec3 dir, float limit, out float first,
		out vec3 color, out float through, out float inverseDepth) {
	if (pt.cloudPixelsAddr == 0ul) return false;
	float base = pt.cloudA.z - orig.y;
	if (max(0.0, dir.y * limit) < base || min(0.0, dir.y * limit) > base + 256.0) return false;

	vec2 coord = (vec2(pixel) + 0.5) * (pt.cloudSize / vec2(pt.resolution.xy)) - 0.5;
	ivec2 size = ivec2(pt.cloudSize);
	ivec2 corner = ivec2(floor(coord));
	vec2 f = fract(coord);
	vec4 layer = vec4(0);
	float weightedDepth = 0.0;
	inverseDepth = 0.0;
	CloudPixels bufferRef = CloudPixels(pt.cloudPixelsAddr);
	for (int i = 0; i < 4; i++) {
		ivec2 offset = ivec2(i & 1, i >> 1);
		ivec2 p = clamp(corner + offset, ivec2(0), size - 1);
		uvec3 packed = bufferRef.pixels[pixelIndex(p, size.x)];
		vec2 w = mix(1.0 - f, f, vec2(offset));
		float weight = w.x * w.y;
		vec4 tap = vec4(unpackHalf2x16(packed.x), unpackHalf2x16(packed.y));
		vec2 depth = unpackHalf2x16(packed.z);
		if (limit < 8192.0 && depth.x > 0.0 && depth.x <= limit && abs(dir.y * limit - base - 128.0) < 128.0) {
			return pt_cloud_volume(orig, dir, limit, first, color, through, inverseDepth);
		}
		if (depth.x > limit) continue;
		layer += weight * tap;
		weightedDepth += weight * tap.a * depth.x;
		inverseDepth += weight * depth.y;
	}
	if (layer.a <= 0.0) return false;
	first = weightedDepth / layer.a;
	color = layer.rgb;
	through = max(0.0, 1.0 - layer.a);
	return true;
}
#endif
