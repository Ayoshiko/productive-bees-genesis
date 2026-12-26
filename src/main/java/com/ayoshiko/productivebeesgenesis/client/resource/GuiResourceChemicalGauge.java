package com.ayoshiko.productivebeesgenesis.client.resource;

import com.ayoshiko.productivebeesgenesis.port.ForgeChemicals;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.ChemicalType;
import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.gauge.GaugeType;
import mekanism.client.gui.element.gauge.GuiGauge;
import mekanism.client.jei.interfaces.IJEIIngredientHelper;
import mekanism.client.render.MekanismRenderer;
import mekanism.common.MekanismLang;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.util.ChemicalUtil;
import mekanism.common.util.text.TextUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.chat.Component;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** A snapshot has no tank index. Use Mekanism's gauge renderer without its dropper actions. */
final class GuiResourceChemicalGauge extends GuiGauge<Chemical<?>> implements IJEIIngredientHelper {
    private ChemicalStack<?> stack;
    private long capacity;

    GuiResourceChemicalGauge(IGuiWrapper gui, int x, int y) {
        super(GaugeType.SMALL, gui, x, y, 18, 44);
    }

    void display(ResourceKey key, BigInteger amount, long capacity) {
        var id = ResourceTypes.chemicalId(key);
        visible = id != null && ForgeChemicals.REGISTRY.containsKey(id);
        // A selected EMC balance can exceed long. Only registered chemicals use Mekanism's long amounts.
        stack = visible && amount.signum() > 0
                ? ForgeChemicals.stack(ForgeChemicals.REGISTRY.get(id), amount.longValueExact()) : null;
        this.capacity = Math.max(1, capacity);
    }

    @Override public int getScaledLevel() {
        if (stack == null) return 0;
        return (int) Math.round(Math.min(1D, (double) stack.getAmount() / capacity) * (height - 2));
    }

    @Override public TextureAtlasSprite getIcon() {
        return stack == null ? null : MekanismRenderer.getChemicalTexture(stack.getType());
    }

    @Override protected void applyRenderColor(GuiGraphics graphics) {
        if (stack != null) MekanismRenderer.color(graphics, stack);
    }

    @Override public Component getLabel() { return null; }

    @Override public List<Component> getTooltipText() {
        if (stack == null) return List.of(MekanismLang.EMPTY.translate());
        var lines = new ArrayList<Component>();
        lines.add(MekanismLang.GENERIC_STORED_MB.translate(stack.getType(), TextUtils.format(stack.getAmount())));
        ChemicalUtil.addChemicalDataToTooltip(lines, stack.getType(), Minecraft.getInstance().options.advancedItemTooltips);
        return lines;
    }

    @Override public TransmissionType getTransmission() {
        if (stack == null) return null;
        return switch (ChemicalType.getTypeFor(stack)) {
            case GAS -> TransmissionType.GAS;
            case INFUSION -> TransmissionType.INFUSION;
            case PIGMENT -> TransmissionType.PIGMENT;
            case SLURRY -> TransmissionType.SLURRY;
        };
    }

    @Override public Optional<?> getIngredient(double mouseX, double mouseY) {
        return Optional.ofNullable(stack);
    }

    @Override public Rect2i getIngredientBounds(double mouseX, double mouseY) {
        return new Rect2i(getX() + 1, getY() + 1, width - 2, height - 2);
    }
}
