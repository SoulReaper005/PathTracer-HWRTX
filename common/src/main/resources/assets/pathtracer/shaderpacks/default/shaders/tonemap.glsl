vec3 pt_tonemap(vec3 hdr) {
	if (pt.params.z == 1.0) {
		float shadow = 1.0 / (1.0 + 40.0 * max(pt_luminance(hdr), 0.0));
		hdr *= 1.0 + 6.0 * NETHER_SHADOW_LIFT * shadow * shadow;
	} else if (pt.params.z == 0.0) {
		// ACES 2.0 maps light this dim to almost black. Scaling it keeps unlit areas black.
		float shadow = 1.0 / (1.0 + 100.0 * max(pt_luminance(hdr), 0.0));
		hdr *= 1.0 + 8.0 * SHADOW_LIFT * shadow * shadow;
	}
	return pt_aces2_srgb(hdr * EXPOSURE);
}
