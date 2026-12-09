package com.legacyislands.neoforge;

import com.legacyislands.LegacyIslands;
import com.legacyislands.config.LegacyIslandsConfig;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;

/**
 * NeoForge entry point. NeoForge loads the mod's data and assets on its own, and world generation
 * is handled by the shared mixins, so only the config file and the settings screen are set up here.
 */
@Mod(LegacyIslands.MOD_ID)
public final class LegacyIslandsNeoForge {
	public LegacyIslandsNeoForge(ModContainer container, Dist dist) {
		LegacyIslandsConfig.init(FMLPaths.CONFIGDIR.get());
		if (dist.isClient()) {
			// Kept in a separate class so dedicated servers never load client code.
			LegacyIslandsNeoForgeClient.registerConfigScreen(container);
		}
	}
}
