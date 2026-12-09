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
 * <p>Open sea cells can also hold an islet: a small rectangular island placed inside the cell with
 * a margin of water on every side, so islets never touch the main islands or each other.
 *
 * <p>Each island and islet samples the vanilla climate and terrain noises with its own random offset, so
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
	/** Lowest land value on islets. Higher than on islands, so small islets never sink below the sea. */
	private static final float ISLET_LAND_MIN = 0.05F;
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
	private final int spawnPieces;
	private final int onePieceWeight;
	private final int twoPieceWeight;
	private final int largerWeight;
	private final double landShare;
	private final boolean mushroomFields;
	/** Highest land continentalness on main islands and on islets. */
	private final float islandLandMax;
	private final float isletLandMax;
	private final double isletShare;
	private final int isletMinChunks;
	private final int isletMaxChunks;
	/** Water kept between an islet and the border of its cell, in blocks. */
	private final int isletMargin;
	/** Largest distance the coast moves in or out because of its wobble, in blocks. */
	private final double wobble;
	/** Width of the underwater slope outside the coast. */
	private final double ramp;
	/** Distance over which the terrain rises from the beach to the interior. */
	private final double inland;
	/** Largest distance from the coast over which the island terrain noises fade into the sea values. */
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
		this.spawnPieces = values.spawnIslandPieces;
		this.onePieceWeight = values.onePieceWeight;
		this.twoPieceWeight = values.twoPieceWeight;
		this.largerWeight = values.largerWeight;
		this.landShare = values.landPercent / 100.0;
		this.mushroomFields = values.mushroomFields;
		this.islandLandMax = LAND_MIN + (LAND_MAX - LAND_MIN) * values.islandHeight / 100.0F;
		this.isletLandMax = ISLET_LAND_MIN + (LAND_MAX - ISLET_LAND_MIN) * values.isletHeight / 100.0F;
		this.isletShare = values.isletPercent / 100.0;
		this.isletMinChunks = values.isletMinChunks;
		this.isletMaxChunks = values.isletMaxChunks;

		double halfSize = cellSize / 2.0;
		this.wobble = halfSize * values.coastRoughness / 100.0;
		// Two islands are at least one cell apart. Every effect around a coast ends before the
		// middle of that gap, so the owner of a position can change there without any seam.
		double reach = Math.max(1.0, halfSize - wobble - 1.0);
		this.ramp = Math.min(values.shoreSlope, reach);
		this.inland = Math.min(Math.max(halfSize * 0.05, 6.0), Math.min(64.0, halfSize));
		this.terrainBlend = Math.min(64.0, reach);
		this.border = halfSize;
		// Islets keep enough water around them for both slopes and wobbles to end before meeting.
		this.isletMargin = (int) Math.ceil(2.0 * (ramp + wobble)) + 2;
		this.coastNoise = new SimplexNoise(new XoroshiroRandomSource(seed ^ 0x4C65676163794973L));
	}

	/**
	 * A single island, made of one or more pieces, or an islet.
	 *
	 * @param shiftX  climate offset used on the island
	 * @param landMin lowest continentalness on its land
	 * @param landMax highest continentalness on its land, which limits how tall the terrain gets
	 * @param islet   true for islets, whose terrain is kept clear of swamps and river valleys
	 */
	public record Island(int shiftX, int shiftZ, float landMin, float landMax, boolean islet) {
	}

	/** An islet: a small rectangle of land inside an open sea cell, in block coordinates. */
	private record Islet(int minX, int minZ, int maxX, int maxZ, Island island) {
	}

	/**
	 * Where a position is relative to the closest island.
	 *
	 * @param owner      the closest island or islet, or null in open sea far from all of them
	 * @param edge       distance from the coast in blocks: positive on land, negative in the water
	 * @param blendWidth how far into the water the owner's terrain values reach at this position.
	 *                   It never goes past the middle of the water towards the next coast.
	 */
	public record Spot(Island owner, double edge, double blendWidth) {
	}

	// ------------------------------------------------------------------------------------------
	// Queries used while generating terrain. These run very often, so they are kept cheap.
	// ------------------------------------------------------------------------------------------

	/** Finds the island closest to a position and the distance to its coast. */
	public Spot spotAt(int x, int z) {
		int cellX = cellOf(x);
		int cellZ = cellOf(z);
		Island here = islandAt(cellX, cellZ);
		double wobbleHere = coastWobble(x, z);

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
			return new Spot(here, edge + wobbleHere, terrainBlend);
		}

		// On the islet of this cell.
		Islet own = isletAt(cellX, cellZ);
		if (own != null && x >= own.minX && x <= own.maxX && z >= own.minZ && z <= own.maxZ) {
			double inside = Math.min(Math.min(x - own.minX, own.maxX - x), Math.min(z - own.minZ, own.maxZ - z));
			return new Spot(own.island, inside + wobbleHere, terrainBlend);
		}

		// In the water: find the closest and second closest coast among nearby pieces and islets.
		Island first = null;
		Island second = null;
		double firstDistance = cellSize;
		double secondDistance = cellSize;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				Island island = islandAt(cellX + dx, cellZ + dz);
				double d;
				if (island != null) {
					d = distanceToCell(x, z, cellX + dx, cellZ + dz);
				} else {
					Islet islet = isletAt(cellX + dx, cellZ + dz);
					if (islet == null) {
						continue;
					}
					island = islet.island;
					d = distanceToRect(x, z, islet);
				}
				// Keep the two closest different islands (an island can show up with several pieces).
				if (island == first) {
					firstDistance = Math.min(firstDistance, d);
				} else if (d < firstDistance) {
					if (first != null) {
						second = first;
						secondDistance = firstDistance;
					}
					first = island;
					firstDistance = d;
				} else if (island == second) {
					secondDistance = Math.min(secondDistance, d);
				} else if (d < secondDistance) {
					second = island;
					secondDistance = d;
				}
			}
		}
		if (first == null) {
			return new Spot(null, -cellSize, 0.0);
		}
		// Halfway to the next coast both coasts are equally far away. Ending the blend there lets
		// the owner change without a seam.
		double halfway = (firstDistance + Math.min(secondDistance, cellSize)) / 2.0 - wobbleHere;
		return new Spot(first, wobbleHere - firstDistance, Math.min(terrainBlend, halfway));
	}

	/**
	 * True when the island's own noise values are needed at this spot.
	 *
	 * @param blend how far into the water the island value fades out, 0 for a clean switch at the coast
	 */
	public boolean usesIsland(Spot spot, boolean blend) {
		return spot.owner != null && (blend ? spot.edge > -spot.blendWidth : spot.edge >= 0.0);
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

	/** Erosion: see {@link #terrain}. Islets avoid the flattest values, which sit at sea level. */
	public float erosion(Spot spot, float island, float sea) {
		if (spot.owner != null && spot.owner.islet) {
			island = remap(island, -1.0F, 1.0F, -0.35F, 0.4F);
		}
		return terrain(spot, island, sea);
	}

	/** Ridges: see {@link #terrain}. Islets avoid the values that carve river valleys. */
	public float ridges(Spot spot, float island, float sea) {
		if (spot.owner != null && spot.owner.islet) {
			island = 0.3F + 0.3F * Math.min(1.0F, Math.abs(island));
		}
		return terrain(spot, island, sea);
	}

	/**
	 * Mixes a terrain value (erosion or ridges): the island's own value on land, the sea value in
	 * open water, and a smooth blend under the water near the coast so the shore has no cliffs.
	 */
	private float terrain(Spot spot, float island, float sea) {
		if (spot.edge >= 0.0) {
			return island;
		}
		if (spot.owner == null || spot.edge <= -spot.blendWidth) {
			return sea;
		}
		return lerp(smooth(1.0 + spot.edge / spot.blendWidth), sea, island);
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
			float land = remap(island, -0.8F, 0.8F, spot.owner.landMin, spot.owner.landMax);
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
		if (mushroomFields && global < MUSHROOM_THRESHOLD) {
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

	/** Distance from a position to an islet, measured as the larger of the two axes. 0 inside it. */
	private static double distanceToRect(int x, int z, Islet islet) {
		int dx = Math.max(0, Math.max(islet.minX - x, x - islet.maxX));
		int dz = Math.max(0, Math.max(islet.minZ - z, z - islet.maxZ));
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
		Region region = regionFor(cellX, cellZ);
		int index = region.cells[localIndex(cellX - regionOrigin(region.x), cellZ - regionOrigin(region.z))];
		return index < 0 ? null : region.islands[index];
	}

	/** The islet inside an open sea cell, or null when it has none. */
	private Islet isletAt(int cellX, int cellZ) {
		Region region = regionFor(cellX, cellZ);
		return region.islets[localIndex(cellX - regionOrigin(region.x), cellZ - regionOrigin(region.z))];
	}

	/** The region holding a cell, built on first use. */
	private Region regionFor(int cellX, int cellZ) {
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
		return region;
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

	/** Final cell contents of a region: the island of every cell and the islet of every sea cell. */
	private record Region(int x, int z, int[] cells, Island[] islands, Islet[] islets) {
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
				islands[renumber[i]] = new Island(climateShift(hash, 1), climateShift(hash, 2), LAND_MIN, islandLandMax, false);
			}
		}
		int[] cells = new int[own.length];
		Islet[] islets = new Islet[own.length];
		for (int i = 0; i < own.length; i++) {
			cells[i] = own[i] < 0 ? -1 : renumber[own[i]];
			if (cells[i] < 0) {
				islets[i] = makeIslet(regionOrigin(regionX) + i % REGION_CELLS, regionOrigin(regionZ) + i / REGION_CELLS);
			}
		}
		return new Region(regionX, regionZ, cells, islands, islets);
	}

	/**
	 * Rolls the islet of an open sea cell. Its size and position only depend on the seed and the
	 * cell, and it always keeps {@link #isletMargin} blocks of water to the cell border.
	 */
	private Islet makeIslet(int cellX, int cellZ) {
		int room = cellSize - 2 * isletMargin;
		if (isletShare <= 0.0 || room < 16) {
			return null;
		}
		RandomSource random = new XoroshiroRandomSource(hash(cellX, cellZ, 0x49534C4554L));
		if (random.nextDouble() >= isletShare) {
			return null;
		}
		int largest = Math.min(isletMaxChunks, room / 16);
		int smallest = Math.min(isletMinChunks, largest);
		int width = (smallest + random.nextInt(largest - smallest + 1)) * 16;
		int depth = (smallest + random.nextInt(largest - smallest + 1)) * 16;
		int minX = cellX * cellSize - cellSize / 2 + isletMargin + random.nextInt(room - width + 1);
		int minZ = cellZ * cellSize - cellSize / 2 + isletMargin + random.nextInt(room - depth + 1);
		long hash = random.nextLong();
		Island island = new Island(climateShift(hash, 1), climateShift(hash, 2), ISLET_LAND_MIN, isletLandMax, true);
		return new Islet(minX, minZ, minX + width, minZ + depth, island);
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
		int[] shape = new int[Math.max(maxPieces, spawnPieces)];
		int islands = 0;
		int land = 0;

		// The spawn region starts with the largest allowed island around the world origin.
		if (regionX == 0 && regionZ == 0) {
			int size = growShape(random, cells, REGION_CELLS / 2, REGION_CELLS / 2, spawnPieces, shape);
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

	/** Picks a number of pieces, using the configured weight of each size. */
	private int pickSize(RandomSource random) {
		int total = 0;
		for (int size = 1; size <= maxPieces; size++) {
			total += sizeWeight(size);
		}
		if (total <= 0) {
			return 1;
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

	private int sizeWeight(int size) {
		return size == 1 ? onePieceWeight : size == 2 ? twoPieceWeight : largerWeight;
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

	/** Deterministic 64 bit hash of a region or cell, mixed with the world seed. */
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
