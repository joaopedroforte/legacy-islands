package com.legacyislands.worldgen;

import com.legacyislands.config.IslandKind;
import com.legacyislands.config.IslandSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

/**
 * Decides where islands are, how big they are and what the terrain looks like around them.
 *
 * <p>The world is split into large square regions. Each region is filled independently and
 * deterministically from the world seed, so any block position can be answered without knowing
 * anything about the rest of the world. Islands always keep a safety margin from the region
 * border, which guarantees the minimum distance between islands across regions too.
 *
 * <p>Inside a region, islands are placed by growing outwards from a first island: every new island
 * is put next to an existing one at a random distance between the configured minimum and maximum,
 * and is rejected if it would get too close to any other island. This fills the ocean evenly while
 * keeping every island within reach of at least one neighbour.
 *
 * <p>Each island also gets a random offset that is applied to the climate noises (temperature,
 * humidity, erosion and so on) inside its area. Because of that offset every island samples a
 * different part of the vanilla biome layout, as if it was a small world of its own.
 */
public final class IslandLayout {
	// Continentalness values (vanilla scale) used to shape the coast.
	/** Value at the shoreline; vanilla places beaches around it. */
	static final float SHORE = -0.12F;
	/** Value at the bottom of the underwater slope; anything below this is deep ocean. */
	static final float OCEAN = -0.5F;
	/** Range used for island interiors, from near-inland to far-inland terrain. */
	static final float LAND_MIN = -0.1F;
	static final float LAND_MAX = 0.8F;

	/** Side length of the lookup cells that every region is divided into. */
	private static final int BUCKET_SIZE = 512;
	/** Number of tries to place a new neighbour before an island is considered surrounded. */
	private static final int PLACEMENT_ATTEMPTS = 24;
	/** How many parents a pending island kind may try before it is replaced by a new roll. */
	private static final int PENDING_RETRIES = 64;
	/** Regions are cheap to rebuild, so the cache is simply cleared when it grows past this. */
	private static final int MAX_CACHED_REGIONS = 128;
	/** Climate offsets are picked in [-CLIMATE_SHIFT, CLIMATE_SHIFT] blocks. */
	private static final int CLIMATE_SHIFT = 1_000_000;

	private final long seed;
	private final IslandSettings settings;
	private final double roughness;
	/** Half of the minimum distance; islands keep this much water inside their own region. */
	private final double border;
	private final int regionSize;
	private final int bucketsPerSide;
	/** Radius of the smallest island that can actually be rolled with the current chances. */
	private final double smallestRadius;
	private final SimplexNoise coastNoise;
	private final ConcurrentHashMap<Long, Region> regions = new ConcurrentHashMap<>();
	private volatile Region lastRegion;

	public IslandLayout(long seed, IslandSettings settings) {
		this.seed = seed;
		this.settings = settings.copy();
		this.roughness = this.settings.coastRoughness / 100.0;
		this.border = this.settings.minDistance / 2.0;
		this.smallestRadius = smallestRollableRadius(this.settings);
		this.coastNoise = new SimplexNoise(new XoroshiroRandomSource(seed ^ 0x4C65676163794973L));

		// A region must comfortably fit the biggest possible island plus its surrounding water.
		int biggestChunks = Math.max(Math.max(this.settings.largeChunks, this.settings.mediumChunks),
			Math.max(this.settings.smallChunks, this.settings.tinyMaxChunks));
		double biggestFootprint = biggestChunks * 8.0 * (1.0 + roughness);
		double needed = 3.0 * (2.0 * biggestFootprint + 2.0 * border + this.settings.maxDistance);
		int size = Math.max(16384, (int) Math.ceil(needed));
		this.regionSize = (size + BUCKET_SIZE - 1) / BUCKET_SIZE * BUCKET_SIZE;
		this.bucketsPerSide = this.regionSize / BUCKET_SIZE;
	}

	/**
	 * A single island (or a reserved empty spot when {@code empty} is true).
	 *
	 * @param radius    average coast radius in blocks
	 * @param footprint largest possible coast radius once the coastline noise is applied
	 * @param ramp      width of the underwater slope outside the coast
	 * @param inland    distance over which the terrain rises from the beach to the interior
	 * @param shiftX    climate offset applied to every position owned by this island
	 */
	public record Island(
		double x, double z, double radius, double footprint, double ramp, double inland,
		int shiftX, int shiftZ, double noiseX, double noiseZ, boolean empty
	) {
	}

