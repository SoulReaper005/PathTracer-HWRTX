uint diffuseHash(uint x) {
	x ^= x >> 16;
	x *= 0x7feb352du;
	x ^= x >> 15;
	x *= 0x846ca68bu;
	return x ^ (x >> 16);
}

float randomLight(inout uint rng) {
	rng = diffuseHash(rng + 0x9e3779b9u);
	return float(rng >> 8) * (1.0 / 16777216.0);
}

uvec4 lightCell(vec3 pos) {
	ivec3 cell = ivec3(floor(pos / 16.0)) - pt.gridOrigin.xyz;
	if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, pt.gridDims.xyz))) return uvec4(0);
	uint i = uint((cell.z * pt.gridDims.y + cell.y) * pt.gridDims.x + cell.x);
	return Cells(pt.gridCellsAddr).c[i];
}

vec3 lightResponse(PtSurface s, vec3 ng, vec3 wi, vec3 wo, bool diffuseOnly) {
	if (!diffuseOnly) return pt_brdf(s, ng, wi, wo);
	return s.albedo * (1.0 - s.metallic) * (1.0 - s.f0) * s.ao * (max(dot(s.normal, wi), 0.0) / PT_PI);
}

bool blockLightOutsideRange(PtLight light, float distanceSquared) {
#ifdef PT_BLOCK_LIGHT_BOUNDED_RANGE
	float range = light.level + 1.0;
	return distanceSquared >= range * range;
#else
	return false;
#endif
}

uint rrProfile = 0u;

vec3 evaluateBlockLight(PtLight light, PtSurface surface, vec3 ng, vec3 pos, vec3 wo, bool diffuseOnly) {
	vec3 toLight = light.pos - pos;
	float distanceSquared = dot(toLight, toLight);
	if (dot(ng, toLight) <= 0.0 || blockLightOutsideRange(light, distanceSquared)) return vec3(0);

	float distance = sqrt(distanceSquared);
	vec3 wi = toLight / max(distance, 1e-4);
	vec3 irradiance = pt_block_light(light.color, light.level, distance);
	if (maxc(irradiance) < 1e-5) return vec3(0);
	vec3 contribution = lightResponse(surface, ng, wi, wo, diffuseOnly) * irradiance;
	if (maxc(contribution) < 1e-6) return vec3(0);
	vec3 lo = floor(light.pos) - 0.001, hi = floor(light.pos) + 1.001;
	if ((rrProfile & 2u) != 0u) return contribution;
	return contribution * shadowTransmission(pos + ng * surfaceOffset(pos), wi, distance, true, lo, hi);
}

// The holder's body casts no shadow from its own light, but terrain that close still does.
vec3 heldLightTransmission(PtLight light, vec3 o, vec3 d, float distance) {
	vec3 seen = shadowTransmission(o, d, distance, false, vec3(0), vec3(0), false, MASK_TERRAIN);
	if (maxc(seen) <= 0.0) return vec3(0);
	return seen * shadowTransmission(o, d, distance, true, light.pos - light.shadowFree, light.pos + light.shadowFree, false,
		MASK_SHADOW & ~MASK_TERRAIN);
}

vec3 dynamicLightTransmission(PtLight light, vec3 pos, vec3 ng) {
	vec3 origin = pos + ng * surfaceOffset(pos);
	vec3 delta = light.pos - pos;
	float distance = length(delta);
	vec3 wi = delta / max(0.001, distance);
	return light.shadowFree > 0.0 ? heldLightTransmission(light, origin, wi, distance)
		: shadowTransmission(origin, wi, distance, true, light.pos - 0.55, light.pos + 0.55);
}

vec3 entityLighting(PtSurface s, vec3 ng, vec3 pos, vec3 dir, bool diffuseOnly) {
	if (pt.dynamicLightCount == 0u) return vec3(0);
	// With many lights, trace shadows for only one or two of them, picked by how much light they add without shadows.
	// Visible surfaces need Ray Reconstruction to clean up the noise.
	uint needed = tracePass == PASS_TRACE_PRIMARY ? FRAME_RR_MOTION : FRAME_SAMPLE_GI_LIGHTS;
	uint picks = diffuseOnly ? 1u : 2u;
	bool sampleLights = (pt.resolution.w & needed) != 0u && pt.dynamicLightCount > picks;
	uint rng = 0u;
	if (sampleLights) {
		uvec3 bits = floatBitsToUint(pos);
		rng = diffuseHash(bits.x ^ diffuseHash(bits.y ^ diffuseHash(bits.z ^ pt.frameIndex)));
	}
	uint selected[2];
	vec3 selectedLight[2];
	float weightSum = 0.0;
	vec3 total = vec3(0);
	Lights sources = Lights(pt.dynamicLightsAddr);
	EntityBuckets buckets = EntityBuckets(pt.dynamicLightsAddr + uint64_t(pt.dynamicLightCount) * 32u);
	uvec3 cell = uvec3(ivec3(floor(pos / 16.0))) & 7u;
	uint node = buckets.entries[cell.x | (cell.y << 3u) | (cell.z << 6u)];
	while (node != 0u) {
		uint i = buckets.entries[node];
		node = buckets.entries[node + 1u];
		PtLight light = sources.l[i];
		vec3 delta = light.pos - pos;
		float distance = length(delta);
		if (dot(ng, delta) <= 0.0 || distance >= light.level + 1.0) continue;
		vec3 wi = delta / max(0.001, distance);
		vec3 value = lightResponse(s, ng, wi, -dir, diffuseOnly) * pt_block_light(light.color, light.level, distance);
		if (maxc(value) < 1e-6) continue;
		if (!sampleLights) {
			total += value * dynamicLightTransmission(light, pos, ng);
			continue;
		}
		float weight = pt_luminance(value);
		weightSum += weight;
		for (uint k = 0u; k < picks; ++k) {
			if (randomLight(rng) * weightSum >= weight) continue;
			selected[k] = i;
			selectedLight[k] = value / weight;
		}
	}
	if (weightSum <= 0.0) return total;
	for (uint k = 0u; k < picks; ++k) {
		total += selectedLight[k] * (weightSum / float(picks)) * dynamicLightTransmission(sources.l[selected[k]], pos, ng);
	}
	return total;
}
