package com.ayoshiko.productivebeesgenesis.client.screen;

import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerFilterScreen;
import com.ayoshiko.productivebeesgenesis.config.BalancePreset;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.config.ServerConfigRuntime;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Forge 1.20.1 config editor with a two-pane layout: categories on the left and
 * the values of the selected category on the right. Values are still validated
 * by their original Forge value specifications.
 */
class ForgeConfigEditor extends Screen {

    private static final ForgeConfigSpec[] SPECS = {
            ModConfig.CLIENT_SPEC,
            ModConfig.COMMON_SPEC,
            ModConfig.GAMEPLAY_SERVER_SPEC,
            ModConfig.MACHINES_SERVER_SPEC,
            ModConfig.CAPACITIES_SERVER_SPEC
    };
    private static final String[] CATEGORY_KEYS = {"client", "common", "gameplay", "machines", "capacities"};

    private static final int TOP = 42;
    private static final int ROW = 25;
    private static final int TAB_SPACING = 22;
    private static final String PREFIX = "productivebeesgenesis.configuration.";

    private final Screen parent;
    private int category;
    private final Deque<Page> stack = new ArrayDeque<>();
    private int page;
    private final ForgeConfigEdits edits = new ForgeConfigEdits();
    private boolean invalid;
    private final List<Integer> rowYPositions = new ArrayList<>();
    private int leftX;
    private int leftWidth;
    private int rightX;
    private int rightWidth;

    private record Page(ForgeConfigSpec spec, UnmodifiableConfig values, Component title) {
    }

    ForgeConfigEditor(Screen parent) {
        super(Component.translatable("productivebeesgenesis.config.title"));
        this.parent = parent;
    }

    /** Variant used by subclasses that open a specific spec/section directly. */
    ForgeConfigEditor(Screen parent, ForgeConfigSpec spec, UnmodifiableConfig values, Component title) {
        super(title);
        this.parent = parent;
        if (spec != null && values != null) {
            category = Math.max(0, Arrays.asList(SPECS).indexOf(spec));
            this.stack.push(new Page(spec, values, title));
        }
    }

    private UnmodifiableConfig activeValues() {
        return stack.isEmpty() ? SPECS[category].getValues() : stack.peek().values();
    }

    private ForgeConfigSpec activeSpec() {
        return stack.isEmpty() ? SPECS[category] : stack.peek().spec();
    }

    private Component categoryLabel(int index) {
        return Component.translatable("productivebeesgenesis.config." + CATEGORY_KEYS[index]);
    }

