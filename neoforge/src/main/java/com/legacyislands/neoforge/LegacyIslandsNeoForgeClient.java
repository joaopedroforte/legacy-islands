package com.legacyislands.neoforge;

import com.legacyislands.client.IslandsConfigScreen;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * Client-only setup: makes the "Config" button in NeoForge's mod list open the settings screen.
 */
final class LegacyIslandsNeoForgeClient {
	private LegacyIslandsNeoForgeClient() {
	}

	static void registerConfigScreen(ModContainer container) {
		container.registerExtensionPoint(IConfigScreenFactory.class, (modContainer, parent) -> new IslandsConfigScreen(parent));
	}
}
