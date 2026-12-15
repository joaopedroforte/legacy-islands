package com.legacyislands.fabric;

import com.legacyislands.LegacyIslands;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackCompatibility;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.world.flag.FeatureFlagSet;

/**
 * Exposes the mod jar as an always-enabled built-in pack.
 *
 * <p>Fabric Loader on its own does not load the data and assets folders of mods (that is normally
 * done by Fabric API). Since this mod has no dependencies, it registers its own pack instead. The
 * same pack serves the noise settings of older island worlds on the server and the translations on
 * the client.
 */
public final class ModPackSource implements RepositorySource {
	public static final ModPackSource INSTANCE = new ModPackSource();

	private ModPackSource() {
	}

	@Override
	public void loadPacks(Consumer<Pack> result) {
		Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer(LegacyIslands.MOD_ID);
		if (mod.isEmpty()) {
			return;
		}

		// In a development environment classes and resources can live in separate folders,
		// so pick the root that actually contains the data folder.
		List<Path> roots = mod.get().getRootPaths();
		Path root = roots.stream().filter(path -> Files.isDirectory(path.resolve("data"))).findFirst().orElse(roots.getFirst());

		PackLocationInfo location = new PackLocationInfo(
			LegacyIslands.MOD_ID, Component.literal(LegacyIslands.MOD_NAME), PackSource.BUILT_IN, Optional.empty()
		);
		Pack.Metadata metadata = new Pack.Metadata(
			Component.literal("Legacy Islands world generation"), PackCompatibility.COMPATIBLE, FeatureFlagSet.of(), List.of()
		);
		// Required packs are always selected, so the data is available without any setup.
		PackSelectionConfig selection = new PackSelectionConfig(true, Pack.Position.TOP, false);
		result.accept(new Pack(location, new PathPackResources.PathResourcesSupplier(root), metadata, selection));
	}
}
