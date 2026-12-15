package com.legacyislands.worldgen;

import com.legacyislands.LegacyIslands;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.generator.NoiseFunction;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

/**
 * Rewrites a density function tree before Minecraft compiles it.
 *
 * <p>Every place that samples one of the vanilla climate noises is wrapped in an
 * {@link IslandDensityFunction}. Everything else (caves, ores, aquifers, surface rules, and any
 * change made by other mods or datapacks) is left exactly as it is, which keeps vanilla and modded
 * biomes and structures working normally.
 *
 * <p>Datapacks and mods that replace one of these noises with their own are supported as well: when a
 * climate slot of the noise router is driven by a single noise that is not the vanilla one, that
 * noise is wrapped instead.
 */
public final class IslandRewriteRule {
	/** Noises that decide the biome temperature and humidity. */
	private static final Set<ResourceKey<NormalNoise>> CLIMATE_NOISES = Set.of(Noises.TEMPERATURE, Noises.VEGETATION);

	private static final Set<ResourceKey<NormalNoise>> VANILLA_NOISES = Set.of(
		Noises.CONTINENTALNESS, Noises.TEMPERATURE, Noises.VEGETATION, Noises.EROSION, Noises.RIDGE);

	private final IslandLayout layout;
	/** Replacement noises found in the noise router, with the mode they need. */
	private final Map<ResourceKey<NormalNoise>, IslandDensityFunction.Mode> replacements = new HashMap<>();

	public IslandRewriteRule(IslandLayout layout, NoiseRouter router) {
		this.layout = layout;
		findReplacement(router.continents(), IslandDensityFunction.Mode.CONTINENTS);
		findReplacement(router.temperature(), IslandDensityFunction.Mode.CLIMATE);
		findReplacement(router.vegetation(), IslandDensityFunction.Mode.CLIMATE);
		findReplacement(router.erosion(), IslandDensityFunction.Mode.EROSION);
		findReplacement(router.ridges(), IslandDensityFunction.Mode.RIDGES);
	}

	/** Rewrites one function. Thread safe: every call uses its own pass and memo table. */
	public DensityFunction rewrite(DensityFunction function) {
		return new Pass().rewrite(function);
	}

	/** Remembers the noise of a router slot when it is a single noise other than the vanilla one. */
	private void findReplacement(DensityFunction slot, IslandDensityFunction.Mode mode) {
		Set<ResourceKey<NormalNoise>> found = new HashSet<>();
		boolean[] unnamed = {false};
		Set<DensityFunction> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		new DfRewriteRule() {
			@Override
			public DensityFunction rewrite(DensityFunction function) {
				DensityFunction resolved = DfRewriteRule.INLINE_REFERENCE.rewrite(function);
				if (resolved != function) {
					return rewrite(resolved);
				}
				if (!seen.add(function)) {
					return function;
				}
				if (function instanceof NoiseFunction noise) {
					noise.noise().unwrapKey().ifPresentOrElse(found::add, () -> unnamed[0] = true);
					return function;
				}
				return function.rewriteChildren(this);
			}
		}.rewrite(slot);
		if (found.stream().anyMatch(VANILLA_NOISES::contains)) {
			return;
		}
		if (found.size() == 1 && !unnamed[0]) {
			replacements.putIfAbsent(found.iterator().next(), mode);
		} else if (!found.isEmpty() || unnamed[0]) {
			// Several noises mixed together cannot be moved apart safely, so they are left alone.
			LegacyIslands.LOGGER.warn("The {} terrain of this world comes from custom noises, islands may not shape it", mode);
		}
	}

	private final class Pass implements DfRewriteRule {
		// Shared sub-trees are rewritten only once, which keeps the result small and fast to compile.
		private final Map<DensityFunction, DensityFunction> done = new IdentityHashMap<>();

		@Override
		public DensityFunction rewrite(DensityFunction function) {
			DensityFunction cached = done.get(function);
			if (cached != null) {
				return cached;
			}
			DensityFunction result = rewriteUncached(function);
			done.put(function, result);
			return result;
		}

		private DensityFunction rewriteUncached(DensityFunction function) {
			// Follow references such as "minecraft:overworld/continents" to their actual definition.
			DensityFunction resolved = DfRewriteRule.INLINE_REFERENCE.rewrite(function);
			if (resolved != function) {
				return rewrite(resolved);
			}
			if (function instanceof IslandDensityFunction) {
				return function;
			}
			if (function instanceof NoiseFunction noise) {
				Holder<NormalNoise> holder = noise.noise();
				if (holder.is(Noises.CONTINENTALNESS)) {
					return new IslandDensityFunction(noise, layout, IslandDensityFunction.Mode.CONTINENTS);
				}
				for (ResourceKey<NormalNoise> key : CLIMATE_NOISES) {
					if (holder.is(key)) {
						return new IslandDensityFunction(noise, layout, IslandDensityFunction.Mode.CLIMATE);
					}
				}
				if (holder.is(Noises.EROSION)) {
					return new IslandDensityFunction(noise, layout, IslandDensityFunction.Mode.EROSION);
				}
				if (holder.is(Noises.RIDGE)) {
					return new IslandDensityFunction(noise, layout, IslandDensityFunction.Mode.RIDGES);
				}
				IslandDensityFunction.Mode mode = holder.unwrapKey().map(replacements::get).orElse(null);
				return mode != null ? new IslandDensityFunction(noise, layout, mode) : noise;
			}
			return function.rewriteChildren(this);
		}
	}
}
