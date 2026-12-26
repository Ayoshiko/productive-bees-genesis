package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.client.MyriadCreationsClientEventHandler;
import com.ayoshiko.productivebeesgenesis.client.render.RenderStateSnapshot;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelHalo;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelHell;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelMyriadComb;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelMyriadCombBlock;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelMyriadCombBlockBlock;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.CosmicRenderTypes;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.MyriadCombModelData;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.util.PBConstants;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import cy.jdkdigital.productivebees.common.block.entity.CombBlockBlockEntity;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.init.ModBlocks;
import cy.jdkdigital.productivebees.init.ModEntities;
import cy.jdkdigital.productivebees.init.ModItems;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.particle.DustParticle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;

import java.nio.ByteOrder;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;

/** 在世界截图之后验证 PB12 的原生实体、物品、方块模型和独立加载器的特效条件。 */
final class PortCombEffectSmoke {
    private static final String MYRIAD = PBConstants.MYRIADCREATIONS_TYPE_STRING;
    private static final String IRON = "productivebees:iron";
    private static final String COMB_BLOCK = "productivebeesgenesis:block/infinitycreation_comb_block";
    private static final String BASE_BLOCK = "productivebees:block/comb/base";
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private final Map<Integer, String> joinTypes = new LinkedHashMap<>();
    private final Map<Integer, Integer> joinDust = new LinkedHashMap<>();
    private final Map<Vec3, Integer> joinCenters = new LinkedHashMap<>();
    private final Map<Integer, Integer> networkBursts = new LinkedHashMap<>();
    private final Map<DustParticle, Boolean> seenDust = new IdentityHashMap<>();
    private CompletableFuture<List<Integer>> fixture;
    private CompletableFuture<Void> cleanup;
    private Queue<?> particles;
    private ConfigurableBee myriad;
    private ConfigurableBee iron;
    private long deadline;
    private int samples;
    private int positiveTicks;
    private int ordinaryTicks;
    private int beforeMyriad;
    private int beforeIron;

