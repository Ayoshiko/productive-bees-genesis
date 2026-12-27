package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.client.screen.CustomConfigScreenFactory;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiPinButton;
import com.ayoshiko.productivebeesgenesis.client.screen.PinnableGuiWindow;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerFilterScreen;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.inventory.CustomWindowData;
import com.ayoshiko.productivebeesgenesis.resource.ResourceExactAmounts;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import com.electronwill.nightconfig.core.CommentedConfig;
import mekanism.client.gui.IGuiWrapper;
import mekanism.common.inventory.container.SelectedWindowData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.config.ConfigTracker;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Drive the actual Forge widgets and wait for their rendered frames in the isolated client. */
final class PortScreenSmoke {
    private static final String SECTION = "productivebeesgenesis.configuration.mek_port_visualization";
    private static final String FILTER = "productivebeesgenesis.configuration.myriad_creations_filter";
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private Screen title;
    private Screen config;
    private DesignerFilterScreen filter;
    private Screen waiting;
    private String capture;
    private int frames;
    private long openedAt;
    private boolean backgroundMarked;

    boolean advance(Minecraft client, Map<String, Object> report) throws ReflectiveOperationException {
        if (waiting != null) {
            check(client.screen == waiting, "Unexpected screen before rendering " + capture);
            return false;
        }
        if (config == null) {
            report.put("screens", evidence);
            evidence.put("language", client.getLanguageManager().getSelected());
            title = client.screen;
            verifyWindow(client);
            if (ModList.get().isLoaded("jei")) {
                Class<?> index = Class.forName("mezz.jei.gui.ingredients.IngredientFilter");
                index.getDeclaredField("productivebeesgenesis$indexedBeeNames");
                evidence.put("jeiIndexTransformed", true);
            }
            config = new CustomConfigScreenFactory().createScreen(null, title);
            client.setScreen(config);
            check(client.screen == config && client.getConnection() == null, "Expected an offline config screen");
            check(!button(config, FILTER).active, "An offline filter must not send server requests");
            check(button(config, "productivebeesgenesis.config.gameplay").getTooltip() != null
                            && I18n.exists("productivebeesgenesis.configuration.gameplay.other.tooltip")
                            && I18n.exists("designer.error.invalid_project"),
                    "Missing gameplay category help or designer validation message");
            evidence.put("gameplayHelpAndDesignerError", true);
            verifyConfig(client);
            awaitFrame(config, "port-config");
            return false;
        }
        if (filter == null) {
            button(config, "gui.cancel").onPress();
            check(client.screen == config, "Cancel did not return to the config root");
            button(config, "gui.cancel").onPress();
            check(client.screen == title, "Cancel did not return to the title screen");
            filter = new DesignerFilterScreen(title);
            client.setScreen(filter);
            check(!button(filter, "designer.save").active, "Offline filter offered a save without a baseline");
            search(filter).setValue("test:bee");
            filter.resize(client, 320, 240);
            checkFrame(filter);
            check(search(filter).getValue().equals("test:bee"), "Resizing the designer lost its search field");
            filter.resize(client, client.getWindow().getGuiScaledWidth(), client.getWindow().getGuiScaledHeight());
            checkFrame(filter);
            button(filter, "designer.filter_preview").onPress();
            check(search(filter).getValue().equals("test:bee") && !button(filter, "designer.save").active,
                    "Switching tabs lost the search field or enabled offline save");
            button(filter, "designer.filter_list").onPress();
            check(search(filter).getValue().equals("test:bee"), "Returning from preview lost the search field");
            search(filter).setValue("");
            evidence.put("filterSearchResizeAndPreview", true);
            filter.tick();
            awaitFrame(filter, "port-filter");
            return false;
        }
        if (client.screen == filter) {
            filter.onClose();
            check(client.screen == title, "Unmodified filter failed to restore its parent");
            evidence.put("offlineFilter", true);
            awaitFrame(title, "machine widgets");
            return false;
        }
        check(client.screen == title && evidence.containsKey("port-apiary"), "Machine windows were not verified");
        return true;
    }

