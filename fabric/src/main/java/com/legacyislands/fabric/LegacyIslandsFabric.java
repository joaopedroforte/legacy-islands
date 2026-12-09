package com.legacyislands.fabric;

import com.legacyislands.config.LegacyIslandsConfig;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Fabric entry point. World generation itself is handled by the shared mixins, so the only
 * thing to do here is load the config file.
 */
public final class LegacyIslandsFabric implements ModInitializer {
	@Override
	public void onInitialize() {
		LegacyIslandsConfig.init(FabricLoader.getInstance().getConfigDir());
	}
}
