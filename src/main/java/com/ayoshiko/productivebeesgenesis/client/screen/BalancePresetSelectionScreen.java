package com.ayoshiko.productivebeesgenesis.client.screen;

import com.ayoshiko.productivebeesgenesis.config.BalancePreset;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;

/** List-style selector that exposes every balance profile and its description at once. */
final class BalancePresetSelectionScreen extends Screen {

	private static final String SELECTOR_PREFIX =
			"productivebeesgenesis.configuration.balance.profile.selector.";

	private final Screen parent;
	private final List<BalancePreset> presets;
	private final BalancePreset current;
	private final Consumer<BalancePreset> onSelected;

	BalancePresetSelectionScreen(
			Screen parent,
			List<BalancePreset> presets,
			BalancePreset current,
			Consumer<BalancePreset> onSelected) {
		super(
				Component.translatable(SELECTOR_PREFIX + "title"));
		this.parent = parent;
		this.presets = List.copyOf(presets);
		this.current = current;
		this.onSelected = onSelected;
	}

	@Override
	protected void init() {
		int y = 35;
		for (BalancePreset preset : presets) {
			Component tooltipText = Component.empty()
					.append(presetName(preset))
					.append(Component.literal("\n\n"))
					.append(Component.translatable(preset.getTooltipKey()));
			Tooltip tooltip = Tooltip.create(tooltipText);
			StringWidget label = ForgeConfigEditor.rowLabel(width / 2 - 155, y,
					Button.DEFAULT_WIDTH, presetName(preset), font);
			label.setTooltip(tooltip);

			Button selectButton = Button.builder(
					Component.translatable(SELECTOR_PREFIX
							+ (preset == current ? "selected" : "select")),
					button -> select(preset))
					.tooltip(tooltip)
					.width(Button.DEFAULT_WIDTH)
					.build();
			selectButton.active = preset != current;
			addRenderableWidget(label);
			selectButton.setX(width / 2 + 5);
			selectButton.setY(y);
			addRenderableWidget(selectButton);
			y += 25;
		}
		addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose())
				.bounds(width / 2 - 75, height - 28, 150, 20).build());
	}

	@Override public void onClose() { minecraft.setScreen(parent); }
	@Override public void render(GuiGraphics g, int x, int y, float partial) { renderBackground(g); super.render(g,x,y,partial); g.drawCenteredString(font,title,width/2,15,0xFFFFFF); }
	private void select(BalancePreset preset) {
		onSelected.accept(preset);
		minecraft.setScreen(parent);
	}

	private static Component presetName(BalancePreset preset) {
		return Component.translatable(preset.getTranslationKey());
	}
}
