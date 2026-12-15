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
 * <p>Coasts are made natural in three ways: convex corners are rounded, every position is moved by a
 * smooth, low frequency warp before the grid is looked up (straight sides turn into gentle bends,
 * bays and headlands), and a small wobble roughens the shoreline. The warp moves neighbouring
 * coasts together, so the water between islands and islets is kept.
 *
 * <p>Open sea cells can also hold an islet: a small rounded island placed inside the cell with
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
	/** Radius of the rounded convex corners of island pieces, in blocks. */
	private final double cornerRadius;
	/** Largest distance a position is moved by the coast warp, in blocks. */
	private final double warp;
	/** True when natural coasts are enabled. */
	private final boolean shapedCoasts;
	/** Deepest bay cut into the coast of a main island, in blocks. */
	private final double bayDepth;
	/** Furthest a headland of a main island reaches out into the sea, in blocks. */
	private final double headland;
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
		double shape = values.coastShape / 100.0;
		this.shapedCoasts = shape > 0.0;
		this.cornerRadius = halfSize * 0.8 * shape;
		// Small enough that the warp never folds space or squeezes the water between coasts much.
		this.warp = halfSize * 0.25 * shape;
		this.bayDepth = Math.min(halfSize * 0.4 * shape, reach);
		this.headland = Math.min(halfSize * 0.5 * shape, reach);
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
	public Spot spotAt(int blockX, int blockZ) {
		// The whole layout is read at a warped position, which bends the straight cell borders.
		double x = blockX + warpOffset(blockX, blockZ, 0.0);
		double z = blockZ + warpOffset(blockX, blockZ, 5000.0);
		int cellX = cellOf(x);
		int cellZ = cellOf(z);
		Island here = islandAt(cellX, cellZ);
		double wobbleHere = coastWobble(blockX, blockZ);

		if (here != null) {
			// On a piece: the coast is the nearest neighbouring cell that is water. Cells further
			// away are at least a full cell away, which is more than any effect reaches.
			double edge = cellSize;
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					if ((dx != 0 || dz != 0) && islandAt(cellX + dx, cellZ + dz) == null) {
						edge = Math.min(edge, -signedDistance(x, z, cellX + dx, cellZ + dz, 0.0, 0));
					}
				}
			}
			// Rounded corners cut a little water into the corner of the piece.
			edge = Math.min(edge, cornerDistance(x, z, cellX, cellZ));
			if (!shapedCoasts) {
				return new Spot(here, edge + wobbleHere, terrainBlend);
			}
			// Bays and corners can turn the edge of a piece into water. There the blend must end
			// halfway to the next coast, exactly as it does in the water cells next to it.
			double middle = (Math.max(0.0, -edge) + nearestOther(x, z, cellX, cellZ, here)) / 2.0;
			double shaped = edge + coastShift(blockX, blockZ, edge, middle) + wobbleHere;
			return new Spot(here, shaped, shaped >= 0.0 ? terrainBlend : Math.min(terrainBlend, middle - wobbleHere));
		}

		// On the islet of this cell.
		Islet own = isletAt(cellX, cellZ);
		if (own != null) {
			double inside = signedDistance(x, z, own);
			if (inside >= 0.0) {
				double shaped = inside + wobbleHere;
				if (!shapedCoasts || shaped >= 0.0) {
					return new Spot(own.island, shaped, terrainBlend);
				}
				double middle = (nearestOther(x, z, cellX, cellZ, own.island)) / 2.0;
				return new Spot(own.island, shaped, Math.min(terrainBlend, middle - wobbleHere));
			}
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
					d = -signedDistance(x, z, cellX + dx, cellZ + dz, cornerRadius, convexCorners(cellX + dx, cellZ + dz));
				} else {
					Islet islet = isletAt(cellX + dx, cellZ + dz);
					if (islet == null) {
						continue;
					}
					island = islet.island;
					d = -signedDistance(x, z, islet);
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
		double middle = (firstDistance + Math.min(secondDistance, cellSize)) / 2.0;
		double halfway = middle - wobbleHere;
		double edge = -firstDistance + (first.islet ? 0.0 : coastShift(blockX, blockZ, -firstDistance, middle));
		return new Spot(first, edge + wobbleHere, Math.min(terrainBlend, halfway));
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
		// A steep slope from the beach down to the sea floor. Where another coast is close it gets
		// steeper, so it always ends before the middle of the water.
		double slope = Math.min(ramp, spot.blendWidth);
		if (-edge < slope) {
			return lerp(smooth(-edge / slope), SHORE, sea);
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

	/** Distance to the nearest coast of any other island or islet around a cell, at most one cell. */
	private double nearestOther(double x, double z, int cellX, int cellZ, Island own) {
		double nearest = cellSize;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				Island island = islandAt(cellX + dx, cellZ + dz);
				if (island != null) {
					if (island != own) {
						nearest = Math.min(nearest, -signedDistance(x, z, cellX + dx, cellZ + dz, cornerRadius, convexCorners(cellX + dx, cellZ + dz)));
					}
					continue;
				}
				Islet islet = isletAt(cellX + dx, cellZ + dz);
				if (islet != null && islet.island != own) {
					nearest = Math.min(nearest, -signedDistance(x, z, islet));
				}
			}
		}
		return nearest;
	}

	/** Cell containing a position. Cell 0 is centred on the world origin. */
	private int cellOf(double position) {
		return (int) Math.floor((position + cellSize / 2) / cellSize);
	}

	/** Signed distance to the square of a cell (positive inside), with some corners rounded. */
	private double signedDistance(double x, double z, int cellX, int cellZ, double radius, int corners) {
		double minX = cellX * cellSize - cellSize / 2;
		double minZ = cellZ * cellSize - cellSize / 2;
		return signedDistance(x, z, minX, minZ, minX + cellSize, minZ + cellSize, radius, corners);
	}

	/**
	 * Distance from a position inside a piece to the arc of its rounded corner (negative beyond the
	 * arc), or infinity when the position is not in a rounded corner.
	 */
	private double cornerDistance(double x, double z, int cellX, int cellZ) {
		int corners = convexCorners(cellX, cellZ);
		if (corners == 0) {
			return Double.POSITIVE_INFINITY;
		}
		double minX = cellX * cellSize - cellSize / 2;
		double minZ = cellZ * cellSize - cellSize / 2;
		double distance = signedDistance(x, z, minX, minZ, minX + cellSize, minZ + cellSize, cornerRadius, corners);
		double sides = signedDistance(x, z, minX, minZ, minX + cellSize, minZ + cellSize, 0.0, 0);
		// Only the arc counts: outside the corner both values are the same and the sides are
		// handled by the neighbouring water cells.
		return distance < sides ? distance : Double.POSITIVE_INFINITY;
	}

	/** Signed distance to an islet (positive inside). Islets have all corners rounded. */
	private double signedDistance(double x, double z, Islet islet) {
		double radius = Math.min(cornerRadius, 0.45 * Math.min(islet.maxX - islet.minX, islet.maxZ - islet.minZ));
		return signedDistance(x, z, islet.minX, islet.minZ, islet.maxX, islet.maxZ, radius, 0b1111);
	}

	/**
	 * Signed distance to a rectangle: positive inside (distance to the nearest side), negative
	 * outside (the larger of the two axis distances). Corners whose bit is set in {@code corners}
	 * (bit 0: low x low z, 1: high x low z, 2: low x high z, 3: high x high z) are rounded with the
	 * given radius, where the distance becomes the true distance to the arc.
	 */
	private static double signedDistance(double x, double z, double minX, double minZ, double maxX, double maxZ,
		double radius, int corners) {
		if (radius > 0.0 && corners != 0) {
			boolean highX = x > (minX + maxX) / 2.0;
			boolean highZ = z > (minZ + maxZ) / 2.0;
			if ((corners & (1 << ((highX ? 1 : 0) | (highZ ? 2 : 0)))) != 0) {
				double centreX = highX ? maxX - radius : minX + radius;
				double centreZ = highZ ? maxZ - radius : minZ + radius;
				if ((highX ? x > centreX : x < centreX) && (highZ ? z > centreZ : z < centreZ)) {
					return radius - Math.hypot(x - centreX, z - centreZ);
				}
			}
		}
		double dx = Math.max(minX - x, x - maxX);
		double dz = Math.max(minZ - z, z - maxZ);
		if (dx <= 0.0 && dz <= 0.0) {
			return -Math.max(dx, dz);
		}
		return -Math.max(Math.max(dx, 0.0), Math.max(dz, 0.0));
	}

	/** Corners of a land piece that stick out into the sea (both neighbours along the corner are water). */
	private int convexCorners(int cellX, int cellZ) {
		if (cornerRadius <= 0.0) {
			return 0;
		}
		boolean lowX = islandAt(cellX - 1, cellZ) == null;
		boolean highX = islandAt(cellX + 1, cellZ) == null;
		boolean lowZ = islandAt(cellX, cellZ - 1) == null;
		boolean highZ = islandAt(cellX, cellZ + 1) == null;
		return (lowX && lowZ ? 1 : 0) | (highX && lowZ ? 2 : 0) | (lowX && highZ ? 4 : 0) | (highX && highZ ? 8 : 0);
	}

	/**
	 * Moves the coast of a main island: inland where a bay is cut, out to sea where a headland
	 * grows. The offset fades out in the water, so it never makes the distance run backwards and is
	 * gone before the middle of the water, where the owner of a position can change. Headlands fade
	 * out by that middle point; bays only push the coast further away, so they may fade sooner.
	 *
	 * @param edge    distance from the unmoved coast, positive on land
	 * @param halfway distance from the unmoved coast to the middle of the water towards the next coast
	 */
	private double coastShift(int x, int z, double edge, double halfway) {
		if (bayDepth <= 0.0 && headland <= 0.0) {
			return 0.0;
		}
		double lobes = coastNoise.get(x / (cellSize * 0.6) + 6000.0, z / (cellSize * 0.6) + 6000.0);
		double coves = coastNoise.get(x / (cellSize * 0.22) + 7000.0, z / (cellSize * 0.22) + 7000.0);
		// Slightly more headlands than bays, so islands keep at least their size.
		double n = 0.7 * lobes + 0.3 * coves + 0.15;
		if (n >= 0.0) {
			double grow = headland * smooth(n * 1.6);
			return edge >= 0.0 ? grow : grow * Math.max(0.0, 1.0 + edge / Math.max(halfway, 1.0));
		}
		double cut = bayDepth * smooth(-n * 1.6);
		return edge >= 0.0 ? -cut : -cut * Math.max(0.0, 1.0 + edge / bayDepth);
	}

	/** Smooth offset for one axis of the coast warp: long gentle bends. */
	private double warpOffset(int x, int z, double salt) {
		if (warp <= 0.0) {
			return 0.0;
		}
		return warp * coastNoise.get(x / (double) cellSize + 3000.0 + salt, z / (double) cellSize + 3000.0);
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
