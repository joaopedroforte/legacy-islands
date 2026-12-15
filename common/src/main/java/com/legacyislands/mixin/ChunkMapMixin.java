package com.legacyislands.mixin;

import com.legacyislands.worldgen.IslandWorlds;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.HolderGetter;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Hooks into the creation of a dimension's RandomState, which every part of world generation
 * (terrain, biomes, structures, spawn search) reads from. New overworlds get the island rewrite
 * rule installed here, before anything is generated.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {
	@WrapOperation(
		method = "<init>",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/RandomState;create(Lnet/minecraft/core/HolderGetter;JLnet/minecraft/world/level/levelgen/NoiseGeneratorSettings;)Lnet/minecraft/world/level/levelgen/RandomState;"
		)
	)
	private RandomState legacyIslands$createRandomState(
		HolderGetter<NormalNoise> noises,
		long seed,
		NoiseGeneratorSettings settings,
		Operation<RandomState> original,
		@Local(argsOnly = true) ServerLevel level,
		@Local(argsOnly = true) LevelStorageSource.LevelStorageAccess storage,
		@Local(argsOnly = true) ChunkGenerator generator
	) {
		RandomState randomState = original.call(noises, seed, settings);
		IslandWorlds.install(randomState, generator, level, storage, seed);
		return randomState;
	}
}
