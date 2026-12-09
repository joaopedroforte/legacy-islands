package com.legacyislands.worldgen;

/**
 * Implemented on Minecraft's DensityFunctionCompiler by a mixin. When a rule is set, every
 * density function is passed through it right before it gets compiled.
 */
public interface IslandCompilerHook {
	void legacyIslands$setRewriteRule(IslandRewriteRule rule);
}
