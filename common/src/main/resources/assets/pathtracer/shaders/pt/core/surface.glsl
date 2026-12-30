vec2 grassOverlayUV(SectionEntry e, uvec2 info, ivec3 corners, vec2 bary) {
	PackedUVs overlays = PackedUVs(e.addr + uint64_t(e.quadCount) * 72ul);
	uint base = (texId(info) | ((info.x >> 24) << 12)) * 4u;
	return unpackUnorm2x16(overlays.uv[base + corners.x]) * (1.0 - bary.x - bary.y)
		+ unpackUnorm2x16(overlays.uv[base + corners.y]) * bary.x
		+ unpackUnorm2x16(overlays.uv[base + corners.z]) * bary.y;
}

vec3 cutoutPixelColor(vec2 uv, vec2 uvMin, vec2 uvMax, vec2 footprint, vec3 fallback) {
	vec2 size = vec2(textureSize(pt_atlas_albedo, 0));
	uvMin = (floor(uvMin * size + 0.01) + 0.5) / size;
	uvMax = max(uvMin, (ceil(uvMax * size - 0.01) - 0.5) / size);
	vec2 texel = uv * size;
	vec2 base = floor(texel - 0.5);
	vec2 blend = clamp((texel - base - 1.0) / clamp(footprint * size, vec2(0.001), vec2(1.0)) + 0.5, 0.0, 1.0);
	vec4 sum = vec4(0);
	for (int y = 0; y < 2; ++y) {
		for (int x = 0; x < 2; ++x) {
			vec2 w = mix(1.0 - blend, blend, vec2(x, y));
			if (w.x * w.y == 0.0) continue;
			vec2 tap = clamp((base + vec2(x, y) + 0.5) / size, uvMin, uvMax);
			vec4 c = textureLod(pt_atlas_albedo, tap, 0.0);
			sum += vec4(c.rgb, 1.0) * (c.a * w.x * w.y);
		}
	}
	return sum.a > 0.0 ? sum.rgb / sum.a : fallback;
}

PtSurface readLodSurface(vec3 dir, uvec2 info, out vec3 ng, out uint materialKey) {
	ng = lodNormal(info);
	if (dot(ng, dir) > 0.0) ng = -ng;
	vec3 T = normalize(abs(ng.y) < 0.99 ? cross(vec3(0, 1, 0), ng) : cross(vec3(1, 0, 0), ng));

	PtMaterialInput m;
	// The average brightness of the water texture, 1 for everything else
	m.albedo = vec4(vec3(float(info.x >> 24) / 255.0), 1);
	m.normalTex = unpackUnorm4x8(0xffff8080u);
	m.specularTex = unpackUnorm4x8(0xff000a00u);
	m.tint = vec3((info.x >> 16) & 255u, (info.x >> 8) & 255u, info.x & 255u) / 255.0;
	m.tbn = mat3(T, cross(ng, T), ng);
	m.blockLight = (info.y & (TERRAIN_LAVA | LOD_EMISSIVE)) != 0u ? 15 : 0;
	m.layer = 0;
	m.flags = 0;
	materialKey = packUnorm4x8(vec4(m.albedo.rgb * m.tint, m.specularTex.r));
	return pt_material(m);
}

