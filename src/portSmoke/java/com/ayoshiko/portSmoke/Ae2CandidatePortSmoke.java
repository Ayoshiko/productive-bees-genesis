package com.ayoshiko.portSmoke;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.capabilities.Capabilities;
import com.ayoshiko.productivebeesgenesis.init.ModBlocks;
import com.ayoshiko.productivebeesgenesis.logistics.FastFluidEjector;
import com.ayoshiko.productivebeesgenesis.logistics.OutputCustody;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2ItemFingerprint;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2OutputStateHolder;
import com.ayoshiko.productivebeesgenesis.mek.ae2.IAe2InputHost;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import cy.jdkdigital.productivebees.init.ModItems;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.BooleanSupplier;
import mekanism.api.RelativeSide;
import mekanism.api.fluid.IExtendedFluidTank;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.capabilities.fluid.BasicFluidTank;
import mekanism.common.inventory.slot.BasicInventorySlot;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemStackHandler;

import static com.ayoshiko.portSmoke.MachineUpgradePortSmoke.check;

/** Exercise the real candidate policy with AE2 keys, a changing inventory and a name-sensitive recipe. */
final class Ae2CandidatePortSmoke {
    private static final String PACKAGE = Ae2InputFilter.class.getPackageName() + ".";
    private final Ae2OutputStateHolder holder = new Ae2OutputStateHolder();
    private final KeyCounter inventory = new KeyCounter();
    private int inventoryReads;
    private int probes;
    private final IAe2InputHost host = proxy(IAe2InputHost.class, (object, method, args) -> switch (method.getName()) {
        case "productivebeesgenesis$getAe2StateHolder" -> holder;
        case "productivebeesgenesis$isOutputPushEnabled" -> false;
        case "productivebeesgenesis$canProcessInput" -> {
            probes++;
            yield ((ItemStack) args[0]).getHoverName().getString().equals("allowed");
        }
        default -> throw new AssertionError(method);
    });
    private final IStorageService service = proxy(IStorageService.class, (object, method, args) -> {
        if (!method.getName().equals("getCachedInventory")) throw new AssertionError(method);
        inventoryReads++;
        return inventory;
    });
    private final MEStorage storage = proxy(MEStorage.class, (object, method, args) -> {
        throw new AssertionError("Unexpected live operation during candidate selection: " + method);
    });

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static AEItemKey comb(String name) {
        ItemStack stack = new ItemStack(ModItems.CONFIGURABLE_HONEYCOMB.get());
        PbDataComponents.setBeeType(stack, new ResourceLocation("productivebees", "gold"));
        stack.setHoverName(Component.literal(name));
        return AEItemKey.of(stack);
    }

    static void verify(ServerLevel level) throws ReflectiveOperationException {
        var allowed = comb("allowed");
        var rejected = comb("rejected");
        var fixture = new Ae2CandidatePortSmoke();
        fixture.inventory.add(rejected, 8);
        fixture.inventory.add(allowed, 9);
        fixture.holder.setSmeltingCompatEnabled(false);
        fixture.checkCandidates(level, allowed);
        fixture.checkReloadAndReturns(level, allowed, rejected);
        checkExternalStorage(level);
        checkRetiredItemAndFluidTargets();
    }