	/** The islands of one region plus precomputed lookup lists for each bucket. */
	private record Region(int rx, int rz, int minX, int minZ, Island[] islands, Island[][] owners, Island[][] influences) {
	}

	// ------------------------------------------------------------------------------------------
	// Queries used while generating terrain. These run very often, so they avoid allocations.
	// ------------------------------------------------------------------------------------------

	/**
	 * Returns the island that "owns" a position. Inside an island and around its coast that is
	 * always the island itself; in open water it is whichever island is relatively closest.
	 */
	public Island ownerAt(int x, int z) {
		Region region = regionAt(x, z);
		Island[] candidates = region.owners[bucketIndex(region, x, z)];
		Island best = candidates[0];
		double bestScore = Double.MAX_VALUE;
		for (Island island : candidates) {
			double dx = x - island.x;
			double dz = z - island.z;
			// Distance relative to the island size, so big islands claim more of the water around them.
			double score = (dx * dx + dz * dz) / (island.footprint * island.footprint);
			if (score < bestScore) {
				bestScore = score;
				best = island;
			}
		}
		return best;
	}

	/**
	 * Computes the final continentalness for a position.
	 *
	 * @param owner   the island that owns this position
	 * @param shifted vanilla continentalness sampled with the owner's climate offset
	 * @param global  vanilla continentalness sampled without any offset
	 */
	public float continentalness(int x, int z, Island owner, float shifted, float global) {
		// Open ocean follows the unshifted vanilla noise so the sea floor stays continuous everywhere.
		// Values below the threshold are kept, which preserves vanilla deep oceans and mushroom fields.
		float value = Math.min(global, OCEAN);

		Region region = regionAt(x, z);
		for (Island island : region.influences[bucketIndex(region, x, z)]) {
			double dx = x - island.x;
			double dz = z - island.z;
			double reach = island.footprint + island.ramp;
			double distanceSq = dx * dx + dz * dz;
			if (distanceSq > reach * reach) {
				continue;
			}

			// Positive inside the island, negative in the water around it.
			double edge = coastRadius(island, x, z) - Math.sqrt(distanceSq);
			float islandValue;
			if (edge >= 0.0) {
				float land = remap(island == owner ? shifted : 0.0F, -0.8F, 0.8F, LAND_MIN, LAND_MAX);
				islandValue = lerp(smooth(edge / island.inland), SHORE, land);
			} else {
				islandValue = lerp(smooth(-edge / island.ramp), SHORE, OCEAN);
			}
			value = Math.max(value, islandValue);
		}
		return value;
	}

	/** Radius of the coastline in the direction of the given position. */
	private double coastRadius(Island island, int x, int z) {
		if (roughness <= 0.0) {
			return island.radius;
		}
		// Island-sized bumps, smaller bays and headlands, and a little fine detail.
		// The weights add up to 1, so the coast never goes past the island's footprint.
		double localX = (x - island.x) / island.radius;
		double localZ = (z - island.z) / island.radius;
		double broad = coastNoise.get(localX * 1.2 + island.noiseX, localZ * 1.2 + island.noiseZ);
		double bays = coastNoise.get(localX * 3.5 + island.noiseZ, localZ * 3.5 + island.noiseX);
		double detail = coastNoise.get(x / 40.0 + island.noiseZ, z / 40.0 + island.noiseX);
		return island.radius * (1.0 + roughness * (0.55 * broad + 0.3 * bays + 0.15 * detail));
	}

	private Region regionAt(int x, int z) {
		int half = regionSize / 2;
		int rx = Math.floorDiv(x + half, regionSize);
		int rz = Math.floorDiv(z + half, regionSize);
		Region region = lastRegion;
		if (region != null && region.rx == rx && region.rz == rz) {
			return region;
		}
		if (regions.size() > MAX_CACHED_REGIONS) {
			regions.clear();
		}
		region = regions.computeIfAbsent(((long) rx << 32) ^ (rz & 0xFFFFFFFFL), key -> generateRegion(rx, rz));
		lastRegion = region;
		return region;
	}

	private int bucketIndex(Region region, int x, int z) {
		int bx = Math.min(bucketsPerSide - 1, Math.max(0, (x - region.minX) / BUCKET_SIZE));
		int bz = Math.min(bucketsPerSide - 1, Math.max(0, (z - region.minZ) / BUCKET_SIZE));
		return bx + bz * bucketsPerSide;
	}

	// ------------------------------------------------------------------------------------------
	// Region generation. Runs once per region, then the result is cached.
	// ------------------------------------------------------------------------------------------

