vec3 pt_tonemap(vec3 hdr) {
	if (pt.params.z == 1.0) {
		float shadow = 1.0 / (1.0 + 40.0 * max(pt_luminance(hdr), 0.0));
		hdr *= 1.0 + 6.0 * NETHER_SHADOW_LIFT * shadow * shadow;
	} else if (pt.params.z == 0.0) {
		// ACES 2.0 maps light this dim to almost black. The square root lifts the dimmest light most, so it fades out smoothly.
		float shadow = 1.0 / (1.0 + 100.0 * max(pt_luminance(hdr), 0.0));
		// More of it would reverse the brightness order of dim areas, so higher settings only raise the first term.
		float toe = 0.25 * min(float(SHADOW_LIFT), 1.0) / sqrt(max(pt_luminance(hdr), 1e-7));
		hdr *= 1.0 + shadow * shadow * (8.0 * SHADOW_LIFT + toe);
	}
	return pt_aces2_srgb(hdr * EXPOSURE);
}
