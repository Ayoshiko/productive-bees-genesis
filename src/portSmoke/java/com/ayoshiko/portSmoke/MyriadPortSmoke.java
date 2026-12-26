package com.ayoshiko.portSmoke;

import com.ayoshiko.productivebeesgenesis.MyriadBeeTypeCache;
import com.ayoshiko.productivebeesgenesis.MyriadSelectionCache;
import com.ayoshiko.productivebeesgenesis.RandomHoneycombSelector;
import com.ayoshiko.productivebeesgenesis.util.PbDataComponents;
import cy.jdkdigital.productivebees.init.ModItems;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** Isolated Forge smoke mod. All access to the world and its random source stays on the server thread. */
final class MyriadPortSmoke {
    private MyriadPortSmoke() {}

    static void verify(ServerLevel level) throws Exception {
        verifyTemplates(false);
        verifyTemplates(true);
        verifyCache(level);
    }

    private static void verifyTemplates(boolean blocks) {
        var iron = id("iron");
        var gold = id("gold");
        var empty = id("empty");
        var missing = id("missing");
        var types = List.of(iron, missing, empty, gold);
        var item = blocks ? ModItems.CONFIGURABLE_COMB_BLOCK.get() : ModItems.CONFIGURABLE_HONEYCOMB.get();
        var first = new ItemStack(item);
        var second = new ItemStack(item);
        PbDataComponents.setBeeType(first, iron);
        PbDataComponents.setBeeType(second, gold);
        first.getOrCreateTag().putLong("pbg_smoke", 7L);
        var variants = Map.of(iron, List.of(first), empty, List.of(ItemStack.EMPTY), gold, List.of(second));
        var templates = Map.of(iron, first, empty, ItemStack.EMPTY, gold, second);
        var partial = new MyriadBeeTypeCache.BeeTypeCacheSnapshot(
                blocks ? List.of() : types, new ItemStack[0], new ItemStack[0],
                blocks ? Map.of() : templates, blocks ? templates : Map.of(),
                blocks ? Map.of() : variants, blocks ? variants : Map.of(), blocks ? types : List.of());
        var output = RandomHoneycombSelector.generateAggregatedStacks(257, partial, blocks, RandomSource.create(7));
        int firstCount = 0;
        int secondCount = 0;
        for (var stack : output) {
            check(!stack.isEmpty() && stack.getCount() <= stack.getMaxStackSize(), "Invalid Myriad output stack");
            if (ItemStack.isSameItemSameTags(stack, first)) firstCount += stack.getCount();
            else if (ItemStack.isSameItemSameTags(stack, second)) secondCount += stack.getCount();
            else throw new AssertionError("Myriad changed the PB12 template identity");
        }
        check(firstCount == 129 && secondCount == 128, "Missing or empty Myriad template discarded outputs");
        check(first.getCount() == 1 && second.getCount() == 1, "Myriad mutated cached templates");
        var invalid = new MyriadBeeTypeCache.BeeTypeCacheSnapshot(List.of(missing, empty), new ItemStack[0],
                new ItemStack[0], Map.of(), Map.of(), variants, variants, List.of(missing, empty));
        check(RandomHoneycombSelector.generateAggregatedStacks(3, invalid, blocks, RandomSource.create(7)).isEmpty(),
                "Missing templates fabricated a Myriad output");
    }

    private static void verifyCache(ServerLevel level) throws Exception {
        // The probe lives in a separate mod. Keep the implementation package-private in the shipped mod.
        Method select = MyriadSelectionCache.class.getDeclaredMethod("selectDistinctBeeTypesCached",
                int.class, Level.class, List.class);
        Method invalidate = MyriadSelectionCache.class.getDeclaredMethod("invalidate");
        select.setAccessible(true);
        invalidate.setAccessible(true);
        var first = IntStream.range(0, 16).mapToObj(i -> id("first_" + i)).toList();
        var second = IntStream.range(0, 16).mapToObj(i -> id("second_" + i)).toList();
        var cached = select.invoke(null, 3, level, first);
        check(cached == select.invoke(null, 3, level, first), "Myriad did not reuse the same tick and pool");
        invalidate.invoke(null);
        check(cached != select.invoke(null, 3, level, first), "Myriad reused an invalidated selection");

        var started = new CountDownLatch(1);
        var stop = new AtomicBoolean();
        var invalidateTask = new FutureTask<Void>(() -> {
            do {
                invalidate.invoke(null);
                started.countDown();
                Thread.yield();
            } while (!stop.get() && !Thread.currentThread().isInterrupted());
            return null;
        });
        var worker = new Thread(invalidateTask, "pbg-smoke-myriad-invalidation");
        worker.setDaemon(true);
        worker.start();
        try {
            check(started.await(2, TimeUnit.SECONDS), "Myriad invalidation did not start");
            for (int i = 0; i < 4_000; i++) {
                var pool = i % 4 < 2 ? first : second;
                var selected = (List<?>) select.invoke(null, 3, level, pool);
                check(selected.size() == 3 && pool.containsAll(selected) && selected.stream().distinct().count() == 3,
                        "Concurrent invalidation exposed a torn or stale Myriad selection");
            }
        } finally {
            stop.set(true);
            worker.interrupt();
            invalidateTask.get(2, TimeUnit.SECONDS);
            invalidate.invoke(null);
        }
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("productivebees", path);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
