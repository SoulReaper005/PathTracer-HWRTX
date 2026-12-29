// Share of an emissive block's light that the light grid already delivers to the receiver.
// It drops to zero over the last quarter of the light's range, where the grid light itself fades out.
float gridLightCoverage(vec3 receiver, vec3 emitterBlock) {
	uvec4 cell = lightCell(receiver);
	uint count = min(cell.y, uint(PT_MAX_LIGHTS_PER_PIXEL));
	ivec3 offset = ivec3(emitterBlock - floor(receiver / 16.0) * 16.0) + 16;
	if (any(lessThan(offset, ivec3(0))) || any(greaterThan(offset, ivec3(63)))) return 0.0;
	uint packedBlock = uint(offset.x) | (uint(offset.y) << 6u) | (uint(offset.z) << 12u);
	for (uint i = 0u; i < count; i++) {
		if ((CellLights(pt.cellLightsAddr).packedLights[cell.x + i].x & 0x3ffffu) != packedBlock) continue;
#ifdef PT_BLOCK_LIGHT_BOUNDED_RANGE
		PtLight light = directCandidate(cell, i, receiver);
		return 1.0 - smoothstep(0.75, 1.0, distance(light.pos, receiver) / (light.level + 1.0));
#else
		return 1.0;
#endif
	}
	return 0.0;
}

vec3 directLight(PtSurface s, vec3 ng, vec3 pos, vec3 dir, bool skipGridEmission, bool diffuseOnly, bool weighted, uint rng, bool primary, vec3 receiver) {
	vec3 wo = -dir;
	vec3 L = vec3(0);
	vec3 origin = pos + ng * surfaceOffset(pos);
	vec3 emission = s.emission;

#ifdef PT_AMBIENT_LIGHT
	L += s.albedo * (1.0 - s.metallic) * (1.0 - s.f0) * s.ao * pt_ambient_light();
#endif
#ifdef PT_END_FLASH_LIGHT
	if (pt.params.z == 2.0 && pt.endFlashSky.z > 0.0 && (rrProfile & 4u) == 0u) {
		vec2 angle = radians(pt.endFlashSky.xy);
		vec3 wi = vec3(-sin(angle.y) * cos(angle.x), -sin(angle.x), cos(angle.y) * cos(angle.x));
		if (dot(ng, wi) > 0.0) {
			vec3 f = lightResponse(s, ng, wi, wo, diffuseOnly);
			L += f * pt_end_flash_light() * shadowTransmission(origin, wi, 8192.0, false, vec3(0), vec3(0));
		}
	}
#endif
	if (pt.sunDir.w > 0.0 && (rrProfile & 4u) == 0u) {
		vec3 sd = normalize(pt.sunDir.xyz);
		vec3 E = pt_sun_irradiance();
		if (maxc(E) > 0.0 && dot(ng, sd) > 0.0) {
			vec3 f = lightResponse(s, ng, sd, wo, diffuseOnly);
			if (maxc(f) > 0.0) L += f * E * shadowTransmission(origin, sd, 8192.0, false, vec3(0), vec3(0), true);
		}
		vec3 md = normalize(pt.moonDir.xyz);
		E = pt_moon_irradiance();
		if (maxc(E) > 0.0 && dot(ng, md) > 0.0) {
			vec3 f = lightResponse(s, ng, md, wo, diffuseOnly);
			if (maxc(f) > 0.0) L += f * E * shadowTransmission(origin, md, 8192.0, false, vec3(0), vec3(0));
		}
	}

	if ((rrProfile & 1u) != 0u) return L + emission;
	if (skipGridEmission) emission *= 1.0 - gridLightCoverage(receiver, floor(pos - ng * 0.002));
	uvec4 cell = lightCell(pos);
	uint count = min(cell.y, uint(PT_MAX_LIGHTS_PER_PIXEL));
	if (primary && pt.currentDiAddr != uint64_t(0) && count > 8u) {
		return L + emission + resampleDirect(cell, count, s, ng, pos, wo);
	}

	bool sampleLights = weighted && count > 2u;
	if (!sampleLights) {
		for (uint i = 0u; i < count; i++) {
			PtLight light = directCandidate(cell, i, pos);
			L += evaluateBlockLight(light, s, ng, pos, wo, diffuseOnly);
		}
		return L + emission;
	}

	float weightSum = 0.0;
	vec2 selectedWeights = vec2(0);
	uvec2 selected = uvec2(0);
	uint budget = tracePass == PASS_RR_GATHER ? 8u : 16u;
	bool stratified = count > budget;
	uint candidates = min(count, budget);
	uint shift = stratified ? uint(randomLight(rng) * float(count)) : 0u;
	for (uint i = 0u; i < candidates; i++) {
		uint slot = stratified ? (i * count + shift) / budget : i;
		PtLight light = directCandidate(cell, slot, pos);
		vec3 toLight = light.pos - pos;
		float distanceSquared = dot(toLight, toLight);
		if (dot(ng, toLight) <= 0.0 || blockLightOutsideRange(light, distanceSquared)) continue;

		float distance = sqrt(distanceSquared);
		vec3 E = pt_block_light(light.color, light.level, distance);
		if (maxc(E) < 1e-5) continue;
		vec3 wi = toLight / max(distance, 1e-4);
		float weight = pt_luminance(max(E, vec3(0))) * max(0.05, dot(s.normal, wi));
		if (weight <= 0.0) continue;
		weightSum += weight;
		uint key = rng + (i + 1u) * 0x9e3779b9u;
		uvec2 bits = uvec2(diffuseHash(key), diffuseHash(key ^ 0x85ebca6bu));
		vec2 draw = vec2(bits >> 8) * (1.0 / 16777216.0);
		bvec2 replace = lessThan(draw * weightSum, vec2(weight));
		selected = mix(selected, uvec2(slot), replace);
		selectedWeights = mix(selectedWeights, vec2(weight), replace);
	}
	if (weightSum > 0.0) {
		vec3 a = evaluateBlockLight(directCandidate(cell, selected.x, pos), s, ng, pos, wo, diffuseOnly);
		vec3 b = selected.x == selected.y ? a : evaluateBlockLight(directCandidate(cell, selected.y, pos), s, ng, pos, wo, diffuseOnly);
		if (stratified) weightSum *= float(count) / float(budget);
		L += 0.5 * weightSum * (a / selectedWeights.x + b / selectedWeights.y);
	}
	return L + emission;
}
