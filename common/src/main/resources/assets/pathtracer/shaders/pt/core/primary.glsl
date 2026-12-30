vec3 previousEntityPosition(Hit h) {
	SectionEntry e = section(h.entry);
	uint base = quadIndex(e, h.geom, h.prim) * 4u;
	ivec3 corners = triCorners(h.prim);
	Positions previous = Positions(e.addr + uint64_t(e.quadCount) * 88ul);
	return previous.p[base + uint(corners.x)] * (1.0 - h.bary.x - h.bary.y)
			+ previous.p[base + uint(corners.y)] * h.bary.x + previous.p[base + uint(corners.z)] * h.bary.y;
}

uint entityMotion(Hit h) {
	vec4 projected = pt.previousProjection * vec4(previousEntityPosition(h), 1.0);
	if (projected.w <= 0.0) return 0u;
	vec2 pixel = (projected.xy / projected.w * 0.5 + 0.5) * vec2(pt.resolution.xy);
	vec2 delta = pixel - (vec2(gl_GlobalInvocationID.xy) + 0.5 + pt.jitter.xy);
	return packHalf2x16(clamp(delta, vec2(-16384), vec2(16384)));
}

SurfacePixel traceScene(vec3 orig, vec3 dir, float angle) {
	primaryPixelAngle = angle;
	SurfacePixel result = SurfacePixel(vec4(0), uvec4(0), vec4(0), uvec4(0));
	Hit h, glass;
	bool hit = traceSceneGeometry(orig, dir, h, glass);
	bool waterInterfaceHit = pt.underwater != 0u && hit && (hitInfo(h).y & MATERIAL_WATER) != 0u;
	primaryPixelAngle = 0.0;
	float tScene = hit ? h.t : 8192.0;
	bool rrGuides = (pt.resolution.w & FRAME_RR_MOTION) != 0u;
	bool splitLayers = rrGuides && pt.underwater == 0u;
	vec4 fogLayer = vec4(0);
	vec4 transparency = vec4(0);
	float tCloud;
	vec3 cloudN, cloudColor;
#ifdef PT_CLOUD_COMPOSITE
	float cloudThrough = 1.0;
#ifdef PT_CLOUD_MOTION
	float inverseCloudDepth;
	bool hasCloud = !waterInterfaceHit && sampleCloudPixel(ivec2(gl_GlobalInvocationID.xy), orig, dir, tScene,
			tCloud, cloudColor, cloudThrough, inverseCloudDepth);
#else
	bool hasCloud = !waterInterfaceHit && pt_cloud_volume(orig, dir, tScene, tCloud, cloudColor, cloudThrough);
#endif
#endif
	if (waterInterfaceHit) {
		result.directDepth.rgb = h.t < pt.waterFog.w ? waterInterface(orig, dir, h, angle) : waterScatterColor();
#ifdef PT_CLOUD_COMPOSITE
	} else if (hasCloud && (!hit || cloudThrough == 0.0)) {
		if (splitLayers && glass.t <= 0.0) {
			result.directDepth.rgb = pt_sky(dir);
			transparency = vec4(cloudColor, 1.0 - cloudThrough);
		} else {
			result.directDepth.rgb = cloudColor;
			if (cloudThrough > 0.0) result.directDepth.rgb += cloudThrough * pt_sky(dir);
		}
		tScene = tCloud;
#else
	} else if (traceClouds(orig, dir, tScene, tCloud, cloudN, cloudColor)) {
		result.directDepth.rgb = cloudRadiance(cloudN, cloudColor);
		tScene = tCloud;
#endif
	} else if (hit) {
		vec3 ng;
		uint key;
		bool dynamicSurface;
		primaryPixelAngle = angle;
		PtSurface s = readSurface(dir, h, ng, key, dynamicSurface);
		primaryPixelAngle = 0.0;
#ifdef PT_WATER_ALBEDO
		uvec2 surfaceInfo = hitInfo(h);
		if ((surfaceInfo.y & MATERIAL_WATER) != 0u) {
			vec3 tint = unpackUnorm4x8(surfaceInfo.x).bgr;
			s.albedo = pt_water_albedo(s.albedo, tint, h.t, ng);
		}
#endif
		vec3 pos = orig + dir * h.t;
		shadowPixelFootprint = angle * h.t / sqrt(max(abs(dot(ng, dir)), 0.18));
		result.directDepth = vec4(directLight(s, ng, pos, dir, false, false, false, 0u, !dynamicSurface, orig)
			+ entityLighting(s, ng, pos, dir, false), h.t);
		shadowPixelFootprint = 0.0;
		uint flags = hitInfo(h).y;
		if (pt.underwater != 0u) {
			result.directDepth.rgb = underwaterSkyFloor(s, ng, flags, result.directDepth.rgb);
		}
		result.guides = uvec4(packSnorm4x8(vec4(ng, 0)), packSnorm4x8(vec4(s.normal, 0)), key, 0u);
		if (dynamicSurface && (pt.resolution.w & FRAME_RR_MOTION) != 0u) {
			result.guides.z = entityMotion(h);
		}
		result.diffuse = vec4(s.albedo * (1.0 - s.metallic) * s.ao * (1.0 - s.f0), dynamicSurface ? 0.0 : 1.0);
		vec4 specular = vec4(s.f0, s.roughness);
		bool water = (flags & MATERIAL_WATER) != 0u;
		if (water) {
			specular = vec4(vec3(0.02), 0.022);
			if (h.t < 96.0 && ng.y > 0.5) {
				float clarity = 1.0 - smoothstep(36.0, 96.0, h.t);
				vec3 wave = waterRippleNormal(pos, ng, angle * h.t / max(abs(dot(ng, dir)), 0.12));
				vec3 ray = refract(dir, wave, 1.0 / 1.333);
				vec3 transmission;
				vec3 bottom = submergedRadiance(pos - ng * 0.002, ray, MASK_SCENE, angle, h.t, result.directDepth.rgb, transmission);
				result.directDepth.rgb = mix(result.directDepth.rgb, bottom, clarity);
				result.diffuse.rgb *= 1.0 - clarity * transmission;
			}
		}
		result.reflection = uvec4(floatBitsToUint(h.t), result.guides.x, (water ? result.guides.x | (1u << 24) : result.guides.y),
			packUnorm4x8(specular));
	} else {
		result.directDepth.rgb = pt_sky(dir);
	}
	float waterDepth = pt.underwater != 0u ? tScene : 0.0;
	result.guides.w = floatBitsToUint(waterDepth);

	if (glass.t > 0.0 && glass.t < tScene) {
		vec3 transmission = glassAlongRay(orig, dir, tScene);
		result.directDepth.rgb *= transmission;
		result.diffuse.rgb *= transmission;
		vec3 ng;
		uint key;
		bool dynamicSurface;
		PtSurface material = readSurface(dir, glass, ng, key, dynamicSurface);
		result.reflection = uvec4(floatBitsToUint(glass.t), packSnorm4x8(vec4(ng, 0)),
			packSnorm4x8(vec4(material.normal, 0)) | (1u << 24), packUnorm4x8(vec4(vec3(0.04), 0.008)));
	}

#if defined(PT_ATMOSPHERIC_HAZE) || PT_VOLUMETRIC_FOG
	if (pt.underwater == 0u && (pt.sunDir.w > 0.0 || pt.fogAddress != uint64_t(0))) {
		vec4 air = vec4(0);
#if defined(PT_ATMOSPHERIC_HAZE) && !defined(PT_FULL_RANGE_FOG)
		if (result.directDepth.a > 0.0) {
			float skyAccess = float((hitInfo(h).y >> 26) & 15u) / 15.0;
			vec4 haze = pt_atmospheric_haze(dir, tScene, skyAccess, float(pt.gridOrigin.w));
			air = vec4(haze.rgb * haze.a, haze.a);
		}
#endif
#if PT_VOLUMETRIC_FOG
		if (pt.fogAddress != uint64_t(0)) {
			vec4 volume = sampleFog(tScene, vec2(gl_GlobalInvocationID.xy) + 0.5);
#ifdef PT_FULL_RANGE_FOG
			float viewDistance = pt.lodWindow.z > 0 ? float(pt.lodWindow.z) : max(float(pt.gridOrigin.w), 32.0);
			float edge = smoothstep(0.72, 1.0, tScene * length(dir.xz) / viewDistance);
			bool lodRange = pt.params.z != 0.0 && pt.lodWindow.z > 0;
			if (lodRange) {
				// The volume ends at the render distance
				float haze = fogOpacity(pt.cameraAltitude, dir, max(float(pt.gridOrigin.w), 32.0), tScene);
				edge = 1.0 - (1.0 - edge) * (1.0 - haze);
			}
			if (edge > 0.0 && result.directDepth.a > 0.0 && (volume.a > 0.0 || lodRange)) {
				air = vec4(pt_sky(dir) * edge, edge);
			}
#endif
			air = volume + (1.0 - volume.a) * air;
		}
#endif
		float opacity = clamp(air.a, 0.0, 1.0);
		if (splitLayers) {
			fogLayer = vec4(air.rgb, opacity);
			transparency.rgb = transparency.rgb * (1.0 - opacity) + air.rgb * transparency.a;
		} else {
			result.directDepth.rgb = result.directDepth.rgb * (1.0 - opacity) + air.rgb;
			result.diffuse.rgb *= 1.0 - opacity;
			result.reflection.y = (result.reflection.y & 0xFFFFFFu) | (uint(round(255.0 * opacity)) << 24);
		}
	}
#endif

#ifdef PT_CLOUD_COMPOSITE
	if (hasCloud && hit && cloudThrough > 0.0) {
		if (splitLayers) {
			transparency = vec4(cloudColor, 1.0 - cloudThrough);
		} else {
			result.directDepth.rgb = cloudColor + cloudThrough * result.directDepth.rgb;
			result.diffuse.rgb *= cloudThrough;
			float uncovered = 1.0 - float(result.reflection.y >> 24) / 255.0;
			result.reflection.y = (result.reflection.y & 0xFFFFFFu) | (uint(round(255.0 * (1.0 - cloudThrough * uncovered))) << 24);
		}
		tScene = tCloud;
	}
#endif
	bool clearSky = result.directDepth.a == 0.0 && result.reflection.x == 0u && pt.underwater == 0u && pt.params.z == 0.0;
	Hit oh;
	float oa;
	if (traceOverlay(orig, dir, tScene + OVERLAY_EPS, oh, oa)) {
		clearSky = false;
		uint flags = hitInfo(oh).y;
		bool bubble = (flags & MATERIAL_BUBBLE) != 0u;
		bool isParticle = (flags & MATERIAL_PARTICLE) != 0u;
		bool litParticle = isParticle && (flags & (1u << 6)) == 0u;
		bool underwaterParticle = oh.t < waterDepth && litParticle;
		bool suspended = underwaterParticle && (flags & MATERIAL_SUSPENDED_PARTICLE) != 0u;
		float alpha = bubble || isParticle ? oa : (oa >= 0.5 ? 1.0 : oa);
		vec3 overlayColor;
		if (bubble || underwaterParticle) {
			vec3 ng;
			uint key;
			bool dynamicSurface;
			PtSurface particle = readSurface(dir, oh, ng, key, dynamicSurface);
			float blockLight = float(flags & 15u) / 15.0;
			float skyLight = float((flags >> 26) & 15u) / 15.0;
			float daylight = smoothstep(-0.15, 0.3, pt.sunDir.y) * pt.skyColor.w;
			float light = max(blockLight, skyLight * daylight);
			overlayColor = particle.albedo * (0.055 + 0.55 * light);
			if (underwaterParticle && !bubble) alpha *= (suspended ? 0.2 : 1.0) * smoothstep(0.06, 0.45, light);

			vec3 scatter = waterScatterColor();
			if (oh.t < waterDepth) {
				overlayColor = scatter + (overlayColor - scatter)
					* (waterTransmission(oh.t) / waterTransmission(waterDepth));
			}
		} else if (isParticle) {
			vec3 ng;
			uint key;
			bool dynamicSurface;
			PtSurface particle = readSurface(dir, oh, ng, key, dynamicSurface);
			overlayColor = particle.emission;
			if (litParticle) overlayColor += particle.albedo * particleLighting(flags);
			if ((flags & MATERIAL_SUSPENDED_PARTICLE) != 0u && particle.albedo.g > max(particle.albedo.r, particle.albedo.b)) {
				alpha *= 0.2;
			}
		} else {
			overlayColor = shadeHit(orig, dir, oh);
		}
		if (splitLayers) {
			transparency = mix(transparency, vec4(overlayColor, 1.0), alpha);
		} else {
			result.directDepth.rgb = mix(result.directDepth.rgb, overlayColor, alpha);
			result.diffuse.rgb *= 1.0 - alpha;
			if (alpha == 1.0) result.reflection = uvec4(0);
			else {
				float covered = float(result.reflection.y >> 24) / 255.0;
				result.reflection.y = (result.reflection.y & 0xFFFFFFu)
					| (uint(round(255.0 * (alpha + covered * (1.0 - alpha)))) << 24);
			}
		}
	}
	if (pt.renderOptions.y != 0u) {
		vec4 weather = traceWeather(orig, dir, tScene);
		if (weather.a > 0.0) clearSky = false;
		if (splitLayers) {
			transparency = mix(transparency, vec4(weather.rgb, 1.0), weather.a);
		} else {
			result.directDepth.rgb = mix(result.directDepth.rgb, weather.rgb, weather.a);
			result.diffuse.rgb *= 1.0 - weather.a;
			float overlay = float(result.reflection.y >> 24) / 255.0;
			result.reflection.y = (result.reflection.y & 0xFFFFFFu)
				| (uint(round(255.0 * (overlay + weather.a * (1.0 - overlay)))) << 24);
		}
	}
	if (rrGuides) {
		ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
		imageStore(rrBeforeFog, pixel, fogLayer);
		imageStore(rrAfterFog, pixel, transparency);
	}
	if (clearSky) {
		result.guides.z = 1u;
#ifdef PT_CLOUD_MOTION
		if (hasCloud && inverseCloudDepth > 0.0) result.guides.z = floatBitsToUint(min(8192.0, 1.0 / inverseCloudDepth));
#endif
	}
	return result;
}