	private Region generateRegion(int rx, int rz) {
		RandomSource random = new XoroshiroRandomSource(seed ^ (rx * 0x9E3779B97F4A7C15L) ^ (rz * 0xC2B2AE3D27D4EB4FL));
		double centerX = (double) rx * regionSize;
		double centerZ = (double) rz * regionSize;

		// The region at the world origin always starts with the spawn island, centred on 0,0.
		boolean spawnRegion = rx == 0 && rz == 0;
		IslandKind firstKind = spawnRegion ? settings.spawnIsland : rollKind(random);
		Island first = createIsland(firstKind, centerX, centerZ, radiusOf(firstKind, random), random);

		List<Island> islands = new ArrayList<>();
		List<Island> active = new ArrayList<>();
		islands.add(first);
		active.add(first);

		// Grow outwards until no island has room for another neighbour.
		// The rolled kind stays pending until a spot is found for it. Re-rolling after every failure
		// would favour small islands, because big ones fail more often, and the final mix would no
		// longer follow the configured chances.
		IslandKind pending = rollKind(random);
		int pendingFailures = 0;
		while (!active.isEmpty()) {
			int index = random.nextInt(active.size());
			Island parent = active.get(index);
			Island child = placeNeighbour(parent, pending, islands, centerX, centerZ, random);
			if (child != null) {
				islands.add(child);
				active.add(child);
				pending = rollKind(random);
				pendingFailures = 0;
				continue;
			}

			// An island stops spawning neighbours only when not even the smallest island fits next to it.
			if (placeNeighbour(parent, null, islands, centerX, centerZ, random) == null) {
				active.set(index, active.getLast());
				active.removeLast();
			}
			// The region is too crowded for this kind; give up on it and roll again.
			if (++pendingFailures > PENDING_RETRIES) {
				pending = rollKind(random);
				pendingFailures = 0;
			}
		}

		int minX = (int) centerX - regionSize / 2;
		int minZ = (int) centerZ - regionSize / 2;
		return buildLookup(rx, rz, minX, minZ, islands.toArray(Island[]::new));
	}

	/**
	 * Tries to put an island of the given kind next to {@code parent}, at a random gap between the
	 * minimum and maximum distance. A null kind only tests whether the smallest island would fit,
	 * and the returned island is not meant to be kept.
	 */
	private Island placeNeighbour(Island parent, IslandKind wanted, List<Island> islands, double centerX, double centerZ, RandomSource random) {
		double minGap = settings.minDistance;
		double gapRange = settings.maxDistance - settings.minDistance;

		for (int attempt = 0; attempt < PLACEMENT_ATTEMPTS; attempt++) {
			IslandKind kind = wanted == null ? IslandKind.TINY : wanted;
			double radius = wanted == null ? smallestRadius : radiusOf(kind, random);
			double footprint = radius * (1.0 + roughness);
			double gap = minGap + random.nextDouble() * gapRange;
			double angle = random.nextDouble() * Math.PI * 2.0;
			double distance = parent.footprint + gap + footprint;
			double x = parent.x + Math.cos(angle) * distance;
			double z = parent.z + Math.sin(angle) * distance;

			// Stay inside the region, leaving half of the minimum distance as water at the border.
			double limit = regionSize / 2.0 - footprint - border;
			if (Math.abs(x - centerX) > limit || Math.abs(z - centerZ) > limit) {
				continue;
			}
			if (hasRoom(x, z, footprint, islands, minGap)) {
				return createIsland(kind, x, z, radius, random);
			}
		}
		return null;
	}

	private static boolean hasRoom(double x, double z, double footprint, List<Island> islands, double minGap) {
		for (Island other : islands) {
			double required = other.footprint + footprint + minGap;
			double dx = x - other.x;
			double dz = z - other.z;
			if (dx * dx + dz * dz < required * required - 1.0) {
				return false;
			}
		}
		return true;
	}

	private Island createIsland(IslandKind kind, double x, double z, double radius, RandomSource random) {
		double footprint = radius * (1.0 + roughness);
		// The slope must end before the region border so neighbouring regions never cut it off.
		double ramp = clamp(radius * 0.4, 16.0, Math.max(16.0, border));
		double inland = clamp(radius * 0.3, 8.0, 384.0);
		int shiftX = random.nextInt(CLIMATE_SHIFT * 2 + 1) - CLIMATE_SHIFT;
		int shiftZ = random.nextInt(CLIMATE_SHIFT * 2 + 1) - CLIMATE_SHIFT;
		double noiseX = random.nextDouble() * 4096.0;
		double noiseZ = random.nextDouble() * 4096.0;
		return new Island(x, z, radius, footprint, ramp, inland, shiftX, shiftZ, noiseX, noiseZ, kind == IslandKind.NONE);
	}

