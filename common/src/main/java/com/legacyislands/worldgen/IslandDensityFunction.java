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
 * Wraps one of the vanilla climate noises and samples it with a per-island offset.
 *
 * <p>Instances are created at runtime by {@link IslandRewriteRule} and are never saved to disk,
 * so this function has no codec.
 */
public record IslandDensityFunction(DensityFunction input, IslandLayout layout, Mode mode) implements DensityFunction {
	public enum Mode {
		/** Continentalness: sampled with the island offset, then reshaped so land only exists on islands. */
		CONTINENTS,
		/** Erosion and ridges: always use the island offset, which keeps the sea floor continuous. */
		TERRAIN,
		/** Temperature and humidity: island offset on the island, a separate random offset in open sea. */
		CLIMATE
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
		/** Offset to use at a position, packed as two ints in one long to avoid allocations. */
		private long shiftAt(IslandLayout.Island owner, int x, int z) {
			if (mode == Mode.CLIMATE && !layout.isIslandSide(owner, x, z)) {
				return pack(owner.seaShiftX(), owner.seaShiftZ());
			}
			return pack(owner.shiftX(), owner.shiftZ());
		}

		@Override
		public float sampleValue(SamplerContext context, int x, int y, int z) {
			IslandLayout.Island owner = layout.ownerAt(x, z);
			long shift = shiftAt(owner, x, z);
			float shifted = input.sampleValue(context, x + shiftX(shift), y, z + shiftZ(shift));
			if (mode != Mode.CONTINENTS) {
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

			// Find the owner and offset of every column. Most volumes share a single offset.
			IslandLayout.Island[] owners = new IslandLayout.Island[sizeX * sizeZ];
			long[] shifts = new long[sizeX * sizeZ];
			boolean singleShift = true;
			for (int z = 0; z < sizeZ; z++) {
				for (int x = 0; x < sizeX; x++) {
					int column = x + z * sizeX;
					int blockX = volume.blockX(x);
					int blockZ = volume.blockZ(z);
					owners[column] = layout.ownerAt(blockX, blockZ);
					shifts[column] = shiftAt(owners[column], blockX, blockZ);
					singleShift &= shifts[column] == shifts[0];
				}
			}

			if (singleShift) {
				// Fast path: sample the whole volume at once, moved by the shared offset.
				DensityVolume shifted = new DensityVolume(
					sizeX, sizeY, sizeZ,
					volume.minBlockX() + shiftX(shifts[0]), volume.minBlockY(), volume.minBlockZ() + shiftZ(shifts[0]),
					volume.stepBlockX(), volume.stepBlockY(), volume.stepBlockZ()
				);
				input.sampleVolume(context, output, shifted);
			} else {
				// The volume crosses a border between two offsets: sample point by point.
				for (int z = 0; z < sizeZ; z++) {
					for (int x = 0; x < sizeX; x++) {
						long shift = shifts[x + z * sizeX];
						int blockX = volume.blockX(x) + shiftX(shift);
						int blockZ = volume.blockZ(z) + shiftZ(shift);
						for (int y = 0; y < sizeY; y++) {
							output.set(volume.indexUnchecked(x, y, z), input.sampleValue(context, blockX, volume.blockY(y), blockZ));
						}
					}
				}
			}

			if (mode != Mode.CONTINENTS) {
				return;
			}

			// Continentalness also needs the unshifted noise for the open sea.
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

		private static long pack(int x, int z) {
			return ((long) x << 32) | (z & 0xFFFFFFFFL);
		}

		private static int shiftX(long packed) {
			return (int) (packed >> 32);
		}

		private static int shiftZ(long packed) {
			return (int) packed;
		}
	}
}
