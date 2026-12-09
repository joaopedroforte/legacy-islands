package com.legacyislands.mixin;

import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Gives access to the compiler that turns density functions into samplers for a world.
 */
@Mixin(RandomState.class)
public interface RandomStateAccessor {
	@Accessor("densityFunctionCompiler")
	DensityFunctionCompiler legacyIslands$getCompiler();
}
