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
 * Wraps one of the vanilla climate noises.
 *
 * <p>The wrapped noise is always sampled with the climate offset of the island that owns the
 * position, which gives every island its own independent biome layout. When {@code continents}
 * is true the result is additionally reshaped by {@link IslandLayout#continentalness} so that
 * land only exists on islands.
 *
 * <p>Instances are created at runtime by {@link IslandRewriteRule} and are never saved to disk,
 * so this function has no codec.
 */
public record IslandDensityFunction(DensityFunction input, IslandLayout layout, boolean continents) implements DensityFunction {
	@Override
	public DensitySampler compileSampler(DensityFunction.CompileContext context) {
		return new Sampler(input.compileSampler(context), layout, continents);
	}

	@Override
	public DensityFunction rewriteChildren(DfRewriteRule rule) {
		DensityFunction rewritten = rule.rewrite(input);
		return rewritten == input ? this : new IslandDensityFunction(rewritten, layout, continents);
	}

	@Override
	public Interval range() {
		if (!continents) {
			return input.range();
		}
		// Ocean keeps the low end of the vanilla noise, land never goes above LAND_MAX.
		return Interval.of(Math.min(input.range().min(), IslandLayout.OCEAN), IslandLayout.LAND_MAX);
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

	private record Sampler(DensitySampler input, IslandLayout layout, boolean continents) implements DensitySampler {
		@Override
		public float sampleValue(SamplerContext context, int x, int y, int z) {
			IslandLayout.Island owner = layout.ownerAt(x, z);
			float shifted = input.sampleValue(context, x + owner.shiftX(), y, z + owner.shiftZ());
			if (!continents) {
				return shifted;
			}
			float global = input.sampleValue(context, x, y, z);
			return layout.continentalness(x, z, owner, shifted, global);
		}

		@Override
		public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
			int sizeX = volume.sizeX();
			int sizeY = volume.sizeY();
			int sizeZ = volume.sizeZ();

			// Find the owner of every column. Most volumes lie completely inside one island area.
			IslandLayout.Island[] owners = new IslandLayout.Island[sizeX * sizeZ];
			boolean singleOwner = true;
			for (int z = 0; z < sizeZ; z++) {
				for (int x = 0; x < sizeX; x++) {
					IslandLayout.Island owner = layout.ownerAt(volume.blockX(x), volume.blockZ(z));
					owners[x + z * sizeX] = owner;
					singleOwner &= owner == owners[0];
				}
			}

			if (singleOwner) {
				// Fast path: sample the whole volume at once, moved by the owner's offset.
				IslandLayout.Island owner = owners[0];
				DensityVolume shifted = new DensityVolume(
					sizeX, sizeY, sizeZ,
					volume.minBlockX() + owner.shiftX(), volume.minBlockY(), volume.minBlockZ() + owner.shiftZ(),
					volume.stepBlockX(), volume.stepBlockY(), volume.stepBlockZ()
				);
				input.sampleVolume(context, output, shifted);
			} else {
				// Volume crosses an ownership border (only happens in open water): sample point by point.
				for (int z = 0; z < sizeZ; z++) {
					for (int x = 0; x < sizeX; x++) {
						IslandLayout.Island owner = owners[x + z * sizeX];
						int blockX = volume.blockX(x) + owner.shiftX();
						int blockZ = volume.blockZ(z) + owner.shiftZ();
						for (int y = 0; y < sizeY; y++) {
							output.set(volume.indexUnchecked(x, y, z), input.sampleValue(context, blockX, volume.blockY(y), blockZ));
						}
					}
				}
			}

			if (!continents) {
				return;
			}

			// Continentalness also needs the unshifted noise for the open ocean.
			try (ScopedDensityBuffer global = context.acquireBuffer(volume)) {
				input.sampleVolume(context, global, volume);
				for (int z = 0; z < sizeZ; z++) {
					int blockZ = volume.blockZ(z);
					for (int x = 0; x < sizeX; x++) {
						int blockX = volume.blockX(x);
						IslandLayout.Island owner = owners[x + z * sizeX];
						for (int y = 0; y < sizeY; y++) {
							int index = volume.indexUnchecked(x, y, z);
							output.set(index, layout.continentalness(blockX, blockZ, owner, output.get(index), global.get(index)));
						}
					}
				}
			}
		}
	}
}