PtSurface readSurface(vec3 dir, Hit h, out vec3 ng, out uint materialKey, out bool dynamicSurface) {
	SectionEntry e = section(h.entry);
	uint q = quadIndex(e, h.geom, h.prim);
	if (isLod(e)) {
		dynamicSurface = false;
		return readLodSurface(dir, infoBuffer(e).q[q], ng, materialKey);
	}
	ivec3 c = triCorners(h.prim);
	Positions P = Positions(e.addr);
	vec3 p0 = P.p[q * 4 + c.x], p1 = P.p[q * 4 + c.y], p2 = P.p[q * 4 + c.z];
	vec2 t0 = readUV(e, q * 4 + c.x), t1 = readUV(e, q * 4 + c.y), t2 = readUV(e, q * 4 + c.z);
	vec2 uv = t0 * (1.0 - h.bary.x - h.bary.y) + t1 * h.bary.x + t2 * h.bary.y;
	uvec2 info = infoBuffer(e).q[q];
	bool grassOverlay = hasGrassOverlay(e, info);
	uint tex = grassOverlay ? 0u : texId(info);

	vec3 e1 = p1 - p0, e2 = p2 - p0;
	ng = normalize(cross(e1, e2));
	if (dot(ng, dir) > 0.0) ng = -ng;

	vec2 d1 = t1 - t0, d2 = t2 - t0;
	float det = d1.x * d2.y - d1.y * d2.x;
	vec3 T, B;
	if (abs(det) > 1e-12) {
		T = (e1 * d2.y - e2 * d1.y) / det;
		B = (e2 * d1.x - e1 * d2.x) / det;
		T = normalize(T - ng * dot(ng, T));
		B = normalize(B - ng * dot(ng, B) - T * dot(T, B));
	} else {
		T = normalize(abs(ng.y) < 0.99 ? cross(vec3(0, 1, 0), ng) : cross(vec3(1, 0, 0), ng));
		B = cross(ng, T);
	}

	PtMaterialInput m;
	float lod = tex == 0u ? terrainLod(e, q, h.prim, dir, primaryPixelAngle * h.t, e1, e2) : 0.0;
	if (tex != 0u && isCrystalBeam(info)) uv = fract(uv);
	if (lod > 0.0 && (pt.resolution.w & FRAME_UPSCALING) != 0u) {
		float scale = float(pt.resolution.y) / float(imageSize(pt_output).y);
		lod = max(0.0, lod + max(log2(scale), -0.6));
	}
	m.albedo = sampleAlbedo(tex, uv, lod);
	if (tracePass == PASS_TRACE_PRIMARY && tex == 0u && h.geom == 1 && e.packedUV != 0u && primaryPixelAngle > 0.0 && lod < 1.0) {
		float area = max(length(cross(e1, e2)), 0.001);
		vec2 density = vec2(length(d1.x * e2 - d2.x * e1), length(d1.y * e2 - d2.y * e1)) / area;
		vec2 width = 1.65 * density * primaryPixelAngle * h.t * inversesqrt(max(abs(dot(ng, dir)), 0.18));
		vec3 filtered = cutoutPixelColor(uv, min(t0, min(t1, t2)), max(t0, max(t1, t2)), width, m.albedo.rgb);
		m.albedo.rgb = mix(filtered, m.albedo.rgb, lod);
	}
	m.tint = vec3((info.x >> 16) & 255u, (info.x >> 8) & 255u, info.x & 255u) / 255.0;
	if (grassOverlay) {
		vec2 overlayUV = grassOverlayUV(e, info, c, h.bary);
		vec4 overlay = sampleAlbedo(0u, overlayUV, lod);
		m.albedo.rgb = mix(m.albedo.rgb, overlay.rgb * m.tint, overlay.a);
		m.tint = vec3(1);
		if (overlay.a > 0.5) uv = overlayUV;
	} else if (hasSkinLayers(info)) {
		m.albedo = skinAlbedo(info, uv, m.albedo);
		m.tint = vec3(1);
	}
	if (tex == 0u) {
		m.normalTex = textureSize(pt_atlas_normal, 0).x == 1
			? unpackUnorm4x8(0xffff8080u) : textureLod(pt_atlas_normal, uv, 0.0);
		m.specularTex = textureSize(pt_atlas_specular, 0).x == 1
			? unpackUnorm4x8(0xff000a00u) : textureLod(pt_atlas_specular, uv, 0.0);
	} else {
		uint base = (tex - 1u) * 3u;
		m.normalTex = textureLod(pt_textures[nonuniformEXT(base + 1u)], uv, 0.0);
		m.specularTex = textureLod(pt_textures[nonuniformEXT(base + 2u)], uv, 0.0);
	}
	if (tex != 0u && isCrystalBeam(info)) {
		m.tint = vec3((h.prim & 1) == 0 ? h.bary.x + h.bary.y : h.bary.x);
	}
	if (tex != 0u && (info.y & (MATERIAL_PARTICLE | 2u)) == 2u) {
		m.albedo.rgb = mix(vec3(1, 0, 0), m.albedo.rgb * m.tint, 178.0 / 255.0);
		m.tint = vec3(1);
	}
	m.tbn = mat3(T, B, ng);
	m.blockLight = tex == 0u && (info.y & MATERIAL_PARTICLE) == 0u ? int(info.y & 15u) : 0;
	m.layer = layerOf(info);
	m.flags = (info.y & (1u << 6)) != 0u ? PT_FLAG_EMISSIVE : 0;
	if (tex != 0u) m.flags |= PT_FLAG_ENTITY;
	materialKey = packUnorm4x8(vec4(m.albedo.rgb * m.tint, m.specularTex.r));
	dynamicSurface = e.packedUV == 0u;
	return pt_material(m);
}
