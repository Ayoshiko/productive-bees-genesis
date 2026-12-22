package com.ayoshiko.productivebeesgenesis.recipe;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.util.WorldUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.common.CommonHooks;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 两种高阶分支共存时，用发布掉落表及真正安装器验证已装货机器的两条移动路径。 */
@Tag("minecraft")
class HighTierMachineLifecycleMinecraftTest extends MachinePatternTestSupport {
    private static Map<TagKey<Block>, List<Holder<Block>>> originalBlockTags;

    private static Path generated(String relative) {
        var path = Path.of("src/generated/resources/data").resolve(relative);
        return Files.isRegularFile(path) ? path : Path.of("../..").resolve(path);
    }

    @BeforeAll static void loadPickaxeTag() throws Exception {
        // JUnit 注册表没有运行整包数据重载，加载发布的镐标签，不能硬编码被测方块为可采。
        originalBlockTags = BuiltInRegistries.BLOCK.getTags().collect(Collectors.toMap(
                pair -> pair.getFirst(), pair -> pair.getSecond().stream().toList()));
        var tags = new HashMap<>(originalBlockTags);
        var members = new ArrayList<>(tags.getOrDefault(BlockTags.MINEABLE_WITH_PICKAXE, List.of()));
        var pickaxe = JsonParser.parseString(Files.readString(generated("minecraft/tags/block/mineable/pickaxe.json")));
        for (var entry : pickaxe.getAsJsonObject().getAsJsonArray("values")) {
            var id = ResourceLocation.parse(entry.isJsonObject()
                    ? entry.getAsJsonObject().get("id").getAsString() : entry.getAsString());
            BuiltInRegistries.BLOCK.getHolder(id).ifPresent(members::add);
        }
        tags.put(BlockTags.MINEABLE_WITH_PICKAXE, members);
        BuiltInRegistries.BLOCK.bindTags(tags);
    }

    @AfterAll static void restoreBlockTags() {
        if (originalBlockTags != null) BuiltInRegistries.BLOCK.bindTags(originalBlockTags);
    }

    static Stream<Arguments> routes() {
        return Stream.of("mek_apiary_factory", "mek_centrifuge_factory").flatMap(family -> Stream.of(
                Arguments.of("supreme_extra_" + family, "cosmic_extra_" + family,
                        "mekanism_extras:cosmic_tier_installer"),
                Arguments.of("cosmic_extra_" + family, "infinite_extra_" + family,
                        "mekanism_extras:infinite_tier_installer"),
                Arguments.of("supreme_quantum_emextra_" + family, "cosmic_dense_emextra_" + family,
                        "emextras:cosmic_dense_tier_installer"),
                Arguments.of("cosmic_dense_emextra_" + family, "infinite_multiversal_emextra_" + family,
                        "emextras:infinite_multiversal_tier_installer")));
    }

