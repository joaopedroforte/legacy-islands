package com.legacyislands.worldgen;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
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
 */
public final class IslandRewriteRule {
	/** Noises that decide the biome temperature and humidity. */
	private static final Set<ResourceKey<NormalNoise>> CLIMATE_NOISES = Set.of(Noises.TEMPERATURE, Noises.VEGETATION);
	/** Noises that shape the terrain together with continentalness. */
	private static final Set<ResourceKey<NormalNoise>> TERRAIN_NOISES = Set.of(Noises.EROSION, Noises.RIDGE);

	private final IslandLayout layout;

	public IslandRewriteRule(IslandLayout layout) {
		this.layout = layout;
	}

	/** Rewrites one function. Thread safe: every call uses its own pass and memo table. */
	public DensityFunction rewrite(DensityFunction function) {
		return new Pass().rewrite(function);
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
				for (ResourceKey<NormalNoise> key : TERRAIN_NOISES) {
					if (holder.is(key)) {
						return new IslandDensityFunction(noise, layout, IslandDensityFunction.Mode.TERRAIN);
					}
				}
				return noise;
			}
			return function.rewriteChildren(this);
		}
	}
}
