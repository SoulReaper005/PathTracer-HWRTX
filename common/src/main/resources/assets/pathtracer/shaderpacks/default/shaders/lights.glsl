#define PT_BLOCK_LIGHT_BOUNDED_RANGE

#define PT_AMBIENT_LIGHT

vec3 pt_ambient_light() {
	if (pt.params.z == 1.0) return pt_srgb_to_linear(pt.ambientLight.rgb) * NETHER_AMBIENT;
	// A faint fill, so that cave pockets that light does not reach are not pure black.
	return vec3(pt.params.z == 0.0 && SHADOW_LIFT > 0.0 ? 0.006 : 0.0);
}

vec3 pt_block_light(vec3 color, float level, float d) {
	float range = level + 1.0;
	if (d >= range) return vec3(0.0);
	float x = d / range;
	float window = 1.0 - x * x * x * x;
	window *= window;
	return color * (BLOCK_LIGHT_INTENSITY * level / 15.0) * window / (d * d + 0.25);
}