	private IslandKind rollKind(RandomSource random) {
		int total = 0;
		for (IslandKind kind : IslandKind.values()) {
			total += settings.chanceOf(kind);
		}
		int roll = random.nextInt(total);
		for (IslandKind kind : IslandKind.values()) {
			roll -= settings.chanceOf(kind);
			if (roll < 0) {
				return kind;
			}
		}
		return IslandKind.SMALL;
	}

	private static double smallestRollableRadius(IslandSettings settings) {
		int chunks = Integer.MAX_VALUE;
		if (settings.tinyChance > 0) {
			chunks = Math.min(chunks, settings.tinyMinChunks);
		}
		if (settings.smallChance > 0 || settings.noneChance > 0) {
			chunks = Math.min(chunks, settings.smallChunks);
		}
		if (settings.mediumChance > 0) {
			chunks = Math.min(chunks, settings.mediumChunks);
		}
		if (settings.largeChance > 0) {
			chunks = Math.min(chunks, settings.largeChunks);
		}
		return chunks * 8.0;
	}

	/** Radius in blocks. Sizes in the config are full widths in chunks, so chunks * 16 / 2. */
	private double radiusOf(IslandKind kind, RandomSource random) {
		int chunks = switch (kind) {
			case TINY -> settings.tinyMinChunks + random.nextInt(settings.tinyMaxChunks - settings.tinyMinChunks + 1);
			case SMALL, NONE -> settings.smallChunks;
			case MEDIUM -> settings.mediumChunks;
			case LARGE -> settings.largeChunks;
		};
		return chunks * 8.0;
	}

	/**
	 * Precomputes, for every bucket of the region, which islands can own a position in it and
	 * which islands can change the terrain in it. Terrain queries then only look at a few islands.
	 */
	private Region buildLookup(int rx, int rz, int minX, int minZ, Island[] islands) {
		int count = bucketsPerSide * bucketsPerSide;
		Island[][] owners = new Island[count][];
		Island[][] influences = new Island[count][];
		double[] minScore = new double[islands.length];
		List<Island> list = new ArrayList<>();

		for (int bz = 0; bz < bucketsPerSide; bz++) {
			for (int bx = 0; bx < bucketsPerSide; bx++) {
				double x0 = minX + bx * BUCKET_SIZE;
				double z0 = minZ + bz * BUCKET_SIZE;
				double x1 = x0 + BUCKET_SIZE;
				double z1 = z0 + BUCKET_SIZE;

				// Owners: keep every island whose best case beats the best worst case.
				double bestWorst = Double.MAX_VALUE;
				for (int i = 0; i < islands.length; i++) {
					Island island = islands[i];
					double footprintSq = island.footprint * island.footprint;
					minScore[i] = nearestSq(island, x0, z0, x1, z1) / footprintSq;
					bestWorst = Math.min(bestWorst, farthestSq(island, x0, z0, x1, z1) / footprintSq);
				}
				list.clear();
				for (int i = 0; i < islands.length; i++) {
					if (minScore[i] <= bestWorst) {
						list.add(islands[i]);
					}
				}
				owners[bx + bz * bucketsPerSide] = list.toArray(Island[]::new);

				// Influences: real islands whose coast or underwater slope reaches into the bucket.
				list.clear();
				for (Island island : islands) {
					double reach = island.footprint + island.ramp;
					if (!island.empty && nearestSq(island, x0, z0, x1, z1) <= reach * reach) {
						list.add(island);
					}
				}
				influences[bx + bz * bucketsPerSide] = list.toArray(Island[]::new);
			}
		}
		return new Region(rx, rz, minX, minZ, islands, owners, influences);
	}

	private static double nearestSq(Island island, double x0, double z0, double x1, double z1) {
		double dx = Math.max(0.0, Math.max(x0 - island.x, island.x - x1));
		double dz = Math.max(0.0, Math.max(z0 - island.z, island.z - z1));
		return dx * dx + dz * dz;
	}

	private static double farthestSq(Island island, double x0, double z0, double x1, double z1) {
		double dx = Math.max(Math.abs(island.x - x0), Math.abs(island.x - x1));
		double dz = Math.max(Math.abs(island.z - z0), Math.abs(island.z - z1));
		return dx * dx + dz * dz;
	}

	// ------------------------------------------------------------------------------------------
	// Small math helpers.
	// ------------------------------------------------------------------------------------------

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

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}
}