    private static void checkRetiredItemAndFluidTargets() throws ReflectiveOperationException {
        var transferItem = Class.forName("com.ayoshiko.productivebeesgenesis.network.CentrifugeConfiguredOutputService")
                .getDeclaredMethod("transferToTarget", IInventorySlot.class, IItemHandler.class,
                        OutputCustody.class, String.class, BooleanSupplier.class);
        transferItem.setAccessible(true);
        var transferFluid = FastFluidEjector.class.getDeclaredMethod("transfer", IExtendedFluidTank.class,
                IFluidHandler.class, OutputCustody.class, int.class, LazyOptional.class);
        transferFluid.setAccessible(true);
        // Invalidate in simulation, during the source notification, or inside the first real insertion.
        for (int phase : List.of(0, 1, 2)) {
            var custody = new OutputCustody(() -> {});
            var items = new ItemStackHandler(2) {
                final LazyOptional<IItemHandler> live = LazyOptional.of(() -> this);
                @Override public int getSlotLimit(int slot) { return 4; }
                @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                    check(live.isPresent(), "Retired item handler called after invalidation");
                    ItemStack remainder = super.insertItem(slot, stack, simulate);
                    if ((phase == 0 && simulate) || (phase == 2 && !simulate)) live.invalidate();
                    return remainder;
                }
            };
            boolean[] armed = {false};
            var slot = BasicInventorySlot.at(() -> {
                if (armed[0] && phase == 1) items.live.invalidate();
            }, 0, 0);
            var offered = new ItemStack(Items.GOLD_INGOT, 8);
            offered.setHoverName(Component.literal("round-trip"));
            slot.setStack(offered.copy());
            armed[0] = true;
            int moved = (int) transferItem.invoke(null, slot, items, custody, "smoke", (BooleanSupplier) items.live::isPresent);
            int expected = phase == 2 ? 4 : 0;
            check(!items.live.isPresent() && !custody.blocked() && moved == expected
                    && ItemStack.matches(slot.getStack(), offered.copyWithCount(8 - expected))
                    && items.getStackInSlot(0).getCount() == expected && items.getStackInSlot(1).isEmpty(),
                    "Invalidated item target changed its partial receipt or source at phase " + phase);

            var fluids = new FluidTank(1_000) {
                final LazyOptional<IFluidHandler> live = LazyOptional.of(() -> this);
                @Override public int fill(FluidStack stack, FluidAction action) {
                    check(live.isPresent(), "Retired fluid handler called after invalidation");
                    if (action.execute()) stack.setAmount(31);
                    int filled = super.fill(stack, action);
                    if ((phase == 0 && action.simulate()) || (phase == 2 && action.execute())) live.invalidate();
                    return filled;
                }
            };
            armed[0] = false;
            var tank = BasicFluidTank.create(1_000, () -> {
                if (armed[0] && phase == 1) fluids.live.invalidate();
            });
            var water = new FluidStack(Fluids.WATER, 117);
            water.getOrCreateTag().putString("sample", "retired");
            tank.setStack(water.copy());
            armed[0] = true;
            moved = (int) transferFluid.invoke(null, tank, fluids, custody, 0, fluids.live);
            expected = phase == 2 ? 31 : 0;
            check(!fluids.live.isPresent() && !custody.blocked() && moved == expected
                    && tank.getFluid().isFluidEqual(water) && tank.getFluidAmount() == 117 - expected
                    && fluids.getFluidAmount() == expected, "Invalidated fluid target changed balance at phase " + phase);
        }
    }

    // The smoke mod has a separate module. Do not open the production package or expose its internals as API.
    private static Object instantiate(String name) throws ReflectiveOperationException {
        var constructor = Class.forName(PACKAGE + name).getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private void checkCandidates(ServerLevel level, AEItemKey allowed) throws ReflectiveOperationException {
        Object buffers = instantiate("Ae2PushBuffers");
        Object backoff = instantiate("Ae2KeyBackoffRegistry");
        Method collect = Class.forName(PACKAGE + "Ae2InputCandidatePolicy").getDeclaredMethod("collect",
                IAe2InputHost.class, Ae2OutputStateHolder.class, buffers.getClass(), Level.class,
                IStorageService.class, MEStorage.class, long.class, long.class, List.class,
                Ae2InputFilter.class, boolean.class, backoff.getClass(), IActionSource.class);
        collect.setAccessible(true);
        List<?> slots = List.of(BasicInventorySlot.at(null, 0, 0), BasicInventorySlot.at(null, 0, 0));
        var tick = level.getGameTime();
        var selected = (List<?>) collect.invoke(null, host, holder, buffers, level, service, storage, tick,
                64L, slots, null, false, backoff, IActionSource.empty());
        expectOnly(selected, allowed, 9);
        if (probes != 2) throw new AssertionError("Both comb NBT variants must be checked independently");

        var filter = holder.getOrCreateInputFilter();
        holder.setAeInputNbtIgnore(false);
        filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        filter.setPreciseMode(true);
        filter.setDirectEntryFingerprintAt(0, allowed.toString());
        filter.setDirectAmountAt(0, 7);
        CompoundTag saved = new CompoundTag();
        filter.save(saved);
        filter.load(saved);
        inventory.add(comb("third"), 10);
        selected = (List<?>) collect.invoke(null, host, holder, buffers, level, service, storage, tick + 1,
                64L, slots, filter, false, backoff, IActionSource.empty());
        check(selected.isEmpty() && filter.getResolvedDirectKey(0) == null && !filter.isAllowed(allowed),
                "Ambiguous old filter picked an arbitrary NBT variant");
        filter.setFilterMode(Ae2InputFilter.FilterMode.BLACKLIST);
        check(!filter.isAllowed(allowed) && !filter.isAllowed(comb("third")),
                "Ambiguous legacy blacklist stopped excluding its variants");
        filter.setFilterMode(Ae2InputFilter.FilterMode.WHITELIST);
        inventory.clear();
        selected = (List<?>) collect.invoke(null, host, holder, buffers, level, service, storage, tick + 2,
                64L, slots, filter, false, backoff, IActionSource.empty());
        if (!selected.isEmpty() || filter.getResolvedDirectKey(0) != null) {
            throw new AssertionError("Missing legacy stock resolved to an unrelated key");
        }
        inventory.add(allowed, 9);
        selected = (List<?>) collect.invoke(null, host, holder, buffers, level, service, storage, tick + 3,
                64L, slots, filter, false, backoff, IActionSource.empty());
        expectOnly(selected, allowed, 7);
        if (!allowed.equals(filter.getResolvedDirectKey(0))) throw new AssertionError("Legacy key did not resolve");
        int reads = inventoryReads;
        selected = (List<?>) collect.invoke(null, host, holder, buffers, level, service, storage, tick + 4,
                64L, slots, filter, false, backoff, IActionSource.empty());
        expectOnly(selected, allowed, 7);
        if (reads != inventoryReads) throw new AssertionError("Resolved single-key filter rescanned storage");
    }

    private void checkReloadAndReturns(ServerLevel level, AEItemKey allowed, AEItemKey rejected)
            throws ReflectiveOperationException {
        var registries = level.registryAccess();
        String fingerprint = Ae2ItemFingerprint.encode(allowed, registries);
        check(!fingerprint.equals(Ae2ItemFingerprint.encode(rejected, registries)), "Lost exact comb identity");
        for (String field : List.of("caps", "tag", "unknown")) {
            var invalid = allowed.toTag();
            invalid.putInt(field, 1);
            check(Ae2ItemFingerprint.decode(invalid.toString(), registries) == null, "Silently discarded " + field);
        }
        var pending = holder.getPendingItemBuffer();
        long tick = level.getGameTime();
        pending.enqueue(fingerprint, 5, tick);
        pending.enqueueReturnToNetwork(fingerprint, 11, tick);
        pending.enqueueUncertain(fingerprint, 3, tick);
        holder.clearForChunkUnload();
        var data = new CompoundTag();
        holder.savePerTileState(data);
        holder.savePendingItems(data);
        var restored = new Ae2OutputStateHolder();
        restored.loadPerTileState(data);
        restored.loadPendingItems(data);
        var filter = restored.getOrCreateInputFilter();
        check(!restored.isAeInputNbtIgnore() && filter.getDirectAmountAt(0) == 7
                && fingerprint.equals(filter.getEntryAt(0).directFingerprint)
                && filter.isAllowed(allowed, false, registries) && !filter.isAllowed(rejected, false, registries),
                "Reload changed a migrated whitelist variant or its amount");
        Method retry = Class.forName(PACKAGE + "Ae2LeftoverReturner").getDeclaredMethod("retryPendingItems",
                Level.class, Ae2OutputStateHolder.class, MEStorage.class, List.class, long.class, BlockEntity.class,
                IActionSource.class);
        retry.setAccessible(true);
        var slot = BasicInventorySlot.at(null, 0, 0);
        var retained = restored.getPendingItemBuffer();
        check(retained.getTotalAmount() == 19L, "Pending ownership was lost on unload");
        retry.invoke(null, level, restored, null, List.of(slot), tick, null, IActionSource.empty());
        check(slot.getCount() == 5 && allowed.matches(slot.getStack()) && retained.getTotalAmount() == 14L,
                "Offline recovery mixed the three pending classes");
        long[] returned = {0L};
        MEStorage target = proxy(MEStorage.class, (object, method, args) -> {
            if (!method.getName().equals("insert") || !allowed.equals(args[0])) throw new AssertionError(method);
            long accepted = Math.min((long) args[1], 6L);
            if (args[2] == Actionable.MODULATE) returned[0] += accepted;
            return accepted;
        });
        retry.invoke(null, level, restored, target, List.of(slot), tick + 1, null, IActionSource.empty());
        var balance = retained.snapshot(Long.MAX_VALUE).get(0);
        check(balance.amount() == 0 && balance.returnToNetworkAmount() == 5 && balance.uncertainAmount() == 3
                && returned[0] == 6 && slot.getCount() == 5, "Partial ME return changed wrong ownership class");
        retry.invoke(null, level, restored, target, List.of(slot), tick + 5, null, IActionSource.empty());
        check(returned[0] == 11 && slot.getCount() == 5 && retained.getTotalAmount() == 3
                && retained.snapshot(Long.MAX_VALUE).isEmpty(), "Uncertain material was retried or known balance lost");
        restored.clearForChunkUnload();
        restored.savePendingItems(data);
        holder.loadPendingItems(data);
        check(pending.getTotalAmount() == 3 && !pending.hasRetryableItems(Long.MAX_VALUE),
                "Uncertain material became retryable after a second reload");
    }

    private static void checkExternalStorage(ServerLevel level) {
        var pos = new BlockPos(5, 110, 12);
        var state = ModBlocks.MEK_CENTRIFUGE.get().defaultBlockState();
        check(level.setBlockAndUpdate(pos, state), "Cannot place ME storage fixture");
        try {
            var tile = (TileEntityMekCentrifuge) level.getBlockEntity(pos);
            var tank = tile.getFluidOutputTank();
            var water = new FluidStack(Fluids.WATER, 117);
            water.getOrCreateTag().putString("sample", "tagged");
            tank.setStack(water.copy());
            var key = AEFluidKey.of(water);
            var side = RelativeSide.RIGHT.getDirection(tile.getDirection());
            var handle = tile.getCapability(Capabilities.STORAGE, side);
            var grid = tile.getCapability(Capabilities.IN_WORLD_GRID_NODE_HOST, side);
            var view = handle.orElseThrow(AssertionError::new);
            var source = IActionSource.empty();
            var listed = new KeyCounter();
            view.getAvailableStacks(listed);
            check(grid.isPresent() && listed.get(key) == 117 && view.extract(key, 200, Actionable.SIMULATE, source) == 117
                    && view.extract(AEFluidKey.of(Fluids.WATER), 12, Actionable.MODULATE, source) == 0
                    && tank.getFluidAmount() == 117, "ME fluid listing or simulation changed the tagged stack");
            check(view.extract(key, 31, Actionable.MODULATE, source) == 31 && tank.getFluidAmount() == 86,
                    "ME extraction did not debit the exact native tank");
            tile.invalidateCaps();
            check(!handle.isPresent() && !grid.isPresent() && !tile.getCapability(Capabilities.STORAGE, side).isPresent(),
                    "Invalidated Forge capability still accessible");
            tile.reviveCaps();
            var revived = tile.getCapability(Capabilities.STORAGE, side);
            var fresh = revived.orElseThrow(AssertionError::new);
            check(fresh != view && tile.getCapability(Capabilities.IN_WORLD_GRID_NODE_HOST, side).isPresent()
                    && fresh.extract(key, 100, Actionable.SIMULATE, source) == 86, "Forge did not revive its ME interfaces");
            listed.clear();
            view.getAvailableStacks(listed);
            check(listed.get(key) == 0 && view.extract(key, 1, Actionable.MODULATE, source) == 0
                    && tank.getFluidAmount() == 86, "Stale raw ME view revived with its host");
            level.removeBlock(pos, false);
            check(level.setBlockAndUpdate(pos, state), "Cannot replace ME storage fixture");
            var replacement = (TileEntityMekCentrifuge) level.getBlockEntity(pos);
            replacement.getFluidOutputTank().setStack(water.copy());
            listed.clear();
            fresh.getAvailableStacks(listed);
            check(!revived.isPresent() && listed.get(key) == 0 && fresh.extract(key, 1, Actionable.MODULATE, source) == 0
                    && replacement.getFluidOutputTank().getFluidAmount() == 117, "Removed ME host remained available");
        } finally {
            level.removeBlock(pos, false);
        }
    }

    private static void expectOnly(List<?> selected, AEItemKey expected, long amount) throws ReflectiveOperationException {
        if (selected.size() != 1) throw new AssertionError("Expected one eligible AE2 key, got " + selected.size());
        Object entry = selected.get(0);
        var key = entry.getClass().getDeclaredField("key");
        var remaining = entry.getClass().getDeclaredField("remaining");
        key.setAccessible(true);
        remaining.setAccessible(true);
        if (!expected.equals(key.get(entry)) || remaining.getLong(entry) != amount) {
            throw new AssertionError("Wrong AE2 variant or pull amount: " + key.get(entry) + " x " + remaining.get(entry));
        }
    }
}