    private void awaitFrame(Screen screen, String name) {
        waiting = screen;
        capture = name;
        frames = 0;
        openedAt = net.minecraft.Util.getMillis();
    }

    void beforeRender(ScreenEvent.Render.Pre event) {
        if (filter != null && event.getScreen() == filter && waiting == filter) {
            // The offline designer must repaint the entire previous frame, including the outer margin.
            event.getGuiGraphics().fill(0, 0, 2, 2, 0xFFFF00FF);
            event.getGuiGraphics().flush();
            backgroundMarked = true;
        }
    }

    void rendered(ScreenEvent.Render.Post event) throws IOException, ReflectiveOperationException {
        if (waiting == null || event.getScreen() != waiting || ++frames < 4
                || net.minecraft.Util.getMillis() - openedAt < 350) return;
        Minecraft client = Minecraft.getInstance();
        if (waiting == title) {
            verifyMachines(client, event);
            waiting = null;
            return;
        }
        event.getGuiGraphics().flush();
        try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
            image.writeToFile(client.gameDirectory.toPath().resolve(capture + ".png"));
            if (waiting == filter) {
                check(backgroundMarked && (image.getPixelRGBA(0, 0) & 0xFFFFFF) != 0xFF00FF,
                        "The previous frame is still visible behind the offline designer");
                evidence.put("designerBackgroundRepainted", true);
            }
        }
        evidence.put(capture, waiting.width + "x" + waiting.height);
        waiting = null;
    }

    private void verifyMachines(Minecraft client, ScreenEvent.Render.Post event) throws ReflectiveOperationException, IOException {
        // Mekanism's fuel tooltip and machine constructors read SERVER values. Use the registered
        // schemas in memory only for this frame, after exercising the unconnected config screens.
        var defaults = new ArrayList<ForgeConfigSpec>();
        var fixtureMods = Set.of("mekanism", "productivebeesgenesis", "productivebees");
        try {
            for (var config : ConfigTracker.INSTANCE.configSets().get(net.minecraftforge.fml.config.ModConfig.Type.SERVER)) {
                if (!fixtureMods.contains(config.getModId()) || !(config.getSpec() instanceof ForgeConfigSpec spec)
                        || spec.isLoaded()) continue;
                var values = CommentedConfig.inMemory();
                spec.correct(values);
                defaults.add(spec);
                spec.setConfig(values);
            }
            evidence.put("inMemoryMachineServerSpecs", defaults.size());
            verifyChemicalGauge(client);
            new PortMachineScreenSmoke(client, event.getGuiGraphics(), evidence).verify();
        } finally {
            for (var spec : defaults) spec.setConfig(null);
        }
    }

    private void verifyConfig(Minecraft client) {
        var configValues = ModConfig.CLIENT;
        int range = configValues.portColorRenderRange.get();
        boolean color = configValues.showPortColors.get();
        String toggle = color ? "options.on" : "options.off";
        int edited = range == 31 ? 30 : 31;
        try {
            checkWidgets(config);
            config.resize(client, 320, 240);
            checkWidgets(config);
            button(config, SECTION).onPress();
            checkWidgets(config);
            input(config).setValue("33");
            button(config, toggle).onPress();
            button(config, "gui.done").onPress();
            check(client.screen == config && input(config).getValue().equals("33")
                    && range == configValues.portColorRenderRange.get() && color == configValues.showPortColors.get(),
                    "Out-of-range input was saved, lost or allowed another change");
            input(config).setValue(Integer.toString(edited));
            config.resize(client, client.getWindow().getGuiScaledWidth(), client.getWindow().getGuiScaledHeight());
            checkWidgets(config);
            check(input(config).getValue().equals(Integer.toString(edited)), "Resize discarded the draft");
            button(config, toggle).onPress();
            check(configValues.portColorRenderRange.get() == edited && configValues.showPortColors.get() != color,
                    "Toggle failed to apply the draft and flag together");
            input(config).setValue(Integer.toString(range));
            button(config, "gui.cancel").onPress();
            button(config, SECTION).onPress();
            check(configValues.portColorRenderRange.get() == edited && input(config).getValue().equals(Integer.toString(edited)),
                    "Cancel committed an unsubmitted text field");
            evidence.put("configDraftToggleCancelAndResize", true);
        } finally {
            check(configValues.update(Map.of(configValues.showPortColors, color, configValues.portColorRenderRange, range)),
                    "Could not restore the client config draft");
            config.resize(client, client.getWindow().getGuiScaledWidth(), client.getWindow().getGuiScaledHeight());
        }
    }

    private void verifyWindow(Minecraft client) {
        IGuiWrapper gui = () -> client.font;
        var data = windowData("window_ae_input");
        var other = windowData("window_feeder");
        var original = data.getLastPosition();
        var untouched = other.getLastPosition();
        var window = new PinnableGuiWindow(gui, 0, 0, 100, 64, data);
        boolean before = window.isPinned();
        boolean otherPinned = new PinnableGuiWindow(gui, 0, 0, 100, 64, other).isPinned();
        try {
            new GuiPinButton(gui, 0, 0, window).onClick(1, 1, 0);
            data.updateLastPosition(17, 23);
            var reopened = new PinnableGuiWindow(gui, 0, 0, 100, 64, windowData("window_ae_input"));
            check(window.isPinned() != before && reopened.isPinned() == window.isPinned(),
                    "AE pin before=" + before + ", clicked=" + window.isPinned() + ", reopened=" + reopened.isPinned());
            check(reopened.getX() == 17 && reopened.getY() == 23,
                    "AE window reopened at " + reopened.getX() + "," + reopened.getY() + " instead of 17,23");
            if (reopened.isPinned()) {
                check(!reopened.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0), "Pinned window consumed Escape");
            }
            check(other.getLastPosition().equals(untouched)
                    && new PinnableGuiWindow(gui, 0, 0, 100, 64, other).isPinned() == otherPinned,
                    "AE and feeder windows share a pin or position");
            evidence.put("windowPinPositionIsolation", true);
        } finally {
            data.updateLastPosition(original.x(), original.y());
            if (window.isPinned() != before) window.togglePinned();
            data.getLastPosition();
        }
    }

    private static SelectedWindowData windowData(String name) {
        var data = new SelectedWindowData(SelectedWindowData.WindowType.UNSPECIFIED);
        ((CustomWindowData) data).productivebeesgenesis$setCustomSaveName(name);
        return data;
    }

    private void verifyChemicalGauge(Minecraft client) throws ReflectiveOperationException {
        var type = Class.forName("com.ayoshiko.productivebeesgenesis.client.resource.GuiResourceChemicalGauge");
        var ctor = type.getDeclaredConstructor(IGuiWrapper.class, int.class, int.class);
        ctor.setAccessible(true);
        var gauge = (mekanism.client.gui.element.gauge.GuiGauge<?>) ctor.newInstance((IGuiWrapper) () -> client.font, 0, 0);
        var display = type.getDeclaredMethod("display", ResourceKey.class, BigInteger.class, long.class);
        display.setAccessible(true);
        var helper = (mekanism.client.jei.interfaces.IJEIIngredientHelper) gauge;
        var chemicals = com.ayoshiko.productivebeesgenesis.port.ForgeChemicals.REGISTRY;
        var examples = new java.util.EnumMap<mekanism.api.chemical.ChemicalType, net.minecraft.resources.ResourceLocation>(
                mekanism.api.chemical.ChemicalType.class);
        for (var chemical : chemicals) {
            if (chemical.getRegistryName().getNamespace().equals("mekanism")) {
                examples.putIfAbsent(mekanism.api.chemical.ChemicalType.getTypeFor(chemical), chemical.getRegistryName());
            }
        }
        check(examples.size() == 4, "Expected native examples for all four chemical registries");
        for (var id : examples.values()) {
            var key = ResourceKey.chemical(id);
            display.invoke(gauge, key, BigInteger.valueOf(50), 100L);
            check(gauge.visible && gauge.getScaledLevel() == 21 && gauge.getIcon() != null
                    && helper.getIngredient(2, 2).isPresent() && !gauge.getTooltipText().isEmpty(),
                    "Incorrect chemical gauge snapshot for " + id);
            display.invoke(gauge, key, BigInteger.valueOf(150), 100L);
            check(gauge.getScaledLevel() == 42, "Overflowing gauge for " + id);
            display.invoke(gauge, ResourceTypes.EMC, ResourceExactAmounts.MAX_VALUE, 100L);
            check(!gauge.visible && gauge.getScaledLevel() == 0 && helper.getIngredient(2, 2).isEmpty(),
                    "Switching to a large EMC balance retained a chemical for " + id);
            display.invoke(gauge, key, BigInteger.ZERO, 100L);
            check(gauge.visible && gauge.getScaledLevel() == 0 && helper.getIngredient(2, 2).isEmpty(),
                    "Empty chemical gauge retains an ingredient for " + id);
        }
        display.invoke(gauge, ResourceKey.energy(), BigInteger.valueOf(50), 100L);
        check(!gauge.visible && helper.getIngredient(2, 2).isEmpty(), "Gauge retained a chemical after selecting energy");
        evidence.put("chemicalGaugeTypes", examples.size());
        evidence.put("chemicalGaugeEmcDigits", ResourceExactAmounts.MAX_DECIMAL_DIGITS);
    }

    private static Button button(Screen screen, String translation) {
        String label = I18n.get(translation);
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals(label)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing button " + translation));
    }

    private static EditBox input(Screen screen) {
        var fields = screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
        check(fields.size() == 1, "Expected exactly one render range field");
        return fields.get(0);
    }

    private static EditBox search(Screen screen) {
        return screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .filter(field -> field.getMessage().getString().equals(I18n.get("designer.search"))).findFirst()
                .orElseThrow(() -> new AssertionError("Missing filter search field"));
    }

    private static void checkFrame(DesignerFilterScreen filter) {
        var area = filter.editorBounds();
        check(area.getWidth() > 0 && area.getHeight() > 0 && area.getX() >= 0 && area.getY() >= 0
                && area.getX() + area.getWidth() <= filter.width && area.getY() + area.getHeight() <= filter.height,
                "Designer filter frame out of bounds at " + filter.width + "x" + filter.height);
    }

    private static void checkWidgets(Screen screen) {
        var filter = button(screen, FILTER);
        check(Minecraft.getInstance().font.width(filter.getMessage()) + 6 <= filter.getWidth(),
                "Filter navigation label is clipped at " + screen.width + "x" + screen.height);
        var seen = new ArrayList<AbstractWidget>();
        for (var child : screen.children()) {
            if (!(child instanceof AbstractWidget widget) || !widget.visible) continue;
            int x = widget.getX();
            int y = widget.getY();
            int right = x + widget.getWidth();
            int bottom = y + widget.getHeight();
            String label = widget.getMessage().getString();
            check(x >= 0 && y >= 0 && right > x && bottom > y && right <= screen.width && bottom <= screen.height,
                    "Config widget outside screen: " + label);
            for (var previous : seen) {
                check(right <= previous.getX() || bottom <= previous.getY()
                        || previous.getX() + previous.getWidth() <= x || previous.getY() + previous.getHeight() <= y,
                        "Overlapping config widgets: " + label + " and " + previous.getMessage().getString());
            }
            seen.add(widget);
        }
    }

    private static void check(boolean valid, String detail) {
        if (!valid) throw new AssertionError(detail);
    }
}
