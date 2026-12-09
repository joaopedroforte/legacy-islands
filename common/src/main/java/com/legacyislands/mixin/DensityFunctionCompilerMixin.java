package com.legacyislands.mixin;

import com.legacyislands.worldgen.IslandCompilerHook;
import com.legacyislands.worldgen.IslandRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Lets an island world rewrite density functions right before they are compiled.
 *
 * <p>Compiled samplers are cached by Minecraft, so the rewrite only runs once per function.
 * Worlds that do not use Legacy Islands never set a rule and are not affected at all.
 */
@Mixin(DensityFunctionCompiler.class)
public abstract class DensityFunctionCompilerMixin implements IslandCompilerHook {
	@Unique
	private volatile IslandRewriteRule legacyIslands$rule;

	@Override
	public void legacyIslands$setRewriteRule(IslandRewriteRule rule) {
		this.legacyIslands$rule = rule;
	}

	@ModifyVariable(method = "optimizeAndCompile", at = @At("HEAD"), argsOnly = true)
	private DensityFunction legacyIslands$rewrite(DensityFunction function) {
		IslandRewriteRule rule = this.legacyIslands$rule;
		return rule == null ? function : rule.rewrite(function);
	}
}
