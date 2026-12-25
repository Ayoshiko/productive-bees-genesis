package com.ayoshiko.productivebeesgenesis.recipe;

import com.ayoshiko.productivebeesgenesis.init.ModItems;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifugeFactory;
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
import mekanism.common.inventory.slot.BasicInventorySlot;
import mekanism.common.inventory.slot.EnergyInventorySlot;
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
import net.minecraft.world.InteractionResult;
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
import net.neoforged.neoforge.common.util.TriState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 两种高阶分支共存时，用发布掉落表及真正安装器验证已装货机器的两条移动路径。 */
@Tag("minecraft")
class HighTierMachineLifecycleMinecraftTest extends MachinePatternTestSupport {
    private static final String MAX_INSTALLER = "evolvedmekanism:max_tier_installer";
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

    static Stream<Arguments> installerRoutes() {
        return Stream.concat(routes(), Stream.of("mek_apiary_factory", "mek_centrifuge_factory")
                .flatMap(family -> Stream.of("quantum_", "dense_")
                        .map(from -> Arguments.of(from + family, "multiversal_" + family, MAX_INSTALLER))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"multiversal_mek_apiary_factory", "multiversal_mek_centrifuge_factory"})
    void maximumInstallerKeepsMachineAtConfiguredTier(String sourceId) {
        var source = tile(item("productivebeesgenesis:" + sourceId));
        var level = (ServerLevel) source.getLevel();
        var pos = BlockPos.ZERO;
        var cargo = content(Items.GOLD_INGOT, 43, 71);
        source.getInventorySlots(null).get(2).setStack(cargo.copy());
        tanks(source).getFirst().setStack(honey(777, 2));
        var stack = new ItemStack(item(MAX_INSTALLER));
        var player = mock(Player.class);
        when(level.getBlockState(pos)).thenReturn(source.getBlockState());
        when(level.getBlockEntity(pos)).thenReturn(source);
        when(player.level()).thenReturn(level);
        when(player.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(stack);
        var hit = new BlockHitResult(pos.getCenter(), Direction.UP, pos, false);
        for (boolean sneaking : List.of(false, true)) {
            when(player.isShiftKeyDown()).thenReturn(sneaking);
            var event = CommonHooks.onRightClickBlock(player, InteractionHand.MAIN_HAND, pos, hit);
            assertTrue(event.isCanceled());
            assertEquals(InteractionResult.FAIL, event.getCancellationResult());
            assertEquals(TriState.FALSE, event.getUseItem());
        }
        verify(level, never()).setBlockAndUpdate(eq(pos), any());
        assertEquals(1, stack.getCount());
        assertTrue(ItemStack.matches(cargo, source.getInventorySlots(null).get(2).getStack()));
        assertEquals(777, tanks(source).getFirst().getFluidAmount());
    }

    @Test
    void baseUpgradeRestoresUnavailableInputAndEnergyItemWithoutOpeningNormalInsertion() {
        var source = (TileEntityMekCentrifuge) tile(ModItems.MEK_CENTRIFUGE.get());
        var target = spy((TileEntityMekCentrifugeFactory) tile(ModItems.BASIC_MEK_CENTRIFUGE_FACTORY.get()));
        doNothing().when(target).sendUpdatePacket();
        target.setLevel(source.getLevel());
        var input = content(Items.STICK, 13, 81);
        var output = content(Items.GOLD_INGOT, 19, 82);
        var tertiary = content(Items.DIAMOND, 7, 84);
        var energyItem = content(Items.PAPER, 1, 83);
        var sourceEnergy = assertInstanceOf(EnergyInventorySlot.class, source.getInventorySlots(null).getLast());
        var targetEnergy = assertInstanceOf(EnergyInventorySlot.class, target.getInventorySlots(null).getLast());
        assertFalse(target.inputSlot(0).isItemValid(input));
        assertFalse(targetEnergy.isItemValid(energyItem));
        ((BasicInventorySlot) source.inputSlot(0)).setStackUnchecked(input);
        source.primaryOutputSlot(0).setStack(output);
        source.tertiaryOutputSlot(0).setStack(tertiary);
        sourceEnergy.setStackUnchecked(energyItem);

        var data = source.getUpgradeData(registries);
        assertNotNull(data);
        assertTrue(source.getInventorySlots(null).stream().allMatch(slot -> slot.isEmpty()));
        target.parseUpgradeData(registries, data);
        assertTrue(ItemStack.matches(input, target.inputSlot(0).getStack()));
        assertTrue(ItemStack.matches(output, target.primaryOutputSlot(0).getStack()));
        assertTrue(ItemStack.matches(tertiary, target.tertiaryOutputSlot(0).getStack()));
        assertTrue(target.primaryOutputSlot(1).isEmpty());
        assertTrue(ItemStack.matches(energyItem, targetEnergy.getStack()));
        assertEquals(4, target.getInventorySlots(null).stream().filter(slot -> !slot.isEmpty()).count());
        assertFalse(target.inputSlot(0).isItemValid(input));
        assertFalse(targetEnergy.isItemValid(energyItem));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void factoryUpgradeKeepsEachOutputInItsLaneWithoutOverwritingNewLanes(boolean expand) {
        var source = (TileEntityMekCentrifugeFactory) tile(ModItems.ELITE_MEK_CENTRIFUGE_FACTORY.get());
        var next = expand ? ModItems.ULTIMATE_MEK_CENTRIFUGE_FACTORY : ModItems.ELITE_MEK_CENTRIFUGE_FACTORY;
        var target = spy((TileEntityMekCentrifugeFactory) tile(next.get()));
        doNothing().when(target).sendUpdatePacket();
        target.setLevel(source.getLevel());
        int lanes = source.processes();
        var untouched = content(Items.EMERALD, 5, 90);
        if (expand) {
            assertTrue(target.processes() > lanes && 2 * target.processes() < 3 * lanes,
                    "Source and destination tertiary ranges must overlap");
            target.primaryOutputSlot(lanes).setStack(untouched.copy());
        }
        for (int lane = 0; lane < lanes; lane++) {
            source.primaryOutputSlot(lane).setStack(content(Items.GOLD_INGOT, lane + 1, lane));
            source.secondaryOutputSlot(lane).setStack(content(Items.IRON_INGOT, lane + 2, lane));
            source.tertiaryOutputSlot(lane).setStack(content(Items.DIAMOND, lane + 3, lane));
        }
        var data = source.getUpgradeData(registries);
        assertNotNull(data);
        target.parseUpgradeData(registries, data);
        for (int lane = 0; lane < lanes; lane++) {
            assertTrue(ItemStack.matches(content(Items.GOLD_INGOT, lane + 1, lane), target.primaryOutputSlot(lane).getStack()));
            assertTrue(ItemStack.matches(content(Items.IRON_INGOT, lane + 2, lane), target.secondaryOutputSlot(lane).getStack()));
            assertTrue(ItemStack.matches(content(Items.DIAMOND, lane + 3, lane), target.tertiaryOutputSlot(lane).getStack()));
        }
        if (expand) assertTrue(ItemStack.matches(untouched, target.primaryOutputSlot(lanes).getStack()));
        assertEquals(3 * lanes + (expand ? 1 : 0),
                target.getInventorySlots(null).stream().filter(slot -> !slot.isEmpty()).count());
    }

    @ParameterizedTest(name = "installer {0} -> {1}")
    @MethodSource("installerRoutes")
    void matchingInstallerUpgradesInPlaceAndPreservesCargo(String sourceId, String targetId, String installerId) {
        var source = tile(item("productivebeesgenesis:" + sourceId));
        var target = spy(tile(item("productivebeesgenesis:" + targetId)));
        doNothing().when(target).sendUpdatePacket();
        var installer = item(installerId);
        var stack = new ItemStack(installer);
        var unrelated = new ItemStack(Items.STICK);
        var cargo = content(Items.GOLD_INGOT, 43, 71);
        source.getInventorySlots(null).get(2).setStack(cargo.copy());
        if (installerId.equals(MAX_INSTALLER)) tanks(source).getFirst().setStack(honey(777, 2));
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
            if (installerId.equals(MAX_INSTALLER)) {
                when(player.isShiftKeyDown()).thenReturn(sourceId.startsWith("dense_"));
                var event = CommonHooks.onRightClickBlock(player, InteractionHand.MAIN_HAND, pos, hit);
                assertFalse(event.isCanceled());
                assertEquals(TriState.FALSE, event.getUseBlock());
                assertEquals(TriState.DEFAULT, event.getUseItem());
            } else {
                assertEquals(ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION,
                        source.getBlockState().useItemOn(stack, level, player, InteractionHand.MAIN_HAND, hit),
                        "Normal right click must reach the installer, not the machine menu");
            }
            world.when(() -> WorldUtils.getTileEntity(TileEntityMekanism.class, level, pos)).thenReturn(target);
            assertTrue(installer.useOn(use).consumesAction());
        }
        assertEquals(1, replacements.get());
        assertSame(target.getBlockState().getBlock(), worldState.get().getBlock());
        assertTrue(stack.isEmpty());
        assertTrue(ItemStack.matches(cargo, target.getInventorySlots(null).get(2).getStack()));
        if (installerId.equals(MAX_INSTALLER)) {
            assertEquals(777, tanks(target).stream().mapToInt(tank -> tank.getFluidAmount()).sum());
        }
    }

    private static Item item(String id) {
        return BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(id)).orElseThrow(() -> new AssertionError(id));
    }
}