    @Override
    protected void init() {
        rowYPositions.clear();
        int contentWidth = Math.min(920, width - 16);
        int contentLeft = (width - contentWidth) / 2;
        leftX = contentLeft;
        String filterKey = PREFIX + "myriad_creations_filter";
        int labelWidth = font.width(Component.translatable(filterKey));
        for (int i = 0; i < SPECS.length; i++) {
            labelWidth = Math.max(labelWidth, font.width(categoryLabel(i)));
        }
        // Leave room for the page controls and numeric values at Minecraft's minimum GUI size.
        leftWidth = Math.min(contentWidth - 164, Math.max(labelWidth + 10, Math.min(148, contentWidth / 4)));
        rightX = leftX + leftWidth + 18;
        rightWidth = contentLeft + contentWidth - rightX;

        int y = TOP;
        for (int i = 0; i < SPECS.length; i++) {
            final int index = i;
            Button button = Button.builder(categoryLabel(i), b -> {
                if (!commit()) return;
                category = index;
                stack.clear();
                page = 0;
                rebuildWidgets();
            }).bounds(leftX, y, leftWidth, 20).build();
            button.active = canEdit(SPECS[i]);
            if (SPECS[i] == ModConfig.GAMEPLAY_SERVER_SPEC) {
                button.setTooltip(tooltip(PREFIX + "gameplay.other"));
            }
            addRenderableWidget(button);
            y += TAB_SPACING;
        }
        Button filter = Button.builder(Component.translatable(filterKey), b -> {
            if (commit()) minecraft.setScreen(new DesignerFilterScreen(this));
        }).bounds(leftX, y + 4, leftWidth, 20).tooltip(tooltip(filterKey)).build();
        filter.active = minecraft.getConnection() != null && ModConfig.areServerSpecsLoaded();
        addRenderableWidget(filter);

        if (!stack.isEmpty()) {
            addRenderableWidget(Button.builder(Component.translatable("productivebeesgenesis.config.back"), b -> {
                if (commit()) back();
            }).bounds(leftX, height - 52, leftWidth, 20).build());
        }

        int rows = Math.max(1, (height - TOP - 58) / ROW);
        // Filter changes need a server-issued baseline and acknowledgement. Keep a single entry point.
        List<Map.Entry<String, Object>> entries = activeValues().valueMap().entrySet().stream()
                .filter(entry -> !entry.getKey().equals("myriad_creations_filter"))
                .toList();
        int pages = Math.max(1, (entries.size() + rows - 1) / rows);
        page = Math.min(page, pages - 1);

        int rowY = TOP;
        for (int i = page * rows; i < Math.min(entries.size(), (page + 1) * rows); i++) {
            rowYPositions.add(rowY);
            Map.Entry<String, Object> entry = entries.get(i);
            String key = entry.getKey();
            Object raw = entry.getValue();
            if (raw instanceof UnmodifiableConfig section) {
                Component label = Component.translatable(PREFIX + key);
                addRenderableWidget(Button.builder(label, b -> {
                    if (!commit()) return;
                    stack.push(new Page(activeSpec(), section, label));
                    page = 0;
                    rebuildWidgets();
                }).bounds(rightX, rowY, rightWidth, 20).tooltip(tooltip(PREFIX + key)).build());
            } else if (raw instanceof ForgeConfigSpec.ConfigValue<?> value) {
                addValue(value, key, rowY);
            }
            rowY += ROW;
        }

        if (pages > 1) {
            addRenderableWidget(Button.builder(Component.literal("<"), b -> {
                if (!commit()) return;
                page = Math.max(0, page - 1);
                rebuildWidgets();
            }).bounds(rightX, height - 52, 36, 20).build()).active = page > 0;
            addRenderableWidget(new StringWidget(rightX + 38, height - 52, 52, 20,
                    Component.literal((page + 1) + " / " + pages), font));
            addRenderableWidget(Button.builder(Component.literal(">"), b -> {
                if (!commit()) return;
                page = Math.min(pages - 1, page + 1);
                rebuildWidgets();
            }).bounds(rightX + 92, height - 52, 36, 20).build()).active = page + 1 < pages;
        }

        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(width / 2 - 154, height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> {
            edits.clear();
            invalid = false;
            if (stack.isEmpty()) minecraft.setScreen(parent);
            else back();
        }).bounds(width / 2 + 4, height - 28, 150, 20).build());
    }

    private static Tooltip tooltip(String translation) {
        return Tooltip.create(Component.translatable(I18n.exists(translation + ".tooltip")
                ? translation + ".tooltip" : translation));
    }

    private boolean canEdit(ForgeConfigSpec spec) {
        return spec.isLoaded() && (!ModConfig.isServerSpec(spec) || minecraft.hasSingleplayerServer());
    }

    private void back() {
        stack.pop();
        page = 0;
        rebuildWidgets();
    }

    private void addValue(ForgeConfigSpec.ConfigValue<?> value, String key, int y) {
        Object current = value.get();
        ForgeConfigSpec.ValueSpec rule = activeSpec().getSpec().get(value.getPath());
        String translation = rule.getTranslationKey() == null ? PREFIX + key : rule.getTranslationKey();
        Component label = Component.translatable(translation);

        if (current instanceof List<?> list && activeSpec() == ModConfig.CAPACITIES_SERVER_SPEC) {
            addRenderableWidget(Button.builder(label, b -> {
                if (commit()) {
                    minecraft.setScreen(new FactoryCapacityScreen(this, label, key, list, rule,
                            changed -> update(value, changed)));
                }
            }).tooltip(tooltip(translation)).bounds(rightX, y, rightWidth, 20).build());
        } else if (current instanceof Boolean flag) {
            int actionWidth = Math.min(148, Math.max(54, rightWidth / 3));
            addRowLabel(translation, y, rightWidth - actionWidth - 8);
            addRenderableWidget(Button.builder(
                    Component.translatable(flag ? "options.on" : "options.off"),
                    b -> {
                        if (update(value, !flag)) rebuildWidgets();
                    }).tooltip(tooltip(translation))
                    .bounds(rightX + rightWidth - actionWidth, y, actionWidth, 20).build());
        } else if (current instanceof Enum<?> enumeration) {
            int actionWidth = Math.min(220, Math.max(76, rightWidth / 2));
            addRowLabel(translation, y, rightWidth - actionWidth - 8);
            Tooltip details = current instanceof BalancePreset balance
                    ? Tooltip.create(Component.translatable(translation + ".tooltip").append("\n\n")
                            .append(Component.translatable(balance.getTooltipKey())))
                    : tooltip(translation);
            addRenderableWidget(Button.builder(
                    current instanceof BalancePreset balance
                            ? Component.translatable(balance.getTranslationKey())
                            : Component.literal(enumeration.name()),
                    b -> {
                        if (current instanceof BalancePreset balance) {
                            if (!commit()) return;
                            minecraft.setScreen(new BalancePresetSelectionScreen(this,
                                    Arrays.stream(BalancePreset.values()).filter(rule::test).toList(),
                                    balance, selected -> update(value, selected)));
                        } else {
                            Object[] all = enumeration.getDeclaringClass().getEnumConstants();
                            if (update(value, all[(enumeration.ordinal() + 1) % all.length])) rebuildWidgets();
                        }
                    }).tooltip(details)
                    .bounds(rightX + rightWidth - actionWidth, y, actionWidth, 20).build());
        } else {
            int preferred = Math.max(Math.max(110, rightWidth * 2 / 5), font.width(label) + 8);
            int labelWidth = Math.min(260, Math.min(rightWidth - 58, preferred));
            addRowLabel(translation, y, labelWidth - 8);
            EditBox input = new EditBox(font, rightX + labelWidth, y, rightWidth - labelWidth, 20, label);
            input.setMaxLength(32767);
            input.setValue(edits.text(value));
            input.setResponder(text -> input.setTextColor(edits.edit(value, text, rule) ? 0xFFFFFF : 0xFF5555));
            input.setTooltip(tooltip(translation));
            addRenderableWidget(input);
        }
    }

    private void addRowLabel(String translation, int y, int labelWidth) {
        StringWidget widget = rowLabel(rightX, y, labelWidth, Component.translatable(translation), font);
        widget.setTooltip(tooltip(translation));
        addRenderableWidget(widget);
    }

    // The 1.20.1 StringWidget draws its entire message even when it exceeds the widget bounds.
    static StringWidget rowLabel(int x, int y, int width, Component label, Font font) {
        return new StringWidget(x, y, width, 20, label, font) {
            @Override
            public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
                if (getFont().width(getMessage()) <= getWidth()) {
                    super.renderWidget(graphics, mouseX, mouseY, partialTick);
                    return;
                }
                var lines = getFont().split(getMessage(), getWidth());
                int lineHeight = getFont().lineHeight;
                if (lines.size() * lineHeight > getHeight()) {
                    renderScrollingString(graphics, getFont(), 0, getColor());
                    return;
                }
                int top = getY() + (getHeight() - lines.size() * lineHeight) / 2;
                for (var line : lines) {
                    graphics.drawString(getFont(), line, getX(), top, getColor());
                    top += lineHeight;
                }
            }
        }.alignLeft();
    }

    private boolean commit() {
        return update(null, null);
    }

    private boolean update(ForgeConfigSpec.ConfigValue<?> extra, Object selected) {
        boolean changed = !edits.isEmpty() || extra != null;
        invalid = changed && (!canEdit(activeSpec()) || !edits.apply(activeSpec(), extra, selected));
        if (invalid) return false;
        if (changed && activeSpec() != ModConfig.CLIENT_SPEC) saveActiveSpec();
        return true;
    }

    private void saveActiveSpec() {
        ForgeConfigSpec spec = activeSpec();
        if (!spec.isLoaded()) {
            return;
        }
        spec.save();
        if (ModConfig.isServerSpec(spec) && minecraft != null) {
            var server = minecraft.getSingleplayerServer();
            if (server != null) {
                ServerConfigRuntime.refreshSavedConfig(server);
            }
        }
    }

    @Override
    public void onClose() {
        if (commit()) minecraft.setScreen(parent);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        int leftY = TOP;
        leftY += category * TAB_SPACING;
        graphics.fill(leftX - 3, leftY - 1, leftX + leftWidth + 3, leftY + 21, 0x44FFC800);
        for (int i = 0; i < rowYPositions.size(); i++) {
            int y = rowYPositions.get(i);
            if ((i & 1) == 0) {
                graphics.fill(rightX - 6, y - 1, rightX + rightWidth + 6, y + 21, 0x22000000);
            }
            graphics.fill(rightX - 6, y + 22, rightX + rightWidth + 6, y + 23, 0x22333333);
        }
        super.render(graphics, mouseX, mouseY, partialTick);

        Component path = stack.isEmpty()
                ? categoryLabel(category)
                : Component.empty().append(categoryLabel(category)).append(" / ").append(stack.peek().title());
        graphics.drawCenteredString(font, title, width / 2, 5, 0xFFFFFF);
        graphics.drawCenteredString(font, path, width / 2, 17, 0xFFA0A0A0);
        if (invalid) {
            graphics.drawCenteredString(font, Component.translatable("productivebeesgenesis.config.invalid_value"),
                    width / 2, 29, 0xFF5555);
        }
    }
}
