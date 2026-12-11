package com.ayoshiko.productivebeesgenesis;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MyriadSelectionCacheTest {

	@AfterEach
	void tearDown() {
		MyriadSelectionCache.invalidate();
	}

	@Test
	void reusesSnapshotAndSeparatesLevelPoolTickAndInvalidation() {
		Level level = mockLevel(10L);
		Level otherLevel = mockLevel(10L);
		List<ResourceLocation> firstPool = IntStream.range(0, 12).mapToObj(i -> id("first_" + i)).toList();
		List<ResourceLocation> secondPool = IntStream.range(0, 12).mapToObj(i -> id("second_" + i)).toList();

		List<ResourceLocation> cached = MyriadSelectionCache.selectDistinctBeeTypesCached(3, level, firstPool);
		assertEquals(3, cached.size());
		assertTrue(firstPool.containsAll(cached));
		assertSame(cached, MyriadSelectionCache.selectDistinctBeeTypesCached(3, level, firstPool));

		List<ResourceLocation> fromSecondPool = MyriadSelectionCache.selectDistinctBeeTypesCached(3, level, secondPool);
		assertEquals(3, fromSecondPool.size());
		assertTrue(secondPool.containsAll(fromSecondPool));
		assertNotSame(cached, fromSecondPool);

		List<ResourceLocation> fromOtherLevel = MyriadSelectionCache.selectDistinctBeeTypesCached(3, otherLevel, secondPool);
		assertNotSame(fromSecondPool, fromOtherLevel);

		when(otherLevel.getGameTime()).thenReturn(11L);
		List<ResourceLocation> nextTick = MyriadSelectionCache.selectDistinctBeeTypesCached(3, otherLevel, secondPool);
		assertNotSame(fromOtherLevel, nextTick);

		MyriadSelectionCache.onBeeTypesUpdated();
		List<ResourceLocation> afterVersionBump = MyriadSelectionCache.selectDistinctBeeTypesCached(3, otherLevel, secondPool);
		assertNotSame(nextTick, afterVersionBump);

		MyriadSelectionCache.invalidate();
		List<ResourceLocation> afterInvalidate = MyriadSelectionCache.selectDistinctBeeTypesCached(3, otherLevel, secondPool);
		assertNotSame(afterVersionBump, afterInvalidate);
	}

	@Test
	void publishesAtomicallyUnderConcurrentAccessAndInvalidation() throws Exception {
		List<ResourceLocation> poolA = IntStream.range(0, 20).mapToObj(i -> id("pool_a_" + i)).toList();
		List<ResourceLocation> poolB = IntStream.range(0, 20).mapToObj(i -> id("pool_b_" + i)).toList();
		Level level = mock(Level.class);
		when(level.getGameTime()).thenReturn(42L);
		when(level.getRandom()).thenAnswer(invocation -> RandomSource.createThreadSafe());

		ExecutorService executor = Executors.newFixedThreadPool(4);
		CountDownLatch start = new CountDownLatch(1);
		AtomicBoolean stop = new AtomicBoolean(false);
		try {
			List<Future<?>> futures = new ArrayList<>();
			for (int t = 0; t < 3; t++) {
				List<ResourceLocation> myPool = (t % 2 == 0) ? poolA : poolB;
				futures.add(executor.submit(() -> {
					start.await();
					for (int i = 0; i < 4000; i++) {
						List<ResourceLocation> selected = MyriadSelectionCache.selectDistinctBeeTypesCached(3, level, myPool);
						assertEquals(3, selected.size(), "Cached selection must never be empty or truncated");
						assertTrue(myPool.containsAll(selected), "Cached selection must belong to caller's pool");
					}
					return null;
				}));
			}
			futures.add(executor.submit(() -> {
				start.await();
				while (!stop.get()) {
					MyriadSelectionCache.invalidate();
				}
				return null;
			}));

			start.countDown();
			for (int i = 0; i < 3; i++) {
				futures.get(i).get();
			}
			stop.set(true);
			futures.get(3).get();
		} finally {
			stop.set(true);
			executor.shutdownNow();
		}
	}

	private static Level mockLevel(long gameTime) {
		Level level = mock(Level.class);
		when(level.getGameTime()).thenReturn(gameTime);
		when(level.getRandom()).thenReturn(RandomSource.create(5));
		return level;
	}

	private static ResourceLocation id(String path) {
		return ResourceLocation.fromNamespaceAndPath("productivebees", path);
	}
}