    boolean advance(Minecraft client, Map<String, Object> report) throws Exception {
        var server = client.getSingleplayerServer();
        check(server != null && client.level != null && client.player != null, "Lost the integrated comb fixture");
        if (fixture == null) {
            report.put("combEffects", evidence);
            evidence.put("stage", "models");
            check(MyriadCreationsEventHandler.isMyriadCreationsEnabled() && ModConfig.CLIENT.glowEnabled.get()
                    && ModConfig.CLIENT.particleEffectEnabled.get() && client.options.particles().get() == ParticleStatus.ALL,
                    "Expected default Myriad, glow and particle settings");
            try (var ignored = new RenderStateSnapshot()) {
                verifyCombModels(client);
                verifyEffectModels(client);
            }
            var field = ParticleEngine.class.getDeclaredField("particlesToAdd");
            field.setAccessible(true);
            particles = (Queue<?>) field.get(client.particleEngine);
            var bus = MinecraftForge.EVENT_BUS;
            bus.addListener(EventPriority.HIGHEST, false, EntityJoinLevelEvent.class, this::beforeJoin);
            bus.addListener(EventPriority.LOWEST, false, EntityJoinLevelEvent.class, this::afterJoin);
            bus.addListener(EventPriority.HIGHEST, false, TickEvent.LevelTickEvent.class, this::beforeTick);
            bus.addListener(EventPriority.LOWEST, false, TickEvent.LevelTickEvent.class, this::afterTick);
            double floor = client.player.getY();
            // 截图已经落盘，两个样本悬停在玩家两边，粒子的采样范围不会重叠。
            evidence.put("stage", "sync-bees");
            fixture = server.submit(() -> List.of(spawn(server.overworld(), MYRIAD, 6.5, floor),
                    spawn(server.overworld(), IRON, 10.5, floor)));
            deadline = Util.getMillis() + 20_000L;
            return false;
        }
        if (Util.getMillis() >= deadline) throw new AssertionError("Timed out checking PB12 effects: " + evidence);
        if (!fixture.isDone()) return false;
        var ids = fixture.join();
        if (cleanup != null) {
            if (!cleanup.isDone()) return false;
            cleanup.join();
            check(positiveTicks == 2 && ordinaryTicks == 0, "Unexpected PB12 particle cadence: " + evidence);
            evidence.put("stage", "complete");
            return true;
        }
        if (myriad == null) {
            if (!(client.level.getEntity(ids.get(0)) instanceof ConfigurableBee target) || !MYRIAD.equals(target.getBeeType())
                    || !(client.level.getEntity(ids.get(1)) instanceof ConfigurableBee other) || !IRON.equals(other.getBeeType())) return false;
            myriad = target;
            iron = other;
            evidence.put("stage", "native-bee-renderer");
            try (var ignored = new RenderStateSnapshot()) {
                verifyBee(client, iron, false);
                verifyBee(client, myriad, true);
            }
            evidence.put("stage", "join-order-fixtures");
            verifyJoinOrders(client);
            evidence.put("stage", "level-ticks");
        }
        if (samples < 8) return false;
        int myriadBurst = networkBursts.getOrDefault(myriad.getId(), 0);
        int ironBurst = networkBursts.getOrDefault(iron.getId(), 0);
        evidence.put(MYRIAD + ".networkBurstDust", myriadBurst);
        evidence.put(IRON + ".networkBurstDust", ironBurst);
        check(myriadBurst == 20 && ironBurst == 0, "Unexpected network burst totals: " + evidence);
        seenDust.clear();
        evidence.put("stage", "remove-bees");
        cleanup = server.submit(() -> {
            for (int id : ids) {
                var entity = server.overworld().getEntity(id);
                check(entity instanceof ConfigurableBee, "Lost PB12 sample " + id);
                entity.discard();
            }
        });
        return false;
    }

    private static int spawn(ServerLevel level, String type, double x, double floor) {
        var bee = ModEntities.CONFIGURABLE_BEE.get().create(level);
        check(bee != null, "Could not create PB12 bee " + type);
        bee.setBeeType(type);
        bee.setDefaultAttributes();
        bee.setNoAi(true);
        bee.setNoGravity(true);
        bee.moveTo(x, floor + 1, 7.5);
        check(level.addFreshEntity(bee), "Could not add PB12 bee " + type);
        return bee.getId();
    }

    private void verifyBee(Minecraft client, ConfigurableBee bee, boolean target) {
        check(!bee.getNBTData().isEmpty(), "Missing PB12 definition " + bee.getBeeType());
        String joinType = joinTypes.get(bee.getId());
        int observed = joinDust.getOrDefault(bee.getId(), -1);
        evidence.put(bee.getBeeType() + ".networkJoinType", joinType);
        evidence.put(bee.getBeeType() + ".networkJoinDust", observed);
        check(joinType != null && observed == (MYRIAD.equals(joinType) ? 20 : 0),
                "Unexpected native join observation for " + bee.getBeeType() + ": " + joinType + ", dust=" + observed);
        var buffers = new Geometry();
        var renderer = client.getEntityRenderDispatcher().getRenderer(bee);
        renderer.render(bee, 0F, 1F, new PoseStack(), buffers, LightTexture.FULL_BRIGHT);
        buffers.read();
        evidence.put(bee.getBeeType() + ".glowVertices", buffers.glow);
        check(buffers.vertices > buffers.glow && (buffers.glow > 0) == target,
                "Wrong native glow geometry for " + bee.getBeeType() + ": " + buffers.glow + "/" + buffers.vertices);
    }

