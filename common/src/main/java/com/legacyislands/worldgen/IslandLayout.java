package com.legacyislands.worldgen;

import com.legacyislands.config.IslandSettings;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

/**
 * Decides where islands are and what the terrain looks like around them.
 *
 * <p>Every island is a square piece of normal Minecraft terrain whose edges drop into the sea, like
 * the limited worlds of the old console editions. All islands have the same size.
 *
 * <p>Islands sit on an endless grid, one island per cell, and each island is nudged a little away
 * from the centre of its cell. The grid spacing and the size of that random nudge are calculated
 * from the settings so that the open water between an island and each of its neighbours always
 * stays between the configured minimum and maximum distance, coast wobble included. Because the
 * layout is a pure function of the cell coordinates and the seed, any position can be answered
 * instantly without storing anything.
 *
 * <p>Each island gets two random climate offsets. One is used on the island itself, so every island
 * samples a different part of the vanilla biome layout, as if it was a small world of its own. The
 * other is used for the sea around it, so the ocean biomes around each island are random as well.
 */
public final class IslandLayout {
	// Continentalness values (vanilla scale) used to shape the coast.
	/** Value at the shoreline; vanilla places beaches around it. */
	static final float SHORE = -0.12F;
	/** Range used for island interiors, from near-inland to far-inland terrain. */
	static final float LAND_MIN = -0.1F;
	static final float LAND_MAX = 0.8F;
	/** Range used for the open sea: from deep ocean up to regular ocean, never shallow enough for land. */
	static final float SEA_MIN = -1.0F;
	static final float SEA_MAX = -0.3F;
	/** Vanilla places mushroom fields below this value. */
	private static final float MUSHROOM_THRESHOLD = -1.05F;

	/** Climate offsets are picked in [-CLIMATE_SHIFT, CLIMATE_SHIFT] blocks. */
	private static final int CLIMATE_SHIFT = 1_000_000;

	private final long seed;
	/** Half of the island width, in blocks. */
	private final double halfSize;
	private final double roughness;
	/** Largest possible half width once the coast wobble is applied. */
	private final double footprint;
	/** Distance between the centres of two neighbouring grid cells. */
	private final double spacing;
	/** Largest random nudge of an island away from its cell centre, on each axis. */
	private final double jitter;
	/** Width of the underwater slope outside the coast. */
	private final double ramp;
	/** Distance over which the terrain rises from the beach to the interior. */
	private final double inland;
	/** Half of the minimum distance; mushroom fields fade out within this much water of a coast. */
	private final double border;
	private final SimplexNoise coastNoise;
	/** The island looked up last. Neighbouring positions almost always ask for the same one. */
	private volatile Island lastIsland;

	public IslandLayout(long seed, IslandSettings settings) {
		IslandSettings values = settings.copy();
		this.seed = seed;
		this.halfSize = values.islandSizeChunks * 8.0;
		this.roughness = values.coastRoughness / 100.0;
		this.footprint = halfSize * (1.0 + roughness);
		this.border = values.minDistance / 2.0;

		// Water between two neighbours ranges from (spacing - 2 * footprint - 2 * jitter), when both
		// coasts bulge out and the islands lean towards each other, up to
		// (spacing - 2 * innermost coast + 2 * jitter) in the opposite case. Solving both ends for
		// the configured minimum and maximum gives the jitter and the spacing.
		double innermost = halfSize * (1.0 - roughness);
		double wobble = footprint - innermost;
		this.jitter = Math.max(0.0, (values.maxDistance - values.minDistance - 2.0 * wobble) / 4.0);
		this.spacing = values.minDistance + 2.0 * footprint + 2.0 * jitter;

		// Steep, Legacy style edges. The slope always ends before the halfway point to the neighbour.
		this.ramp = Math.min(Math.max(halfSize * 0.08, 12.0), Math.max(4.0, border));
		this.inland = Math.min(Math.max(halfSize * 0.05, 6.0), 64.0);
		this.coastNoise = new SimplexNoise(new XoroshiroRandomSource(seed ^ 0x4C65676163794973L));
	}

	/**
	 * A single island.
	 *
	 * @param cellX     grid cell the island belongs to
	 * @param shiftX    climate offset used on the island itself
	 * @param seaShiftX climate offset used for the ocean around the island
	 */
	public record Island(
		int cellX, int cellZ, double x, double z,
		int shiftX, int shiftZ, int seaShiftX, int seaShiftZ, double noiseX, double noiseZ
	) {
	}

	// ------------------------------------------------------------------------------------------
	// Queries used while generating terrain. These run very often, so they are kept cheap.
	// ------------------------------------------------------------------------------------------

