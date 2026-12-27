package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerNativeBees;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.BeeDesignerScreen;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerFilterScreen;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerFormScreen;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerPreviewData;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.init.ModItems;
import com.electronwill.nightconfig.toml.TomlParser;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.setup.BeeReloadListener;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Open a real creative designer session and render the production preview with PB12's entity renderer. */
final class PortDesignerPreviewSmoke {
    private static final String PACKAGE = BeeDesignerScreen.class.getPackageName() + ".";
    private static final List<String> FILTER = List.of("example:energy", "productivebees:iron");
    private static final String MISSING = "genesis_port_smoke:textures/entity/missing_preview";
    private static final List<String> MODELS = List.of("default", "thicc", "default_crystal", "default_shell", "default_foliage",
            "elvis", "tiny", "translucent_with_center", "small", "slim", "minecraft:bee", "productivebees:bumble_bee");
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private final Map<String, Object> models = new LinkedHashMap<>();
    private CompletableFuture<Void> reload;
    private CompletableFuture<?> pending;
    private String world;
    private boolean started;
    private boolean used;
    private DesignerFilterScreen filter;
    private String filterBaseline;
    private long filterOpened;
    private boolean filterReopened;
    private BeeDesignerScreen editor;
    private JsonObject original;
    private CompoundTag liveBee;
    private Screen preview;
    private Object previousPreview;
    private boolean closing;
    private String frame;
    private long opened;
    private Throwable renderFailure;
    private int modelIndex;
    private boolean dragged;
    private int textureStep;
    private int[] firstFrame;

