package com.legacyislands.client;

import com.legacyislands.config.IslandSettings;
import com.legacyislands.config.LegacyIslandsConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ObjIntConsumer;
import java.util.function.ToIntFunction;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ScrollableLayout;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Settings screen for every world generation parameter.
 *
 * <p>Opened from Mod Menu (Fabric), the mod list (NeoForge) or the "Customize" button of the
 * Legacy Islands world type. Values are saved to the global config file and are used by every
 * world created afterwards. Existing worlds keep the values they were created with.
 */
public class IslandsConfigScreen extends Screen {
	private static final int LABEL_WIDTH = 190;
	private static final int FIELD_WIDTH = 70;
	private static final int ERROR_COLOR = 0xFFFF5555;
	private static final int NORMAL_COLOR = 0xFFE0E0E0;

	/** One numeric option: its name, how to read and write it, and the allowed range. */
	private record IntOption(String key, ToIntFunction<IslandSettings> getter, ObjIntConsumer<IslandSettings> setter, int min, int max) {
	}

	private static final List<IntOption> ISLANDS = List.of(
		new IntOption("island_size_chunks", s -> s.islandSizeChunks, (s, v) -> s.islandSizeChunks = v, 1, IslandSettings.MAX_SIZE_CHUNKS),
		new IntOption("max_island_pieces", s -> s.maxIslandPieces, (s, v) -> s.maxIslandPieces = v, 1, IslandSettings.MAX_ISLAND_PIECES),
		new IntOption("coast_roughness", s -> s.coastRoughness, (s, v) -> s.coastRoughness = v, 0, 20)
	);

	private static final List<IntOption> LAYOUT = List.of(
		new IntOption("land_percent", s -> s.landPercent, (s, v) -> s.landPercent = v, 1, IslandSettings.MAX_LAND_PERCENT)
	);

	private final Screen parent;
	/** Values being edited. Only written to the config file when "Done" is pressed. */
	private IslandSettings working;
	private final List<EditBox> invalidFields = new ArrayList<>();
	private HeaderAndFooterLayout layout;
	private ScrollableLayout scrollArea;
	private Button doneButton;

	public IslandsConfigScreen(Screen parent) {
		super(Component.translatable("legacy_islands.config.title"));
		this.parent = parent;
		this.working = LegacyIslandsConfig.get();
	}

	@Override
	protected void init() {
		this.invalidFields.clear();
		this.layout = new HeaderAndFooterLayout(this);
		this.layout.addTitleHeader(this.title, this.font);

		LinearLayout content = LinearLayout.vertical().spacing(4);
		content.defaultCellSetting().alignHorizontallyCenter();
		content.addChild(new StringWidget(Component.translatable("legacy_islands.config.note").withStyle(ChatFormatting.GRAY), this.font));

		GridLayout grid = content.addChild(new GridLayout());
		GridLayout.RowHelper rows = grid.columnSpacing(8).rowSpacing(4).createRowHelper(2);
		addSection(rows, "islands", ISLANDS);
		addSection(rows, "layout", LAYOUT);

		this.scrollArea = this.layout.addToContents(new ScrollableLayout(this.minecraft, content, this.layout.getContentHeight()));

		LinearLayout footer = this.layout.addToFooter(LinearLayout.horizontal().spacing(8));
		this.doneButton = footer.addChild(Button.builder(CommonComponents.GUI_DONE, button -> {
			LegacyIslandsConfig.save(this.working.sanitize());
			this.onClose();
		}).width(100).build());
		footer.addChild(Button.builder(Component.translatable("legacy_islands.config.reset"), button -> {
			this.working = new IslandSettings();
			this.rebuildWidgets();
		}).width(100).build());
		footer.addChild(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose()).width(100).build());

		this.layout.visitWidgets(this::addRenderableWidget);
		this.repositionElements();
	}

	/** Adds a section title followed by one "label + number field" row per option. */
	private void addSection(GridLayout.RowHelper rows, String section, List<IntOption> options) {
		rows.addChild(new StringWidget(Component.translatable("legacy_islands.config.section." + section).withStyle(ChatFormatting.YELLOW), this.font), 2);
		for (IntOption option : options) {
			Component label = Component.translatable("legacy_islands.config." + option.key());
			rows.addChild(new StringWidget(LABEL_WIDTH, 20, label, this.font));

			EditBox field = new EditBox(this.font, FIELD_WIDTH, 20, label);
			field.setMaxLength(6);
			field.setValue(Integer.toString(option.getter().applyAsInt(this.working)));
			field.setTooltip(Tooltip.create(Component.translatable("legacy_islands.config." + option.key() + ".tooltip")));
			field.setResponder(text -> this.onFieldChanged(field, option, text));
			rows.addChild(field);
		}
	}

	/** Stores valid numbers right away and blocks "Done" while any field is invalid. */
	private void onFieldChanged(EditBox field, IntOption option, String text) {
		boolean valid;
		try {
			int value = Integer.parseInt(text.trim());
			valid = value >= option.min() && value <= option.max();
			if (valid) {
				option.setter().accept(this.working, value);
			}
		} catch (NumberFormatException e) {
			valid = false;
		}

		field.setTextColor(valid ? NORMAL_COLOR : ERROR_COLOR);
		if (valid) {
			this.invalidFields.remove(field);
		} else if (!this.invalidFields.contains(field)) {
			this.invalidFields.add(field);
		}
		if (this.doneButton != null) {
			this.doneButton.active = this.invalidFields.isEmpty();
		}
	}

	@Override
	protected void repositionElements() {
		this.scrollArea.setMaxHeight(this.layout.getContentHeight());
		this.scrollArea.setMinHeight(this.layout.getContentHeight());
		this.layout.arrangeElements();
		this.scrollArea.arrangeElements();
		this.scrollArea.setPosition(this.width / 2 - this.scrollArea.getWidth() / 2, this.layout.getHeaderHeight());
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}
}
