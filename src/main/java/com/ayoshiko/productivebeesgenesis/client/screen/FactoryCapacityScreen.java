package com.ayoshiko.productivebeesgenesis.client.screen;

import com.ayoshiko.productivebeesgenesis.config.FactoryTierKey;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** The TOML index identifies the tier. Keep the row count and order fixed while editing. */
final class FactoryCapacityScreen extends Screen {
    private final Screen parent;
    private final String group;
    private final List<String> initial;
    private final List<String> fields;
    private final ForgeConfigSpec.ValueSpec rule;
    private final Predicate<List<Integer>> save;
    private boolean invalid;

    FactoryCapacityScreen(Screen parent, Component title, String group, List<?> values,
            ForgeConfigSpec.ValueSpec rule, Predicate<List<Integer>> save) {
        super(title);
        this.parent = parent;
        this.group = group;
        this.rule = rule;
        this.save = save;
        initial = values.stream().map(String::valueOf).toList();
        fields = new ArrayList<>(initial);
    }

    @Override
    protected void init() {
        int cell = Math.min(190, (width - 24) / 2);
        int center = width / 2;
        int y = 32;
        for (FactoryTierKey tier : FactoryTierKey.groupTiers(group)) {
            int index = tier.groupIndex();
            Component label = Component.translatable("productivebeesgenesis.configuration.factory_tier."
                    + tier.configKey());
            var name = ForgeConfigEditor.rowLabel(center - 4 - cell, y, cell, label, font);
            name.setTooltip(Tooltip.create(label));
            addRenderableWidget(name);
            EditBox input = new EditBox(font, center + 4, y, cell, 20, label);
            input.setMaxLength(11);
            input.setValue(fields.get(index));
            input.setTooltip(Tooltip.create(Component.translatable(rule.getTranslationKey() + ".tooltip")));
            input.setResponder(text -> {
                fields.set(index, text);
                invalid = !fields.equals(initial) && ForgeConfigEdits.capacity(group, fields, rule).isEmpty();
            });
            addRenderableWidget(input);
            y += 25;
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(center - 154, height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> minecraft.setScreen(parent))
                .bounds(center + 4, height - 28, 150, 20).build());
    }

    @Override
    public void onClose() {
        // Legacy groups may predate the ordering rule. Never normalize or rewrite them on a mere visit.
        if (!initial.equals(fields) && !ForgeConfigEdits.capacity(group, fields, rule).filter(save).isPresent()) {
            invalid = true;
            return;
        }
        minecraft.setScreen(parent);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 12, 0xFFFFFF);
        if (invalid) {
            graphics.drawCenteredString(font, Component.translatable("productivebeesgenesis.config.invalid_value"),
                    width / 2, height - 44, 0xFF5555);
        }
    }
}
