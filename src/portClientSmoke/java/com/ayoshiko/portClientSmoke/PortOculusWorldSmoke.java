package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesisClient;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.AbstractBakedModelCosmic;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelCosmic;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.CosmicRenderCall;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.CosmicRenderQueue;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.CosmicShaders;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.IrisCompat;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.init.ModItems;
import net.minecraft.Util;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Rotations;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 仅在指定光影包的隔离客户端中运行。由客户端 tick 驱动，所有夹具写入均在集成服线程完成。 */
final class PortOculusWorldSmoke {
    private final String pack = System.getProperty("genesis.smoke.oculusPack", "");
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private final PortCombEffectSmoke combEffects = new PortCombEffectSmoke();
    private String world;
    private CompletableFuture<Scene> pending;
    private Scene scene;
    private BakedModelCosmic model;
    private List<?> queue;
    private Field failedGeneration;
    private Field cacheSnapshot;
    private long deadline;
    private long visibleSince;
    private boolean requireShadow;
    private boolean queued;
    private int replayFrames;
    private int shadowDraws;
    private int mainDraws;
    private boolean captured;
    private Throwable renderFailure;

    private record Scene(int standId, BlockPos block, int floor) {}

    boolean advance(Minecraft client, Map<String, Object> report) throws Exception {
        if (pack.isBlank()) return true;
        if (world == null) {
            report.put("oculusWorld", evidence);
            evidence.put("requestedPack", pack);
            evidence.put("stage", "create-flat-world");
            check(client.screen instanceof TitleScreen && client.level == null && client.getConnection() == null
                    && !client.hasSingleplayerServer(), "Expected an offline title before creating the Oculus world");
            String version = ModList.get().getModContainerById("oculus")
                    .orElseThrow(() -> new AssertionError("Oculus is missing from the shader profile"))
                    .getModInfo().getVersion().toString();
            evidence.put("oculusVersion", version);
            check("1.8.0".equals(version), "Unexpected Oculus version " + version);
            world = "genesis-oculus-" + UUID.randomUUID();
            evidence.put("world", world);
            check(!client.getLevelSource().levelExists(world), "Refusing to reuse world " + world);
            client.options.pauseOnLostFocus = false;
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.hideGui = false;
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL, false,
                    new GameRules(), WorldDataConfiguration.DEFAULT);
            deadline = Util.getMillis() + 120_000L;
            client.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(20261226L, false, false),
                    access -> access.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                            .createWorldDimensions());
            check(client.hasSingleplayerServer(), "Oculus world creation failed, see the datapack and server log");
            evidence.put("stage", "join");
            return false;
        }
        if (renderFailure != null) throw new AssertionError("Oculus rendering failed: " + renderFailure, renderFailure);
        if (captured) {
            evidence.put("stage", "complete");
            return combEffects.advance(client, report);
        }
        check(!(client.screen instanceof DisconnectedScreen) && !(client.screen instanceof TitleScreen),
                "Lost the Oculus world while waiting for " + evidence.get("stage"));
        if (Util.getMillis() >= deadline) throw new AssertionError("Oculus world timed out: " + evidence);
        if (client.level == null || client.player == null || client.screen != null || client.getOverlay() != null) return false;
        if (pending == null) {
            var server = client.getSingleplayerServer();
            check(server != null && client.getConnection() != null && client.getConnection().getConnection().isMemoryConnection(),
                    "Oculus scene requires a local integrated server");
            UUID player = client.player.getUUID();
            pending = server.submit(() -> prepare(server, player));
            evidence.put("stage", "sync-stand-block-and-hotbar");
            deadline = Util.getMillis() + 30_000L;
            return false;
        }
        if (!pending.isDone() || model != null) return false;
        if (scene == null) {
            scene = pending.join();
            evidence.put("floor", scene.floor);
            evidence.put("standId", scene.standId);
            evidence.put("block", scene.block.toShortString());
            evidence.put("item", ModItems.INFINITY_CREATION_COMB.getId().toString());
        }
        var chunk = new ChunkPos(scene.block);
        evidence.put("stage", "sync-position-and-chunk");
        if (client.player.distanceToSqr(8.5, scene.floor, 5.5) > 0.01
                || client.level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null) return false;
        evidence.put("stage", "sync-block");
        if (!client.level.getBlockState(scene.block).is(ModBlocks.INFINITY_CREATION_COMB_BLOCK.get())) return false;
        evidence.put("stage", "sync-player-item");
        if (!client.player.getMainHandItem().is(ModItems.INFINITY_CREATION_COMB.get())) return false;
        evidence.put("stage", "sync-stand-item");
        if (!(client.level.getEntity(scene.standId) instanceof ArmorStand stand)
                || !stand.getMainHandItem().is(ModItems.INFINITY_CREATION_COMB.get())) return false;
        evidence.put("stage", "check-pipeline");
        verifyPipeline();
        var resolved = client.getItemRenderer().getModel(stand.getMainHandItem(), client.level, stand, stand.getId());
        evidence.put("model", resolved.getClass().getName());
        check(resolved instanceof BakedModelCosmic && CosmicShaders.COSMIC_SHADER != null && CosmicShaders.isCosmicAtlasReady(),
                "Genesis cosmic model, atlas or shader unavailable in the Oculus world");
        model = (BakedModelCosmic) resolved;
        // 只读生产队列。正常优先级的生产监听器负责重放，探针不手动调用模型或消费队列。
        queue = (List<?>) field(CosmicRenderQueue.class, "QUEUE").get(null);
        failedGeneration = field(CosmicRenderQueue.class, "failedGeneration");
        cacheSnapshot = field(AbstractBakedModelCosmic.class, "cacheSnapshot");
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(EventPriority.NORMAL, false, RenderLivingEvent.Post.class, this::livingRendered);
        bus.addListener(EventPriority.HIGHEST, false, RenderLevelStageEvent.class, this::beforeReplay);
        bus.addListener(EventPriority.LOWEST, false, RenderLevelStageEvent.class, this::afterReplay);
        bus.addListener(EventPriority.LOWEST, false, TickEvent.RenderTickEvent.class, this::capture);
        evidence.put("stage", "render");
        visibleSince = Util.getMillis();
        deadline = visibleSince + 25_000L;
        return false;
    }

    private Scene prepare(MinecraftServer server, UUID playerId) {
        check(world.equals(server.getWorldData().getLevelName()) && server.getWorldData().isFlatWorld(),
                "Unexpected world, refusing to place the Oculus fixture");
        var level = server.overworld();
        var player = server.getPlayerList().getPlayer(playerId);
        check(player != null && player.level() == level, "Expected the local player in the new overworld");
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.setDayTime(4000L);
        int floor = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 8, 8);
        player.teleportTo(level, 8.5, floor, 5.5, 0F, 10F);
        player.setItemSlot(EquipmentSlot.MAINHAND, ModItems.INFINITY_CREATION_COMB.get().getDefaultInstance());
        player.inventoryMenu.broadcastChanges();
        var stand = new ArmorStand(level, 8.5, floor, 8.5);
        stand.moveTo(8.5, floor, 8.5, 180F, 0F);
        stand.setShowArms(true);
        stand.setRightArmPose(new Rotations(-50F, 0F, 0F));
        stand.setItemSlot(EquipmentSlot.MAINHAND, ModItems.INFINITY_CREATION_COMB.get().getDefaultInstance());
        check(level.addFreshEntity(stand), "Could not spawn the Oculus test stand");
        var block = new BlockPos(9, floor, 8);
        check(level.setBlockAndUpdate(block, ModBlocks.INFINITY_CREATION_COMB_BLOCK.get().defaultBlockState()),
                "Could not place Genesis comb block");
        return new Scene(stand.getId(), block, floor);
    }

    private void verifyPipeline() throws ReflectiveOperationException {
        Class<?> iris = Class.forName("net.irisshaders.iris.Iris");
        Object actualPack = iris.getMethod("getCurrentPackName").invoke(null);
        var current = (Optional<?>) iris.getMethod("getCurrentPack").invoke(null);
        Object manager = iris.getMethod("getPipelineManager").invoke(null);
        Object pipeline = manager.getClass().getMethod("getPipelineNullable").invoke(manager);
        evidence.put("currentPack", actualPack);
        evidence.put("packLoaded", current.isPresent());
        evidence.put("pipeline", pipeline == null ? "absent" : pipeline.getClass().getName());
        evidence.put("pass", IrisCompat.currentPass().name());
        if (!pack.equals(actualPack) || current.isEmpty() || IrisCompat.currentPass() != IrisCompat.Pass.MAIN
                || !Class.forName("net.irisshaders.iris.pipeline.IrisRenderingPipeline").isInstance(pipeline)) {
            evidence.put("oculusError", String.valueOf(iris.getMethod("getStoredError").invoke(null)));
            throw new AssertionError("Requested Oculus pack did not become active: " + evidence);
        }
        // 分辨只有阴影贴图、但明确关闭实体投影的光影包。
        Object dimension = iris.getMethod("getCurrentDimension").invoke(null);
        Object shaderPack = current.get();
        Object programs = shaderPack.getClass().getMethod("getProgramSet", dimension.getClass()).invoke(shaderPack, dimension);
        Object directives = programs.getClass().getMethod("getPackDirectives").invoke(programs);
        Object shadows = directives.getClass().getMethod("getShadowDirectives").invoke(directives);
        boolean targets = (boolean) pipeline.getClass().getMethod("hasShadowRenderTargets").invoke(pipeline);
        boolean entities = (boolean) shadows.getClass().getMethod("shouldRenderEntities").invoke(shadows);
        Object enabled = shadows.getClass().getMethod("isShadowEnabled").invoke(shadows);
        evidence.put("shadowTargets", targets);
        evidence.put("shadowEntities", entities);
        evidence.put("shadowEnabled", enabled.toString());
        requireShadow = targets && entities && (boolean) enabled.getClass().getMethod("orElse", boolean.class).invoke(enabled, true);
        evidence.put("requireStandShadow", requireShadow);
    }

    private void livingRendered(RenderLivingEvent.Post<?, ?> event) {
        if (captured || renderFailure != null || event.getEntity().getId() != scene.standId) return;
        var pass = IrisCompat.currentPass();
        if (pass == IrisCompat.Pass.SHADOW) {
            if (!queue.isEmpty()) renderFailure = new AssertionError("Shadow draw populated the Genesis MAIN queue");
            evidence.put("shadowStandDraws", ++shadowDraws);
        } else if (pass == IrisCompat.Pass.MAIN) {
            evidence.put("mainStandDraws", ++mainDraws);
        }
    }

    private void beforeReplay(RenderLevelStageEvent event) {
        if (captured || renderFailure != null || event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        queued = false;
        if (IrisCompat.currentPass() != IrisCompat.Pass.MAIN || !CosmicRenderQueue.isAccepting()) return;
        boolean first = false;
        boolean third = false;
        for (Object entry : queue) {
            if (!(entry instanceof CosmicRenderCall call) || call.model != model
                    || !call.stack.is(ModItems.INFINITY_CREATION_COMB.get())) continue;
            first |= call.context.firstPerson();
            third |= call.context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                    || call.context == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
        }
        evidence.put("firstPersonQueued", first);
        evidence.put("thirdPersonQueued", third);
        queued = first && third;
    }

    private void afterReplay(RenderLevelStageEvent event) {
        if (!queued || event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        queued = false;
        try {
            check(queue.isEmpty() && !CosmicRenderQueue.isAccepting()
                            && failedGeneration.getLong(null) != ProductiveBeesGenesisClient.resourceGeneration()
                            && cacheSnapshot.get(model) != null,
                    "Genesis did not replay and drain the cosmic queue at AFTER_LEVEL");
            evidence.put("replayFrames", ++replayFrames);
        } catch (ReflectiveOperationException | AssertionError failure) {
            renderFailure = failure;
        }
    }

    private void capture(TickEvent.RenderTickEvent event) {
        if (captured || renderFailure != null || event.phase != TickEvent.Phase.END) return;
        var client = Minecraft.getInstance();
        if (client.screen != null || client.getOverlay() != null || Util.getMillis() - visibleSince < 1200L) return;
        boolean ready = replayFrames >= 8 && mainDraws >= 8 && (!requireShadow || shadowDraws > 0);
        if (!ready && Util.getMillis() < deadline - 2000L) return;
        // 在世界合成与 GUI 绘制都已结束时读取这一帧，保留失败帧便于定位。
        try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
            var file = client.gameDirectory.toPath().resolve("port-oculus-world.png");
            image.writeToFile(file);
            evidence.put("screenshot", file.toRealPath().toString());
            evidence.put("resolution", image.getWidth() + "x" + image.getHeight());
            var camera = client.gameRenderer.getMainCamera();
            evidence.put("camera", camera.getPosition().toString());
            evidence.put("yaw", camera.getYRot());
            evidence.put("pitch", camera.getXRot());
            evidence.put("fov", client.options.fov().get());
            evidence.put("renderDistance", client.options.getEffectiveRenderDistance());
            check(ready, "Missing Genesis hand, shadow or AFTER_LEVEL observations: " + evidence);
            check(IrisCompat.currentPass() == IrisCompat.Pass.MAIN, "Oculus left MAIN before capture");
            captured = true;
        } catch (Exception | AssertionError failure) {
            renderFailure = failure;
        }
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void check(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }
}