    /** 客户端临时实体与网络样本隔开，独立测试逆序、重复事件、后续变种和移除。 */
    private void verifyJoinOrders(Minecraft client) {
        for (String type : List.of(MYRIAD, IRON)) {
            for (boolean typeFirst : List.of(false, true)) {
                var bee = ModEntities.CONFIGURABLE_BEE.get().create(client.level);
                check(bee != null, "Could not create client-side order fixture");
                bee.moveTo(8.5, client.player.getY() + 1, 10.5);
                int before = dust(bee);
                if (typeFirst) bee.setBeeType(type);
                check(dust(bee) == before, "Unjoined client bee emitted dust");
                var join = new EntityJoinLevelEvent(bee, client.level);
                MyriadCreationsClientEventHandler.onEntityJoinLevel(join);
                int expected = MYRIAD.equals(type) ? 20 : 0;
                check(dust(bee) - before == (typeFirst ? expected : 0), "Wrong initial join dust for " + type);
                if (!typeFirst) bee.setBeeType(type);
                check(dust(bee) - before == expected, "Wrong post-sync dust for " + type);
                MyriadCreationsClientEventHandler.onEntityJoinLevel(join);
                bee.setBeeType(IRON);
                bee.setBeeType(MYRIAD);
                int burst = dust(bee) - before;
                evidence.put(type + (typeFirst ? ".typeFirstFixtureDust" : ".joinFirstFixtureDust"), burst);
                check(burst == expected, "Duplicate join or type update replayed dust for " + type);
            }
        }
        var removed = ModEntities.CONFIGURABLE_BEE.get().create(client.level);
        check(removed != null, "Could not create removal fixture");
        removed.moveTo(8.5, client.player.getY() + 1, 10.5);
        int before = dust(removed);
        MyriadCreationsClientEventHandler.onEntityJoinLevel(new EntityJoinLevelEvent(removed, client.level));
        removed.discard();
        removed.setBeeType(MYRIAD);
        evidence.put("removedFixtureDust", dust(removed) - before);
        check(dust(removed) == before, "Removed client bee emitted deferred join dust");
    }