    @ParameterizedTest(name = "pickaxe {0}")
    @MethodSource("routes")
    void miningReturnsOneMachineWithItsCargo(String sourceId, String targetId, String installerId) throws Exception {
        var item = item("productivebeesgenesis:" + sourceId);
        var source = tile(item);
        var level = (ServerLevel) source.getLevel();
        var state = source.getBlockState();
        var pick = new ItemStack(Items.DIAMOND_PICKAXE);
        populate(source);
        var before = dismantled(source, item);
        Path path = generated("productivebeesgenesis/loot_table/blocks/" + sourceId + ".json");
        var loot = LootTable.DIRECT_CODEC.parse(registries.createSerializationContext(JsonOps.INSTANCE),
                JsonParser.parseString(Files.readString(path))).getOrThrow();
        var server = mock(MinecraftServer.class);
        var tables = mock(ReloadableServerRegistries.Holder.class);
        when(level.getServer()).thenReturn(server);
        when(server.reloadableRegistries()).thenReturn(tables);
        when(tables.getLootTable(state.getBlock().getLootTable())).thenReturn(loot);
        when(level.getRandomSequence(any())).thenReturn(RandomSource.create(97));
        when(level.enabledFeatures()).thenReturn(net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
        assertTrue(pick.isCorrectToolForDrops(state));
        // 这里覆盖发行掉落表；第三方整包全局掉落修改器不属于注册表夹具。
        try (var hooks = mockStatic(CommonHooks.class, CALLS_REAL_METHODS)) {
            hooks.when(() -> CommonHooks.modifyLoot(any(), any(), any())).thenAnswer(call -> call.getArgument(1));
            var drops = Block.getDrops(state, level, BlockPos.ZERO, source, null, pick);
            assertEquals(1, drops.size());
            assertTrue(ItemStack.matches(before, roundTrip(drops.getFirst())));
        }
    }

    @ParameterizedTest(name = "installer {0} -> {1}")
    @MethodSource("routes")
    void matchingInstallerUpgradesInPlaceAndPreservesCargo(String sourceId, String targetId, String installerId) {
        var source = tile(item("productivebeesgenesis:" + sourceId));
        var target = spy(tile(item("productivebeesgenesis:" + targetId)));
        doNothing().when(target).sendUpdatePacket();
        var installer = item(installerId);
        var stack = new ItemStack(installer);
        var unrelated = new ItemStack(Items.STICK);
        var cargo = content(Items.GOLD_INGOT, 43, 71);
        source.getInventorySlots(null).get(2).setStack(cargo.copy());
        var pos = BlockPos.ZERO;
        var level = (ServerLevel) source.getLevel();
        var player = mock(Player.class);
        var use = mock(UseOnContext.class);
        var server = mock(MinecraftServer.class);
        when(level.getServer()).thenReturn(server);
        when(server.isSameThread()).thenReturn(true);
        target.setLevel(level);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        var worldState = new AtomicReference<>(source.getBlockState());
        var replacements = new AtomicInteger();
        when(level.getBlockState(pos)).thenAnswer(invocation -> worldState.get());
        when(level.getBlockEntity(pos)).thenAnswer(invocation -> source.isRemoved() ? target : source);
        when(level.setBlockAndUpdate(eq(pos), any())).thenAnswer(invocation -> {
            BlockState next = invocation.getArgument(1);
            var previous = worldState.getAndSet(next);
            if (previous == next) return false;
            if (!next.is(previous.getBlock())) {
                assertSame(target.getBlockState().getBlock(), next.getBlock());
                source.setRemoved();
                replacements.incrementAndGet();
            }
            return true;
        });
        when(player.level()).thenReturn(level);
        when(player.getUUID()).thenReturn(new java.util.UUID(0, 1));
        when(use.getPlayer()).thenReturn(player);
        when(use.getLevel()).thenReturn(level);
        when(use.getClickedPos()).thenReturn(pos);
        when(use.getItemInHand()).thenReturn(stack);
        when(player.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(stack);
        var hit = new BlockHitResult(pos.getCenter(), Direction.UP, pos, false);
        try (var world = mockStatic(WorldUtils.class, CALLS_REAL_METHODS)) {
            world.when(() -> WorldUtils.getTileEntity(level, pos)).thenReturn(source);
            world.when(() -> WorldUtils.getTileEntity(TileEntityMekanism.class, level, pos)).thenReturn(source);
            when(player.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(unrelated);
            assertEquals(ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION,
                    source.getBlockState().useItemOn(unrelated, level, player, InteractionHand.MAIN_HAND, hit));
            when(player.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(stack);
            assertEquals(ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION,
                    source.getBlockState().useItemOn(stack, level, player, InteractionHand.MAIN_HAND, hit),
                    "Normal right click must reach the installer, not the machine menu");
            world.when(() -> WorldUtils.getTileEntity(TileEntityMekanism.class, level, pos)).thenReturn(target);
            assertTrue(installer.useOn(use).consumesAction());
        }
        assertEquals(1, replacements.get());
        assertSame(target.getBlockState().getBlock(), worldState.get().getBlock());
        assertTrue(stack.isEmpty());
        assertTrue(ItemStack.matches(cargo, target.getInventorySlots(null).get(2).getStack()));
    }

    private static Item item(String id) {
        return BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(id)).orElseThrow(() -> new AssertionError(id));
    }
}
