package com.legacyislands.fabric.mixin;

import com.legacyislands.fabric.ModPackSource;
import java.util.Arrays;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.RepositorySource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Adds the mod's built-in pack to every pack repository (server data and client resources).
 */
@Mixin(PackRepository.class)
public abstract class PackRepositoryMixin {
	@ModifyArg(
		method = "<init>",
		at = @At(value = "INVOKE", target = "Lcom/google/common/collect/ImmutableSet;copyOf([Ljava/lang/Object;)Lcom/google/common/collect/ImmutableSet;")
	)
	private static Object[] legacyIslands$addModPack(Object[] sources) {
		Object[] extended = Arrays.copyOf(sources, sources.length + 1, RepositorySource[].class);
		extended[sources.length] = ModPackSource.INSTANCE;
		return extended;
	}
}
