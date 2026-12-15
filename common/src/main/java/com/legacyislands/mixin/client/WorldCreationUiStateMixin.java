package com.legacyislands.mixin.client;

import com.legacyislands.client.IslandsConfigScreen;
import net.minecraft.client.gui.screens.worldselection.PresetEditor;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Enables the "Customize" button on the world creation screen for every world type that becomes
 * islands and has no editor of its own (Default, Large Biomes, Amplified and similar types from
 * datapacks). The button opens the same settings screen that is available from the mod list.
 */
@Mixin(WorldCreationUiState.class)
public abstract class WorldCreationUiStateMixin {
	@Shadow
	public abstract WorldCreationUiState.WorldTypeEntry getWorldType();

	@Inject(method = "getPresetEditor", at = @At("RETURN"), cancellable = true)
	private void legacyIslands$presetEditor(CallbackInfoReturnable<PresetEditor> cir) {
		if (cir.getReturnValue() != null) {
			return;
		}
		Holder<WorldPreset> preset = getWorldType().preset();
		if (preset != null && preset.value().overworld()
			.map(stem -> stem.generator() instanceof NoiseBasedChunkGenerator).orElse(false)) {
			cir.setReturnValue((parent, context) -> new IslandsConfigScreen(parent));
		}
	}
}
