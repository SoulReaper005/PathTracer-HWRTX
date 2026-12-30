package dev.pathtracer.mc.world;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.concurrent.ConcurrentHashMap;

public final class LightColors {
	private LightColors() {}

	private static final ConcurrentHashMap<BlockState, Integer> CACHE = new ConcurrentHashMap<>();

	public static int of(BlockState state) {
		return CACHE.computeIfAbsent(state, LightColors::find);
	}

	private static int find(BlockState state) {
		// Vaults and trial spawners
		if (state.getValueOrElse(BlockStateProperties.OMINOUS, false)) return 0x4FD8FF;
		return byId(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath());
	}

	private static int byId(String id) {
		if (id.contains("soul")) return 0x4FD8FF;
		if (id.contains("redstone_lamp")) return 0xFFB464;
		if (id.contains("redstone")) return 0xFF3020;
		if (id.contains("copper_bulb")) return 0xFF8C3C;
		if (id.contains("copper") && (id.contains("torch") || id.contains("lantern"))) return 0x6FFFB0;
		if (id.contains("amethyst")) return 0xB080FF;
		if (id.contains("end_rod") || id.contains("sea_lantern") || id.contains("beacon") || id.contains("conduit")) return 0xE8F4FF;
		if (id.contains("crying_obsidian") || id.contains("respawn_anchor") || id.contains("portal")) return 0x9040FF;
		if (id.contains("sculk")) return 0x30C0C0;
		if (id.contains("lava") || id.contains("magma")) return 0xFF6A1A;
		// VOLT remaps colors with full red, so the ones below that should keep their own hue have less.
		if (id.contains("ochre_froglight")) return 0xFAD878;
		if (id.contains("verdant_froglight")) return 0xC8F0B4;
		if (id.contains("pearlescent_froglight")) return 0xF4C8EC;
		if (id.contains("sea_pickle")) return 0xB8F0C8;
		if (id.contains("cave_vines")) return 0xF8B048;
		if (id.contains("furnace") || id.contains("smoker") || id.contains("vault") || id.contains("trial_spawner")) return 0xFFA050;
		if (id.contains("fire") || id.contains("torch") || id.contains("lantern") || id.contains("campfire") || id.contains("candle"))
			return 0xFFA050;
		if (id.contains("glowstone") || id.contains("shroomlight") || id.contains("froglight") || id.contains("jack_o_lantern"))
			return 0xFFD090;
		return 0xFFE0B0;
	}
}