    boolean advance(Minecraft client, Map<String, Object> report) throws Exception {
        if (!Boolean.getBoolean("genesis.smoke.designer")) return true;
        if (renderFailure != null) throw new AssertionError("Preview failed: " + renderFailure, renderFailure);
        if (world == null) {
            report.put("designer", evidence);
            evidence.put("stage", "mount-examples");
            check(System.getProperty("genesis.smoke.oculusPack", "").isBlank(), "Use a dedicated designer profile");
            check(client.screen instanceof TitleScreen && client.level == null && !client.hasSingleplayerServer()
                    && client.getConnection() == null, "Designer needs a disconnected title screen");
            world = "genesis-designer-" + UUID.randomUUID();
            check(!client.getLevelSource().levelExists(world), "Unexpected existing designer world");
            evidence.put("world", world);
            reload = PortExampleResourceSmoke.mount(client, world);
            return false;
        }
        if (!reload.isDone() || client.getOverlay() != null) return false;
        if (!started) {
            reload.join();
            evidence.put("stage", "join-integrated-world");
            client.options.pauseOnLostFocus = false;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL, false,
                    new GameRules(), WorldDataConfiguration.DEFAULT);
            client.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(20261226L, false, false),
                    access -> access.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).createWorldDimensions());
            check(client.hasSingleplayerServer(), "Designer world or example pack failed to load");
            started = true;
            return false;
        }
        check(!(client.screen instanceof DisconnectedScreen || client.screen instanceof TitleScreen),
                "Lost the designer world at " + evidence.get("stage"));
        if (client.level == null || client.player == null || client.gameMode == null) return false;
        if (pending == null) {
            if (client.screen != null) return false;
            var server = client.getSingleplayerServer();
            check(server != null && client.getConnection() != null && client.getConnection().getConnection().isMemoryConnection(),
                    "Designer probe requires a local integrated server");
            UUID playerId = client.player.getUUID();
            evidence.put("stage", "equip-designer");
            pending = server.submit(() -> {
                check(world.equals(server.getWorldData().getLevelName()) && server.getWorldData().isFlatWorld(),
                        "Refusing to modify a non-fixture world");
                var player = server.getPlayerList().getPlayer(playerId);
                check(player != null && player.isCreative(), "Missing creative designer player");
                player.setItemSlot(EquipmentSlot.MAINHAND, ModItems.BEE_DESIGNER.get().getDefaultInstance());
                player.inventoryMenu.broadcastChanges();
            });
            return false;
        }
        if (!pending.isDone()) return false;
        pending.join();
        if (!used) {
            if (!client.player.getMainHandItem().is(ModItems.BEE_DESIGNER.get())) return false;
            if (filter == null) {
                evidence.put("stage", "verify-examples");
                PortExampleResourceSmoke.verify(client, evidence);
                liveBee = BeeReloadListener.INSTANCE.getData("example:energy").copy();
                filterOpened = Util.getMillis();
                evidence.put("stage", "filter-load");
                filter = new DesignerFilterScreen(null);
                client.setScreen(filter);
                return false;
            }
            if (!verifyFilter(client)) return false;
            MinecraftForge.EVENT_BUS.addListener(this::rendered);
            evidence.put("stage", "use-designer");
            check(client.gameMode.useItem(client.player, InteractionHand.MAIN_HAND).consumesAction(), "Designer item use was rejected");
            used = true;
            return false;
        }
        if (editor == null) {
            if (!(client.screen instanceof BeeDesignerScreen active)) return false;
            editor = active;
            check((boolean) field(editor, "canPublish"), "Creative integrated owner could not publish");
            evidence.put("stage", "network-detail");
            editor.loadBee("example:energy");
            return false;
        }
        if (original == null) {
            check(client.screen == editor, "Lost the editor while waiting for the source document");
            var document = (JsonObject) field(editor, "document");
            if (document == null) {
                evidence.put("status", field(editor, "status"));
                return false;
            }
            check("example:energy".equals(document.get("id").getAsString())
                    && document.getAsJsonObject("recipes").has("example:energy_production")
                    && BeeDesignerDocument.fingerprint(document).equals(document.get("baseline").getAsString()),
                    "Designer network response did not preserve the example document: " + document);
            evidence.remove("status");
            evidence.put("source", document.getAsJsonObject("_editor_origin").deepCopy());
            evidence.put("models", models);
            original = document.deepCopy();
            awaitFrame("editor");
            return false;
        }
        if (frame != null) return false;
        if (previousPreview != null) {
            // DesignerFormScreen deliberately defers setScreen during the animated page transition.
            check(field(previousPreview, "bee") == null && field(previousPreview, "yawSlider") == null
                    && field(previousPreview, "pitchSlider") == null, "Closing the previous preview kept an entity or slider");
            previousPreview = null;
        }
        if (preview != null && !dragged) {
            Object widget = field(preview, "preview");
            float yaw = (float) field(widget, "rotation");
            float pitch = (float) field(widget, "pitch");
            var area = area();
            verifyAngles(widget, "beforeDrag");
            check(preview.mouseDragged(area.x, area.y, 0, 72, -16) && yaw != (float) field(widget, "rotation")
                            && pitch != (float) field(widget, "pitch"),
                    "Dragging the real preview did not change its orientation");
            verifyAngles(widget, "afterDrag");
            dragged = true;
            awaitFrame("rotated");
            return false;
        }
        if (modelIndex == 1) {
            if (textureStep < 2) {
                var draft = (JsonObject) field(preview, "document");
                if (textureStep++ == 0) {
                    draft.getAsJsonObject("definition").addProperty("beeTexture", MISSING);
                    awaitFrame("missing");
                } else {
                    draft.add("definition", draft("default").get("definition"));
                    awaitFrame("restored");
                }
                return false;
            }
            var area = area();
            check(preview.mouseDragged(area.x, area.y, 0, 4096, 4096), "Large drag was ignored");
            Object widget = field(preview, "preview");
            verifyAngles(widget, "largeDrag");
            check((float) field(widget, "pitch") == -65, "Large drag did not clamp the pitch");
        }
        if (modelIndex < MODELS.size()) {
            String model = MODELS.get(modelIndex++);
            var draft = draft(model);
            var constructor = Class.forName(PACKAGE + "DesignerPreviewScreen").getDeclaredConstructor(Screen.class, JsonObject.class);
            constructor.setAccessible(true);
            previousPreview = preview == null ? null : field(preview, "preview");
            preview = (Screen) constructor.newInstance(editor, draft);
            client.setScreen(preview);
            awaitFrame(model);
            return false;
        }
        if (!closing) {
            closing = true;
            evidence.put("stage", "close-preview");
            preview.onClose();
            return false;
        }
        if (client.screen == preview) return false;
        Object widget = field(preview, "preview");
        check(client.screen == editor && field(widget, "bee") == null, "Closing the preview did not restore the designer");
        check(original.equals(field(editor, "document")) && liveBee.equals(BeeReloadListener.INSTANCE.getData("example:energy")),
                "A preview mutated the active PB12 definition or editor document");
        evidence.put("stage", "complete");
        return true;
    }

    private void verifyAngles(Object widget, String event) throws ReflectiveOperationException {
        float yaw = (float) field(widget, "rotation");
        float pitch = (float) field(widget, "pitch");
        check(yaw >= 0 && yaw < 360 && Math.abs(pitch) <= 65, "Invalid preview angles: " + yaw + ", " + pitch);
        var yawSlider = (AbstractSliderButton) field(widget, "yawSlider");
        var pitchSlider = (AbstractSliderButton) field(widget, "pitchSlider");
        var value = AbstractSliderButton.class.getDeclaredField("value");
        value.setAccessible(true);
        check(preview.children().containsAll(List.of(yawSlider, pitchSlider))
                        && Math.abs(value.getDouble(yawSlider) * 360 - yaw) < 0.0001
                        && Math.abs(value.getDouble(pitchSlider) * 130 - 65 - pitch) < 0.0001
                        && yawSlider.getMessage().getString().equals(I18n.get("designer.preview_yaw", Math.round(yaw)))
                        && pitchSlider.getMessage().getString().equals(I18n.get("designer.preview_pitch", Math.round(pitch))),
                "Preview controls did not track " + event + ": " + yawSlider.getMessage() + ", " + pitchSlider.getMessage());
        evidence.put(event, List.of(yawSlider.getMessage().getString(), pitchSlider.getMessage().getString()));
    }

    // The first save in a fresh world must work even before a designer session initializes the journal.
    private boolean verifyFilter(Minecraft client) throws Exception {
        check(client.screen == filter, "Lost the filter UI before the reply");
        if (field(filter, "pending") != null) return false;
        String status = (String) field(filter, "status");
        String baseline = (String) field(filter, "baseline");
        var types = (List<?>) field(filter, "types");
        if (filterBaseline == null) {
            check(status.equals("designer.filter_loaded") && !baseline.isEmpty() && types.isEmpty(),
                    "Failed to load new-world filter: " + status + " " + types);
            filterBaseline = baseline;
            var add = DesignerFilterScreen.class.getDeclaredMethod("addTokens", List.class);
            add.setAccessible(true);
            add.invoke(filter, List.of(FILTER.get(0), FILTER.get(1), FILTER.get(0)));
            var save = filter.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(button -> button.getMessage().getString().equals(I18n.get("designer.save"))).findFirst().orElseThrow();
            check(save.active && types.equals(FILTER), "Valid filter did not enable save or deduplicate IDs");
            evidence.put("stage", "filter-first-save");
            save.onPress();
            check(field(filter, "pending") != null, "Save did not send a filter request");
            return false;
        }
        check(status.equals(filterReopened ? "designer.filter_loaded" : "designer.filter_saved") && types.equals(FILTER)
                && !baseline.isEmpty() && !baseline.equals(filterBaseline), "Filter receipt mismatch: " + status + " " + types);
        if (!filterReopened) {
            // The server accepts one read per 500 ms. Save and catalog have separate rate limits.
            if (Util.getMillis() - filterOpened < 800) return false;
            var path = client.getLevelSource().getBaseDir().resolve(world).resolve("serverconfig").resolve(ModConfig.GAMEPLAY_SERVER_FILE_NAME);
            try (var reader = Files.newBufferedReader(path)) {
                var config = new TomlParser().parse(reader);
                check(FILTER.equals(config.get("myriad_creations_filter.filteredBeeTypes")), "Filter was not persisted to " + path);
            }
            evidence.put("stage", "filter-reopen");
            evidence.put("filterBaseline", baseline);
            filter.onClose();
            check(client.screen == null, "Saved filter remained dirty");
            filter = new DesignerFilterScreen(null);
            filterReopened = true;
            client.setScreen(filter);
            return false;
        }
        check(baseline.equals(evidence.get("filterBaseline")), "Reopening the filter lost its saved baseline");
        evidence.put("filterEntries", List.copyOf(types));
        filter.onClose();
        check(client.screen == null, "Reopened filter remained dirty");
        return true;
    }

    private JsonObject draft(String model) throws ReflectiveOperationException {
        if (model.contains(":")) {
            check(BeeDesignerNativeBees.contains(ResourceLocation.parse(model)), "Unknown native bee " + model);
            var document = BeeDesignerDocument.create(model);
            document.addProperty(BeeDesignerNativeBees.RECIPES_ONLY, true);
            document.add("definition", new JsonObject());
            return document;
        }
        var document = original.deepCopy();
        var definition = document.getAsJsonObject("definition");
        var attributes = new JsonObject();
        attributes.addProperty("productivity", "productivity.high");
        definition.add("attributes", attributes);
        var select = Class.forName(PACKAGE + "DesignerBeeModels").getDeclaredMethod("select", JsonObject.class, String.class);
        select.setAccessible(true);
        select.invoke(null, definition, model);
        return document;
    }

    private void awaitFrame(String label) {
        frame = label;
        opened = Util.getMillis();
        evidence.put("stage", "render-" + label);
    }

    private void rendered(ScreenEvent.Render.Post event) {
        if (frame == null || renderFailure != null || Util.getMillis() - opened < 350) return;
        var client = Minecraft.getInstance();
        if (event.getScreen() != (preview == null ? editor : preview) || client.getOverlay() != null) return;
        try {
            event.getGuiGraphics().flush();
            try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                image.writeToFile(client.gameDirectory.toPath().resolve("port-designer-" + frame.replace(':', '-') + ".png"));
                if (preview != null) verifyRendered(client, image);
            }
            frame = null;
        } catch (Exception | AssertionError failure) {
            renderFailure = failure;
        }
    }

    private void verifyRendered(Minecraft client, NativeImage image) throws ReflectiveOperationException {
        Object widget = field(preview, "preview");
        String problem = (String) field(widget, "problem");
        Bee bee = (Bee) field(widget, "bee");
        if (frame.equals("missing")) {
            check(bee == null && problem.equals("designer.error.preview_resource|" + MISSING + ".png"),
                    "Missing texture should hide the old preview and identify the broken path: " + problem);
            evidence.put("missingTexture", problem);
            return;
        }
        check(problem.isBlank() && bee != null && !bee.isAddedToWorld(), "Preview failed for " + frame + ": " + problem);
        String model = MODELS.get(modelIndex - 1);
        if (model.contains(":")) {
            check(BuiltInRegistries.ENTITY_TYPE.getKey(bee.getType()).toString().equals(model), "Wrong native preview " + model);
        } else {
            check(bee instanceof ConfigurableBee configurable && ((DesignerPreviewData) configurable).productivebeesgenesis$isPreview()
                    && configurable.getRenderer().equals(model) && configurable.getNBTData().getInt("productivity") == 2,
                    "Preview did not use the selected PB12 model and genes for " + model);
        }
        var texture = client.getEntityRenderDispatcher().getRenderer(bee).getTextureLocation(bee);
        check(client.getResourceManager().getResource(texture).isPresent(), "Renderer selected a missing texture: " + texture);
        var area = area();
        double scale = client.getWindow().getGuiScale();
        int x = (int) Math.round(area.x * scale);
        int y = (int) Math.round(area.y * scale);
        int radius = (int) Math.floor(area.height * scale * 0.5) - 2;
        check(radius >= 12 && x >= radius && y >= radius && x + radius < image.getWidth() && y + radius < image.getHeight(),
                "Preview is too small or clipped: " + area);
        int[] pixels = new int[radius * radius * 4];
        // Use the flat card itself as a reference, keeping text, rounded borders and angle controls out of the crop.
        int background = image.getPixelRGBA(x - radius, y - radius) & 0xffffff;
        int foreground = 0;
        int margin = radius;
        int changes = 0;
        int index = 0;
        for (int row = y - radius; row < y + radius; row++) {
            for (int column = x - radius; column < x + radius; column++) {
                int color = image.getPixelRGBA(column, row) & 0xffffff;
                if (color != background) {
                    foreground++;
                    margin = Math.min(margin, Math.min(row - y + radius, y + radius - row - 1));
                }
                pixels[index] = color;
                if (frame.equals("rotated") && firstFrame[index] != color) changes++;
                index++;
            }
        }
        if (frame.equals("default")) firstFrame = pixels;
        if (frame.equals("rotated")) {
            check(changes > pixels.length / 100, "Dragging changed the controls but not the bee image");
            evidence.put("draggedPixels", changes);
        }
        long colors = java.util.Arrays.stream(pixels).distinct().count();
        check(colors > 4 && foreground > pixels.length / 100 && margin > 0,
                "Empty or clipped designer preview for " + model + ": " + colors + " colors, " + foreground + " pixels, margin " + margin);
        models.put(frame, Map.of("type", bee.getClass().getName(), "texture", texture.toString(), "colors", colors,
                "foregroundPixels", foreground, "verticalMarginPixels", margin));
    }

    private record Area(double x, double y, double height) {}

    private Area area() throws ReflectiveOperationException {
        int left = (int) field(preview, "left");
        int top = (int) field(preview, "contentTop");
        int width = (int) field(preview, "contentWidth");
        int height = (int) field(preview, "previewHeight");
        var viewport = field(preview, "viewport");
        float scale = (float) field(viewport, "uiScale");
        int visible = height < 145 ? height - 4 : Math.min(116, height - 75);
        return new Area((left + width / 2.0) * scale, (top + (height < 145 ? 2 : 25) + visible / 2.0) * scale, visible * scale);
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        Class<?> type = target.getClass();
        Field field;
        try {
            field = type.getDeclaredField(name);
        } catch (NoSuchFieldException missing) {
            if (!(target instanceof DesignerFormScreen)) throw missing;
            field = DesignerFormScreen.class.getDeclaredField(name);
        }
        field.setAccessible(true);
        return field.get(target);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
