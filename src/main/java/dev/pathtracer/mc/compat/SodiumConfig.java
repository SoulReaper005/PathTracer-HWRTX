package dev.pathtracer.mc.compat;

import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;

/** Sodium replaces the vanilla video settings, where VideoSettingsScreenMixin adds our controls; this page opens them. */
public final class SodiumConfig implements ConfigEntryPoint {
	@Override
	public void registerConfigLate(ConfigBuilder builder) {
		builder.registerOwnModOptions().addPage(builder.createExternalPage()
				.setName(Component.translatable("pathtracer.graphics"))
				.setScreenConsumer(parent -> {
					Minecraft client = Minecraft.getInstance();
					client.gui.setScreen(new VideoSettingsScreen(parent, client, client.options));
				}));
	}
}
