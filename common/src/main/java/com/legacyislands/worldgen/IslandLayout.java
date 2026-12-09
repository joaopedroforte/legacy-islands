package com.legacyislands.worldgen;

import com.legacyislands.config.IslandSettings;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;

/**
 * Decides where islands are and what the terrain looks like around them.
 *
 * <p>The ocean is an endless grid of square cells. A cell is either open sea or a square piece of
 * land, and pieces that share a side form one island, like the limited worlds of the old console
 * editions laid next to each other. Different islands never touch, not even at a corner, so there
 * is always at least one cell of open water between them.
 *
 * <p>The grid is generated in square regions of cells. Each region scatters islands of random shapes
 * on its own, from a random generator seeded by the world seed and the region position. Islands
 * that would touch an island of a neighbouring region are removed from the region that ranks lower,
 * so regions never need to agree on anything else and any region can be built on demand.
 *
 * <p>Each island samples the vanilla climate and terrain noises with its own random offset, so
 * every island looks like a different part of a vanilla world. The open sea uses the noises
 * without any offset, so ocean biomes, water colours and the sea floor flow continuously from one
 * island to the next. Under the water near each coast the island's terrain values fade into the
 * sea values, so the shore has no cliffs.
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

	/** Width and height of a region, in cells. */
	private static final int REGION_CELLS = 16;
	/** Regions kept in memory before the cache is emptied. */
	private static final int REGION_CACHE_LIMIT = 1024;
	/** Climate offsets are picked in [-CLIMATE_SHIFT, CLIMATE_SHIFT] blocks. */
	private static final int CLIMATE_SHIFT = 1_000_000;
	private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

	private final long seed;
	/** Width of one cell, in blocks. */
	private final int cellSize;
	private final int maxPieces;
	private final double landShare;
	/** Largest distance the coast moves in or out because of its wobble, in blocks. */
	private final double wobble;
	/** Width of the underwater slope outside the coast. */
	private final double ramp;
	/** Distance over which the terrain rises from the beach to the interior. */
	private final double inland;
	/** Distance from the coast over which the island terrain noises fade into the sea values. */
	private final double terrainBlend;
	/** Mushroom fields fade in between one and two times this distance from a coast. */
	private final double border;
	private final SimplexNoise coastNoise;

	private final Map<Long, Region> regions = new ConcurrentHashMap<>();
	/** The region looked up last. Neighbouring positions almost always ask for the same one. */
	private volatile Region lastRegion;

	public IslandLayout(long seed, IslandSettings settings) {
		IslandSettings values = settings.copy();
		this.seed = seed;
		this.cellSize = values.islandSizeChunks * 16;
		this.maxPieces = values.maxIslandPieces;
		this.landShare = values.landPercent / 100.0;

		double halfSize = cellSize / 2.0;
		this.wobble = halfSize * values.coastRoughness / 100.0;
		// Two islands are at least one cell apart. Every effect around a coast ends before the
		// middle of that gap, so the owner of a position can change there without any seam.
		double reach = Math.max(1.0, halfSize - wobble - 1.0);
		this.ramp = Math.min(Math.max(halfSize * 0.08, 12.0), reach);
		this.inland = Math.min(Math.max(halfSize * 0.05, 6.0), Math.min(64.0, halfSize));
		this.terrainBlend = Math.min(64.0, reach);
		this.border = halfSize;
		this.coastNoise = new SimplexNoise(new XoroshiroRandomSource(seed ^ 0x4C65676163794973L));
	}

	/**
	 * A single island, made of one or more pieces.
	 *
	 * @param shiftX climate offset used on the island
	 */
	public record Island(int shiftX, int shiftZ) {
	}

	/**
	 * Where a position is relative to the closest island.
	 *
	 * @param owner the closest island, or null in open sea far from every island
	 * @param edge  distance from the coast in blocks: positive on land, negative in the water
	 */
	public record Spot(Island owner, double edge) {
	}

	// ------------------------------------------------------------------------------------------
	// Queries used while generating terrain. These run very often, so they are kept cheap.
	// ------------------------------------------------------------------------------------------

	/** Finds the island closest to a position and the distance to its coast. */
	public Spot spotAt(int x, int z) {
		int cellX = cellOf(x);
		int cellZ = cellOf(z);
		Island here = islandAt(cellX, cellZ);

		if (here != null) {
			// On a piece: the coast is the nearest neighbouring cell that is water. Cells further
			// away are at least a full cell away, which is more than any effect reaches.
			double edge = cellSize;
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					if ((dx != 0 || dz != 0) && islandAt(cellX + dx, cellZ + dz) == null) {
						edge = Math.min(edge, distanceToCell(x, z, cellX + dx, cellZ + dz));
					}
				}
			}
			return new Spot(here, edge + coastWobble(x, z));
		}

		// In the water: the owner is the island with the closest piece.
		Island owner = null;
		double distance = cellSize;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				Island island = islandAt(cellX + dx, cellZ + dz);
				if (island != null) {
					double d = distanceToCell(x, z, cellX + dx, cellZ + dz);
					if (d < distance) {
						distance = d;
						owner = island;
					}
				}
			}
		}
		return owner == null ? new Spot(null, -cellSize) : new Spot(owner, coastWobble(x, z) - distance);
	}

	/**
	 * True when the island's own noise values are needed at this spot.
	 *
	 * @param blend how far into the water the island value fades out, 0 for a clean switch at the coast
	 */
	public boolean usesIsland(Spot spot, boolean blend) {
		return spot.owner != null && (blend ? spot.edge > -terrainBlend : spot.edge >= 0.0);
	}

	/** True when the unshifted noise values are needed at this spot. */
	public boolean usesSea(Spot spot) {
		return spot.edge < 0.0;
	}

	/**
	 * Picks a climate value: the island's own value on land and the shared sea value in the water.
	 * Every ocean uses the same unshifted climate, so ocean biomes and water colours flow from one
	 * island to the next without any visible border.
	 */
	public float climate(Spot spot, float island, float sea) {
		return spot.edge >= 0.0 ? island : sea;
	}

	/**
	 * Mixes a terrain value (erosion or ridges): the island's own value on land, the sea value in
	 * open water, and a smooth blend under the water near the coast so the shore has no cliffs.
	 */
	public float terrain(Spot spot, float island, float sea) {
		if (spot.edge >= 0.0) {
			return island;
		}
		if (spot.owner == null || spot.edge <= -terrainBlend) {
			return sea;
		}
		return lerp(smooth(1.0 + spot.edge / terrainBlend), sea, island);
	}

	/**
	 * Computes the final continentalness for a position.
	 *
	 * @param island vanilla continentalness sampled with the owner's climate offset
	 * @param global vanilla continentalness sampled without any offset
	 */
	public float continentalness(Spot spot, float island, float global) {
		double edge = spot.edge;
		if (edge >= 0.0) {
			// Land: normal terrain that quickly reaches its full height away from the coast.
			float land = remap(island, -0.8F, 0.8F, LAND_MIN, LAND_MAX);
			return lerp(smooth(edge / inland), SHORE, land);
		}

		// Open sea follows the unshifted vanilla noise so the sea floor stays continuous, but it is
		// squeezed into the ocean range so no land can ever rise between islands.
		float sea = remap(global, MUSHROOM_THRESHOLD, 0.6F, SEA_MIN, SEA_MAX);
		if (-edge < ramp) {
			// A steep slope from the beach down to the sea floor.
			return lerp(smooth(-edge / ramp), SHORE, sea);
		}

		// Vanilla mushroom fields still appear in the open sea, but fade out before they could
		// come close enough to connect to an island.
		if (global < MUSHROOM_THRESHOLD) {
			return lerp(smooth((-edge - border) / border), sea, global);
		}
		return sea;
	}

	// ------------------------------------------------------------------------------------------
	// Geometry.
	// ------------------------------------------------------------------------------------------

	/** Cell containing a block coordinate. Cell 0 is centred on the world origin. */
	private int cellOf(int block) {
		return Math.floorDiv(block + cellSize / 2, cellSize);
	}

	/** Distance from a position to the square of a cell, measured as the larger of the two axes. */
	private double distanceToCell(int x, int z, int cellX, int cellZ) {
		int minX = cellX * cellSize - cellSize / 2;
		int minZ = cellZ * cellSize - cellSize / 2;
		int dx = Math.max(0, Math.max(minX - x, x - (minX + cellSize)));
		int dz = Math.max(0, Math.max(minZ - z, z - (minZ + cellSize)));
		return Math.max(dx, dz);
	}

	/** Moves the coast in or out a little so the edges do not look ruler straight. */
	private double coastWobble(int x, int z) {
		if (wobble <= 0.0) {
			return 0.0;
		}
		// Long gentle bends, small bays and a little fine detail. The weights add up to 1, so the
		// coast never moves further than the configured wobble.
		double half = cellSize / 2.0;
		double broad = coastNoise.get(x * 1.5 / half, z * 1.5 / half);
		double bays = coastNoise.get(x * 5.0 / half + 1000.0, z * 5.0 / half + 1000.0);
		double detail = coastNoise.get(x / 24.0 + 2000.0, z / 24.0 + 2000.0);
		return wobble * (0.55 * broad + 0.3 * bays + 0.15 * detail);
	}

	// ------------------------------------------------------------------------------------------
	// Regions.
	// ------------------------------------------------------------------------------------------

	/** The island a cell belongs to, or null when the cell is open sea. */
	private Island islandAt(int cellX, int cellZ) {
		int regionX = regionOf(cellX);
		int regionZ = regionOf(cellZ);
		Region region = lastRegion;
		if (region == null || region.x != regionX || region.z != regionZ) {
			region = regions.get(regionKey(regionX, regionZ));
			if (region == null) {
				if (regions.size() >= REGION_CACHE_LIMIT) {
					regions.clear();
				}
				region = buildRegion(regionX, regionZ);
				regions.put(regionKey(regionX, regionZ), region);
			}
			lastRegion = region;
		}
		int index = region.cells[localIndex(cellX - regionOrigin(regionX), cellZ - regionOrigin(regionZ))];
		return index < 0 ? null : region.islands[index];
	}

	/** Region containing a cell. Region 0 is centred on cell 0, so the spawn island is far from its borders. */
	private static int regionOf(int cell) {
		return Math.floorDiv(cell + REGION_CELLS / 2, REGION_CELLS);
	}

	private static int regionOrigin(int region) {
		return region * REGION_CELLS - REGION_CELLS / 2;
	}

	private static int localIndex(int localX, int localZ) {
		return localX + localZ * REGION_CELLS;
	}

	private static long regionKey(int regionX, int regionZ) {
		return ((long) regionX << 32) | (regionZ & 0xFFFFFFFFL);
	}

	/** Final cell contents of a region and the islands it holds. */
	private record Region(int x, int z, int[] cells, Island[] islands) {
	}

	/**
	 * Builds a region: scatters its islands, then removes those that would touch an island of a
	 * higher ranked neighbouring region.
	 */
	private Region buildRegion(int regionX, int regionZ) {
		int[][] raw = new int[9][];
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				raw[(dx + 1) + (dz + 1) * 3] = scatterIslands(regionX + dx, regionZ + dz);
			}
		}
		int[] own = raw[4];

		int count = 0;
		for (int index : own) {
			count = Math.max(count, index + 1);
		}
		boolean[] removed = new boolean[count];
		for (int localZ = 0; localZ < REGION_CELLS; localZ++) {
			for (int localX = 0; localX < REGION_CELLS; localX++) {
				int index = own[localIndex(localX, localZ)];
				if (index < 0 || removed[index]) {
					continue;
				}
				// Only cells on the region border can touch another region.
				for (int dz = -1; dz <= 1 && !removed[index]; dz++) {
					for (int dx = -1; dx <= 1; dx++) {
						int nx = localX + dx;
						int nz = localZ + dz;
						int sideX = nx < 0 ? -1 : nx >= REGION_CELLS ? 1 : 0;
						int sideZ = nz < 0 ? -1 : nz >= REGION_CELLS ? 1 : 0;
						if (sideX == 0 && sideZ == 0) {
							continue;
						}
						int[] other = raw[(sideX + 1) + (sideZ + 1) * 3];
						int otherIndex = other[localIndex(nx - sideX * REGION_CELLS, nz - sideZ * REGION_CELLS)];
						if (otherIndex >= 0 && outranks(regionX + sideX, regionZ + sideZ, regionX, regionZ)) {
							removed[index] = true;
							break;
						}
					}
				}
			}
		}

		// Number the remaining islands and give each one its own climate offset.
		int[] renumber = new int[count];
		int kept = 0;
		for (int i = 0; i < count; i++) {
			renumber[i] = removed[i] ? -1 : kept++;
		}
		Island[] islands = new Island[kept];
		for (int i = 0; i < count; i++) {
			if (!removed[i]) {
				long hash = hash(regionX, regionZ, i);
				islands[renumber[i]] = new Island(climateShift(hash, 1), climateShift(hash, 2));
			}
		}
		int[] cells = new int[own.length];
		for (int i = 0; i < own.length; i++) {
			cells[i] = own[i] < 0 ? -1 : renumber[own[i]];
		}
		return new Region(regionX, regionZ, cells, islands);
	}

	/** Region ranking used to settle islands that would touch across a region border. */
	private boolean outranks(int ax, int az, int bx, int bz) {
		long a = rank(ax, az);
		long b = rank(bx, bz);
		if (a != b) {
			return a > b;
		}
		return ax != bx ? ax > bx : az > bz;
	}

	private long rank(int regionX, int regionZ) {
		// The spawn region always wins, so the spawn island can never be removed.
		return regionX == 0 && regionZ == 0 ? Long.MAX_VALUE : hash(regionX, regionZ, 0x52414E4BL) >>> 1;
	}

	/**
	 * Scatters islands over one region, ignoring its neighbours. Returns, for every cell, the index
	 * of its island or -1 for sea.
	 */
	private int[] scatterIslands(int regionX, int regionZ) {
		RandomSource random = new XoroshiroRandomSource(hash(regionX, regionZ, 0x5343415454L));
		int[] cells = new int[REGION_CELLS * REGION_CELLS];
		Arrays.fill(cells, -1);
		int[] shape = new int[maxPieces];
		int islands = 0;
		int land = 0;

		// The spawn region starts with the largest allowed island around the world origin.
		if (regionX == 0 && regionZ == 0) {
			int size = growShape(random, cells, REGION_CELLS / 2, REGION_CELLS / 2, maxPieces, shape);
			land += place(cells, shape, size, islands++);
		}

		// Each region gets a slightly different amount of land, so the world does not look uniform.
		double target = REGION_CELLS * REGION_CELLS * landShare * (0.8 + 0.4 * random.nextDouble());
		for (int attempt = 0; attempt < REGION_CELLS * REGION_CELLS * 3 && land < target; attempt++) {
			int startX = random.nextInt(REGION_CELLS);
			int startZ = random.nextInt(REGION_CELLS);
			int size = growShape(random, cells, startX, startZ, pickSize(random), shape);
			if (size > 0) {
				land += place(cells, shape, size, islands++);
			}
		}
		return cells;
	}

	/** Picks a number of pieces: single pieces are the most common, then pairs, then larger shapes. */
	private int pickSize(RandomSource random) {
		int total = 0;
		for (int size = 1; size <= maxPieces; size++) {
			total += sizeWeight(size);
		}
		int roll = random.nextInt(total);
		for (int size = 1; size <= maxPieces; size++) {
			roll -= sizeWeight(size);
			if (roll < 0) {
				return size;
			}
		}
		return 1;
	}

	private static int sizeWeight(int size) {
		return size == 1 ? 8 : size == 2 ? 6 : 1;
	}

	/**
	 * Grows a random shape from a start cell by adding pieces next to the ones already chosen. Only
	 * cells with no land around them are used, so the shape never touches another island.
	 *
	 * @return the number of pieces written to {@code shape}, or 0 when the start cell is not free
	 */
	private static int growShape(RandomSource random, int[] cells, int startX, int startZ, int wanted, int[] shape) {
		if (!isFree(cells, startX, startZ)) {
			return 0;
		}
		shape[0] = localIndex(startX, startZ);
		int size = 1;
		for (int tries = 0; size < wanted && tries < wanted * 6; tries++) {
			int from = shape[random.nextInt(size)];
			int[] side = SIDES[random.nextInt(SIDES.length)];
			int x = from % REGION_CELLS + side[0];
			int z = from / REGION_CELLS + side[1];
			if (x < 0 || z < 0 || x >= REGION_CELLS || z >= REGION_CELLS) {
				continue;
			}
			int index = localIndex(x, z);
			boolean taken = false;
			for (int i = 0; i < size; i++) {
				taken |= shape[i] == index;
			}
			if (!taken && isFree(cells, x, z)) {
				shape[size++] = index;
			}
		}
		return size;
	}

	/** True when a cell and its eight neighbours are all sea. */
	private static boolean isFree(int[] cells, int x, int z) {
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				int nx = x + dx;
				int nz = z + dz;
				if (nx >= 0 && nz >= 0 && nx < REGION_CELLS && nz < REGION_CELLS && cells[localIndex(nx, nz)] >= 0) {
					return false;
				}
			}
		}
		return true;
	}

	private static int place(int[] cells, int[] shape, int size, int island) {
		for (int i = 0; i < size; i++) {
			cells[shape[i]] = island;
		}
		return size;
	}

	// ------------------------------------------------------------------------------------------
	// Small math helpers.
	// ------------------------------------------------------------------------------------------

	private int climateShift(long hash, long salt) {
		return (int) Math.floorMod(mix(hash ^ salt * 0x9E3779B97F4A7C15L), 2L * CLIMATE_SHIFT + 1) - CLIMATE_SHIFT;
	}

	/** Deterministic 64 bit hash of a region, mixed with the world seed. */
	private long hash(int regionX, int regionZ, long salt) {
		return mix(seed ^ (regionX * 0x9E3779B97F4A7C15L) ^ (regionZ * 0xC2B2AE3D27D4EB4FL) ^ (salt * 0x165667B19E3779F9L));
	}

	/** SplitMix64 finaliser. */
	private static long mix(long h) {
		h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
		h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
		return h ^ (h >>> 31);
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
