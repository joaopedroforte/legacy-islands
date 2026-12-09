package com.legacyislands.worldgen;

import com.mojang.serialization.MapCodec;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;

/**
 * Wraps one of the vanilla climate or terrain noises. On an island the noise is sampled with the
 * island's own offset; in the water it is sampled without any offset, so the sea is one continuous
 * vanilla ocean. Terrain noises are blended between the two near the coast.
 *
 * <p>Instances are created at runtime by {@link IslandRewriteRule} and are never saved to disk,
 * so this function has no codec.
 */
public record IslandDensityFunction(DensityFunction input, IslandLayout layout, Mode mode) implements DensityFunction {
	public enum Mode {
		/** Continentalness: reshaped so land only exists on islands. */
		CONTINENTS,
		/** Temperature and humidity: island value on land, shared sea value in the water. */
		CLIMATE,
		/** Erosion: island value on land, fading into the sea value under the water. */
		EROSION,
		/** Ridges: island value on land, fading into the sea value under the water. */
		RIDGES
	}

	@Override
	public DensitySampler compileSampler(DensityFunction.CompileContext context) {
		return new Sampler(input.compileSampler(context), layout, mode);
	}

	@Override
	public DensityFunction rewriteChildren(DfRewriteRule rule) {
		DensityFunction rewritten = rule.rewrite(input);
		return rewritten == input ? this : new IslandDensityFunction(rewritten, layout, mode);
	}

	@Override
	public Interval range() {
		if (mode != Mode.CONTINENTS) {
			// A pick or blend of two values of the same noise stays within that noise's range.
			return input.range();
		}
		// Mushroom fields keep the low end of the vanilla noise, land never goes above LAND_MAX.
		return Interval.of(Math.min(input.range().min(), IslandLayout.SEA_MIN), IslandLayout.LAND_MAX);
	}

	@Override
	public @DensityFunction.Axes int domainAxes() {
		// The result always depends on the horizontal position because of the island layout.
		return input.domainAxes() | AXIS_X | AXIS_Z;
	}

	@Override
	public MapCodec<? extends DensityFunction> codec() {
		throw new UnsupportedOperationException("Legacy Islands density functions are created at runtime and are never encoded");
	}

	private record Sampler(DensitySampler input, IslandLayout layout, Mode mode) implements DensitySampler {
		private float combine(IslandLayout.Spot spot, float island, float sea) {
			return switch (mode) {
				case CONTINENTS -> layout.continentalness(spot, island, sea);
				case CLIMATE -> layout.climate(spot, island, sea);
				case EROSION -> layout.erosion(spot, island, sea);
				case RIDGES -> layout.ridges(spot, island, sea);
			};
		}

		private boolean usesIsland(IslandLayout.Spot spot) {
			return layout.usesIsland(spot, mode == Mode.EROSION || mode == Mode.RIDGES);
		}

		@Override
		public float sampleValue(SamplerContext context, int x, int y, int z) {
			IslandLayout.Spot spot = layout.spotAt(x, z);
			float island = 0.0F;
			float sea = 0.0F;
			if (usesIsland(spot)) {
				island = input.sampleValue(context, x + spot.owner().shiftX(), y, z + spot.owner().shiftZ());
			}
			if (layout.usesSea(spot)) {
				sea = input.sampleValue(context, x, y, z);
			}
			return combine(spot, island, sea);
		}

		@Override
		public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
			int sizeX = volume.sizeX();
			int sizeY = volume.sizeY();
			int sizeZ = volume.sizeZ();

			// Look at every column first: most volumes are entirely on one island or entirely at sea.
			IslandLayout.Spot[] spots = new IslandLayout.Spot[sizeX * sizeZ];
			IslandLayout.Island shared = null;
			boolean anyIsland = false;
			boolean anySea = false;
			boolean oneIsland = true;
			for (int z = 0; z < sizeZ; z++) {
				for (int x = 0; x < sizeX; x++) {
					IslandLayout.Spot spot = layout.spotAt(volume.blockX(x), volume.blockZ(z));
					spots[x + z * sizeX] = spot;
					if (usesIsland(spot)) {
						if (anyIsland && spot.owner() != shared) {
							oneIsland = false;
						}
						shared = spot.owner();
						anyIsland = true;
					}
					anySea |= layout.usesSea(spot);
				}
			}

			if (!anySea && oneIsland) {
				// Entirely on one island: sample the whole volume at once, moved by its offset.
				sampleShifted(context, output, volume, shared);
				combineAll(output, output, volume, spots, true);
				return;
			}
			if (!anyIsland) {
				// Entirely at sea: the plain vanilla noise.
				input.sampleVolume(context, output, volume);
				combineAll(output, output, volume, spots, false);
				return;
			}

			// Near a coast: sample both and blend column by column.
			try (ScopedDensityBuffer island = context.acquireBuffer(volume)) {
				if (oneIsland) {
					sampleShifted(context, island, volume, shared);
				} else {
					for (int z = 0; z < sizeZ; z++) {
						for (int x = 0; x < sizeX; x++) {
							IslandLayout.Spot spot = spots[x + z * sizeX];
							if (!usesIsland(spot)) {
								continue;
							}
							int blockX = volume.blockX(x) + spot.owner().shiftX();
							int blockZ = volume.blockZ(z) + spot.owner().shiftZ();
							for (int y = 0; y < sizeY; y++) {
								island.set(volume.indexUnchecked(x, y, z), input.sampleValue(context, blockX, volume.blockY(y), blockZ));
							}
						}
					}
				}
				if (anySea) {
					input.sampleVolume(context, output, volume);
				}
				for (int z = 0; z < sizeZ; z++) {
					for (int x = 0; x < sizeX; x++) {
						IslandLayout.Spot spot = spots[x + z * sizeX];
						boolean useIsland = usesIsland(spot);
						boolean useSea = layout.usesSea(spot);
						for (int y = 0; y < sizeY; y++) {
							int index = volume.indexUnchecked(x, y, z);
							float islandValue = useIsland ? island.get(index) : 0.0F;
							float seaValue = useSea ? output.get(index) : 0.0F;
							output.set(index, combine(spot, islandValue, seaValue));
						}
					}
				}
			}
		}

		/** Samples the input over the volume, moved by an island's offset. */
		private void sampleShifted(SamplerContext context, DensityBuffer target, DensityVolume volume, IslandLayout.Island island) {
			DensityVolume shifted = new DensityVolume(
				volume.sizeX(), volume.sizeY(), volume.sizeZ(),
				volume.minBlockX() + island.shiftX(), volume.minBlockY(), volume.minBlockZ() + island.shiftZ(),
				volume.stepBlockX(), volume.stepBlockY(), volume.stepBlockZ()
			);
			input.sampleVolume(context, target, shifted);
		}

		/** Applies {@link #combine} in place when only one of the two values was sampled. */
		private void combineAll(DensityBuffer source, DensityBuffer output, DensityVolume volume, IslandLayout.Spot[] spots, boolean fromIsland) {
			int sizeX = volume.sizeX();
			for (int z = 0; z < volume.sizeZ(); z++) {
				for (int x = 0; x < sizeX; x++) {
					IslandLayout.Spot spot = spots[x + z * sizeX];
					for (int y = 0; y < volume.sizeY(); y++) {
						int index = volume.indexUnchecked(x, y, z);
						float value = source.get(index);
						output.set(index, fromIsland ? combine(spot, value, 0.0F) : combine(spot, 0.0F, value));
					}
				}
			}
		}
	}
}