    private void beforeJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide || myriad != null || !(event.getEntity() instanceof ConfigurableBee bee)) return;
        joinTypes.put(bee.getId(), bee.getBeeType());
        joinDust.put(bee.getId(), dust(bee));
        joinCenters.put(bee.position().add(0, 0.5, 0), bee.getId());
    }

    private void afterJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide || myriad != null || !(event.getEntity() instanceof ConfigurableBee bee)) return;
        joinDust.computeIfPresent(bee.getId(), (id, before) -> dust(bee) - before);
    }

    private int dust(ConfigurableBee bee) {
        int count = 0;
        for (var particle : particles) {
            if (particle instanceof DustParticle dust && Math.abs(dust.getPos().x - bee.getX()) <= 0.76
                    && Math.abs(dust.getPos().z - bee.getZ()) <= 0.76) count++;
        }
        return count;
    }

    private boolean sample(TickEvent.LevelTickEvent event) {
        return event.level.isClientSide && event.phase == TickEvent.Phase.END && samples < 8
                && myriad != null && event.level == myriad.level();
    }

    private void beforeTick(TickEvent.LevelTickEvent event) {
        if (!sample(event)) return;
        beforeMyriad = dust(myriad);
        beforeIron = dust(iron);
    }

    private void afterTick(TickEvent.LevelTickEvent event) {
        if (!event.level.isClientSide || event.phase != TickEvent.Phase.END || samples >= 8) return;
        // Forge 在世界 tick 结束后才推进粒子引擎。只统计精确位于加入中心的粒子，排除随机偏移的常驻粒子。
        for (var particle : particles) {
            if (!(particle instanceof DustParticle dust)) continue;
            Integer id = joinCenters.get(dust.getPos());
            if (id != null && seenDust.put(dust, Boolean.TRUE) == null) networkBursts.merge(id, 1, Integer::sum);
        }
        if (!sample(event)) return;
        if (dust(myriad) > beforeMyriad) positiveTicks++;
        if (dust(iron) > beforeIron) ordinaryTicks++;
        evidence.put("observedTicks", ++samples);
        evidence.put("myriadDustTicks", positiveTicks);
        evidence.put("ironDustTicks", ordinaryTicks);
    }

    private void verifyCombModels(Minecraft client) {
        var state = ModBlocks.CONFIGURABLE_COMB.get().defaultBlockState();
        var baked = client.getBlockRenderer().getBlockModel(state);
        check(baked instanceof BakedModelMyriadCombBlockBlock, "Missing PB12 comb block model wrapper");
        var block = new CombBlockBlockEntity(BlockPos.ZERO, state);
        // 先查尚未同步的空身份。重复使用同一个方块实体，检验万象转普通时不残留模型数据。
        for (String type : new String[]{null, MYRIAD, IRON, "invalid id", "other:myriadcreations"}) {
            if (type != null) block.setType(type);
            var data = block.getModelData();
            boolean target = MYRIAD.equals(type);
            String texture = target ? COMB_BLOCK : BASE_BLOCK;
            check((target ? PBConstants.MYRIADCREATIONS_TYPE.equals(data.get(MyriadCombModelData.COMB_TYPE))
                            : data.get(MyriadCombModelData.COMB_TYPE) == null)
                            && texture.equals(baked.getParticleIcon(data).contents().name().toString()),
                    "Unexpected PB12 block model data for " + type);
            for (var side : Direction.values()) {
                var quads = baked.getQuads(state, side, RandomSource.create(17), data, null);
                check(quads.size() == 1 && quads.get(0).isTinted() != target
                                && texture.equals(quads.get(0).getSprite().contents().name().toString()),
                        "Wrong PB12 " + side + " block face for " + type);
            }
        }
        evidence.put("blockFacesChecked", 30);
        for (String type : List.of(MYRIAD, IRON)) {
            boolean target = MYRIAD.equals(type);
            for (boolean cube : List.of(false, true)) {
                var stack = new ItemStack(cube ? ModItems.CONFIGURABLE_COMB_BLOCK.get() : ModItems.CONFIGURABLE_HONEYCOMB.get());
                stack.getOrCreateTagElement("EntityTag").putString("type", type);
                var model = client.getItemRenderer().getModel(stack, client.level, client.player, 0);
                check(cube ? model instanceof BakedModelMyriadCombBlock : model instanceof BakedModelMyriadComb,
                        "Missing PB12 comb model for " + stack);
                var draw = draw(client, stack, model, ItemDisplayContext.GUI);
                String expected = cube ? (target ? COMB_BLOCK : BASE_BLOCK)
                        : (target ? "productivebeesgenesis:item/infinitycreation_comb_layer_0" : "productivebees:item/honeycombs/base");
                check(draw.hasSprite(client, expected) && draw.cosmic == (target && !cube) && !draw.hell,
                        "Incorrect PB12 item effect for " + type + ", expected " + expected);
                evidence.put(type + (cube ? ".combBlockItem" : ".honeycomb"), expected);
            }
        }
    }

    private void verifyEffectModels(Minecraft client) {
        // 本模组当前未注册直接引用 hell/halo 加载器的物品，使用原版底模验证真实特效模型的分支。
        evidence.put("stage", "effect-model-fixtures");
        var stack = new ItemStack(Items.HONEYCOMB);
        var base = client.getItemRenderer().getModel(stack, client.level, client.player, 0);
        int plain = draw(client, stack, base, ItemDisplayContext.GUI).vertices;
        var mask = ResourceLocation.parse("productivebeesgenesis:item/infinitycreation_comb_mask");
        var hell = draw(client, stack, new BakedModelHell(base, List.of(mask)), ItemDisplayContext.GUI);
        check(hell.vertices > plain && hell.hell && !hell.cosmic && hell.hasSprite(client, mask.toString()),
                "Hell model did not submit the expected mask to its own render type");
        evidence.put("hellFixtureMask", mask.toString());
        for (int type = 0; type < 3; type++) {
            var halo = new BakedModelHalo(base, type, 0.5F, true);
            var gui = draw(client, stack, halo, ItemDisplayContext.GUI);
            var ground = draw(client, stack, halo, ItemDisplayContext.GROUND);
            String sprite = type == 1 ? "productivebeesgenesis:item/halo_noise" : "productivebeesgenesis:item/halo";
            check(gui.vertices > plain && gui.hasSprite(client, sprite) && ground.vertices == plain
                    && !ground.hasSprite(client, sprite), "Unexpected GUI or ground halo for type " + type);
            evidence.put("haloFixtureGuiOnly" + type, sprite);
        }
    }

    private static Geometry draw(Minecraft client, ItemStack stack, BakedModel model, ItemDisplayContext context) {
        var geometry = new Geometry();
        var pose = new PoseStack();
        client.getItemRenderer().render(stack, context, false, pose, geometry, LightTexture.FULL_BRIGHT,
                OverlayTexture.NO_OVERLAY, model);
        check(pose.clear(), "Item renderer leaked its pose for " + stack);
        geometry.read();
        check(geometry.vertices > 0, "Empty model geometry for " + stack);
        return geometry;
    }

    /** 将原生渲染器输出留在私有顶点缓冲区，检查实际生成的顶点与图集坐标，不提交到世界帧缓冲。 */
    private static final class Geometry implements MultiBufferSource {
        private final Map<RenderType, BufferBuilder> buffers = new IdentityHashMap<>();
        private final List<float[]> centers = new java.util.ArrayList<>();
        private int vertices;
        private int glow;
        private boolean cosmic;
        private boolean hell;

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            return buffers.computeIfAbsent(type, key -> {
                var builder = new BufferBuilder(4096);
                builder.begin(key.mode(), key.format());
                return builder;
            });
        }

        private void read() {
            buffers.forEach((type, buffer) -> {
                var result = buffer.endOrDiscardIfEmpty();
                if (result == null) return;
                try {
                    var format = result.drawState().format();
                    int count = result.drawState().vertexCount();
                    var data = result.vertexBuffer().order(ByteOrder.nativeOrder());
                    int stride = format.getVertexSize();
                    int uv = format.getOffset(format.getElements().indexOf(DefaultVertexFormat.ELEMENT_UV0));
                    int color = format.getOffset(format.getElements().indexOf(DefaultVertexFormat.ELEMENT_COLOR));
                    vertices += count;
                    cosmic |= type == CosmicRenderTypes.COSMIC;
                    hell |= type == CosmicRenderTypes.HELL;
                    // 以四边形中心落点判断纹理，避免图集相邻边界上的 UV 误判。
                    for (int i = 0; i + 3 < count; i += 4) {
                        float u = 0F;
                        float v = 0F;
                        for (int j = i; j < i + 4; j++) {
                            int offset = j * stride;
                            u += data.getFloat(offset + uv);
                            v += data.getFloat(offset + uv + 4);
                            // 万象身体附加层的透明度为 0.35，写入八位颜色分量后为 89。
                            if ((data.get(offset + color + 3) & 255) == Math.round(0.35F * 255)) glow++;
                        }
                        centers.add(new float[]{u / 4, v / 4});
                    }
                } finally {
                    result.release();
                }
            });
        }

        private boolean hasSprite(Minecraft client, String name) {
            var id = ResourceLocation.parse(name);
            var sprite = client.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(id);
            check(id.equals(sprite.contents().name()), "Missing effect sprite " + id);
            return centers.stream().anyMatch(uv -> uv[0] > sprite.getU0() && uv[0] < sprite.getU1()
                    && uv[1] > sprite.getV0() && uv[1] < sprite.getV1());
        }
    }

    private static void check(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }
}