	/**
	 * Returns the island that "owns" a position: the one whose square is closest. Inside an island
	 * and around its coast that is always the island itself.
	 */
	public Island ownerAt(int x, int z) {
		// The nudge is smaller than half a cell, so the closest island is in this cell or a neighbour.
		int baseX = (int) Math.round(x / spacing);
		int baseZ = (int) Math.round(z / spacing);
		Island cached = lastIsland;

		int bestX = baseX;
		int bestZ = baseZ;
		double bestDistance = Double.MAX_VALUE;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				int cellX = baseX + dx;
				int cellZ = baseZ + dz;
				double distance = Math.max(Math.abs(x - centerX(cellX, cellZ)), Math.abs(z - centerZ(cellX, cellZ)));
				if (distance < bestDistance) {
					bestDistance = distance;
					bestX = cellX;
					bestZ = cellZ;
				}
			}
		}

		if (cached != null && cached.cellX == bestX && cached.cellZ == bestZ) {
			return cached;
		}
		Island island = createIsland(bestX, bestZ);
		lastIsland = island;
		return island;
	}

	/**
	 * True when a position belongs to the island itself (land, beach or the underwater slope right
	 * next to it), false when it is open sea. Used to choose between the land and sea climate.
	 */
	public boolean isIslandSide(Island owner, int x, int z) {
		return edgeDistance(owner, x, z) > -ramp;
	}

	/**
	 * Computes the final continentalness for a position.
	 *
	 * @param owner   the island that owns this position
	 * @param shifted vanilla continentalness sampled with the owner's land climate offset
	 * @param global  vanilla continentalness sampled without any offset
	 */
	public float continentalness(int x, int z, Island owner, float shifted, float global) {
		// Open sea follows the unshifted vanilla noise so the sea floor stays continuous, but it is
		// squeezed into the ocean range so no land can ever rise between islands.
		float sea = remap(global, MUSHROOM_THRESHOLD, 0.6F, SEA_MIN, SEA_MAX);

		// Only the owner can reach this position: neighbours are always at least the minimum
		// distance away, and the slope ends before the halfway point.
		double edge = edgeDistance(owner, x, z);
		if (edge >= 0.0) {
			// Inside: normal terrain that quickly reaches its full height away from the edge.
			float land = remap(shifted, -0.8F, 0.8F, LAND_MIN, LAND_MAX);
			return lerp(smooth(edge / inland), SHORE, land);
		}
		if (-edge < ramp) {
			// Outside: a steep slope from the beach down to the sea floor.
			return lerp(smooth(-edge / ramp), SHORE, sea);
		}

		// Vanilla mushroom fields still appear in the open sea, but fade out before they could
		// come close enough to connect to an island.
		if (global < MUSHROOM_THRESHOLD) {
			float weight = smooth((-edge - border) / border);
			return lerp(weight, sea, global);
		}
		return sea;
	}

	// ------------------------------------------------------------------------------------------
	// Island geometry.
	// ------------------------------------------------------------------------------------------

	/** Distance from the coastline: positive inside the island, negative outside. */
	private double edgeDistance(Island island, int x, int z) {
		return coastHalfSize(island, x, z) - Math.max(Math.abs(x - island.x), Math.abs(z - island.z));
	}

	/** Half width of the island at this point of its coast. A little noise keeps edges from looking ruler straight. */
	private double coastHalfSize(Island island, int x, int z) {
		if (roughness <= 0.0) {
			return halfSize;
		}
		// Long gentle bends along each side, plus small bays and a little fine detail.
		// The weights add up to 1, so the coast never goes past the island's footprint.
		double localX = (x - island.x) / halfSize;
		double localZ = (z - island.z) / halfSize;
		double broad = coastNoise.get(localX * 1.5 + island.noiseX, localZ * 1.5 + island.noiseZ);
		double bays = coastNoise.get(localX * 5.0 + island.noiseZ, localZ * 5.0 + island.noiseX);
		double detail = coastNoise.get(x / 24.0 + island.noiseZ, z / 24.0 + island.noiseX);
		return halfSize * (1.0 + roughness * (0.55 * broad + 0.3 * bays + 0.15 * detail));
	}

	/** Island centre on the X axis. The island at the world origin is never nudged, so players spawn on it. */
	private double centerX(int cellX, int cellZ) {
		return cellX * spacing + nudge(cellX, cellZ, 0x51ED2701L);
	}

	private double centerZ(int cellX, int cellZ) {
		return cellZ * spacing + nudge(cellX, cellZ, 0x7A3C9E15L);
	}

	private double nudge(int cellX, int cellZ, long salt) {
		if (cellX == 0 && cellZ == 0) {
			return 0.0;
		}
		return (unit(hash(cellX, cellZ, salt)) * 2.0 - 1.0) * jitter;
	}

	private Island createIsland(int cellX, int cellZ) {
		return new Island(
			cellX, cellZ, centerX(cellX, cellZ), centerZ(cellX, cellZ),
			climateShift(cellX, cellZ, 1), climateShift(cellX, cellZ, 2),
			climateShift(cellX, cellZ, 3), climateShift(cellX, cellZ, 4),
			unit(hash(cellX, cellZ, 5)) * 4096.0, unit(hash(cellX, cellZ, 6)) * 4096.0
		);
	}

	private int climateShift(int cellX, int cellZ, long salt) {
		return (int) Math.floorMod(hash(cellX, cellZ, salt), 2L * CLIMATE_SHIFT + 1) - CLIMATE_SHIFT;
	}

	// ------------------------------------------------------------------------------------------
	// Small math helpers.
	// ------------------------------------------------------------------------------------------

	/** Deterministic 64 bit hash of a cell, mixed with the world seed (SplitMix64 finaliser). */
	private long hash(int cellX, int cellZ, long salt) {
		long h = seed ^ (cellX * 0x9E3779B97F4A7C15L) ^ (cellZ * 0xC2B2AE3D27D4EB4FL) ^ (salt * 0x165667B19E3779F9L);
		h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
		h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
		return h ^ (h >>> 31);
	}

	/** Maps a hash to [0, 1). */
	private static double unit(long hash) {
		return (hash >>> 11) * 0x1.0p-53;
	}

	private static float smooth(double t) {
		float v = (float) Math.max(0.0, Math.min(1.0, t));
		return v * v * (3.0F - 2.0F * v);
	}

	private static float lerp(float t, float from, float to) {
		return from + (to - from) * t;
	}

	private static float remap(float value, float fromMin, float fromMax, float toMin, float toMax) {
		float t = Math.max(0.0F, Math.min(1.0F, (value - fromMin) / (fromMax - fromMin)));
		return toMin + (toMax - toMin) * t;
	}
}
