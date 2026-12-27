package com.ayoshiko.productivebeesgenesis.config;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.mek.DevModeManager;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerConfigRuntimeForgeTest {
	private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
	private Connection connected;

	@AfterEach
	void cleanup() {
		ServerConfigRuntime.endConnection(connected);
		ModConfig.GAMEPLAY_SERVER_SPEC.setConfig(null);
		ModConfig.MACHINES_SERVER_SPEC.setConfig(null);
		ModConfig.CAPACITIES_SERVER_SPEC.setConfig(null);
	}

	@Test
	void remoteSnapshotsFreezeCapacityAndRespectAuthoritativeCustomSettings(@TempDir Path root) throws IOException {
		bind(BalancePreset.BASIC, 3);
		connected = new Connection(PacketFlow.CLIENTBOUND);
		assertTrue(ServerConfigRuntime.beginConnection(connected, queue::add));
		assertFalse(ServerConfigRuntime.beginConnection(connected, queue::add));
		assertEquals(1, queue.size());
		CommentedConfig synced = bind(BalancePreset.CUSTOM, 4);
		queue.remove().run();
		assertEquals(BalancePreset.BASIC, BalanceConfig.preset());
		assertEquals(3, capacity());
		assertFalse(MyriadCreationsEventHandler.isMyriadCreationsEnabled());

		Path file = root.resolve(ModConfig.GAMEPLAY_SERVER_FILE_NAME);
		String original = "myriadCreationsEnabled = true\n";
		Files.writeString(file, original);
		try (var local = CommentedFileConfig.builder(file).sync().autosave().build()) {
			local.load();
			ServerConfigRuntime.onServerConfigData(local, true);
			ServerConfigRuntime.onServerConfigData(synced, false);
			assertTrue(queue.isEmpty());
			ServerConfigRuntime.onServerConfigData(synced, true);
			ServerConfigRuntime.onServerConfigData(synced, true);
			assertEquals(1, queue.size());
			queue.remove().run();
			assertEquals(BalancePreset.CUSTOM, BalanceConfig.preset());
			assertFalse(BalanceConfig.productivityTiersExclusive());
			assertEquals(false, synced.get("balance.productivityUpgradeTiersExclusive"));
			assertEquals(3, capacity());
		}
		assertEquals(original, Files.readString(file));
		assertTrue(ServerConfigRuntime.endConnection(connected));
		assertEquals(1, capacity());
		assertTrue(MyriadCreationsEventHandler.isMyriadCreationsEnabled());
	}

	@Test
	void queuedSnapshotsAndOldDisconnectCannotAffectTheNextConnection() {
		bind(BalancePreset.CUSTOM, 3);
		connected = new Connection(PacketFlow.CLIENTBOUND);
		assertTrue(ServerConfigRuntime.beginConnection(connected, queue::add));
		DevModeManager.setEnabled(true);
		DevModeManager.setEnabled("config_apply", true);
		Connection previous = connected;
		bind(BalancePreset.BASIC, 4);
		connected = new Connection(PacketFlow.CLIENTBOUND);
		assertTrue(ServerConfigRuntime.beginConnection(connected, queue::add));
		assertFalse(ServerConfigRuntime.endConnection(previous));
		assertFalse(DevModeManager.isEnabled());
		assertTrue(DevModeManager.getFeatureStates().isEmpty());
		assertEquals(2, queue.size());
		queue.remove().run();
		assertEquals(1, capacity());
		assertTrue(MyriadCreationsEventHandler.isMyriadCreationsEnabled());
		queue.remove().run();
		assertEquals(4, capacity());
		assertFalse(MyriadCreationsEventHandler.isMyriadCreationsEnabled());
		assertEquals(BalancePreset.BASIC, BalanceConfig.preset());
	}

	@Test
	void incompleteSyncDoesNotPublishBeforeAllSpecsAreBound() {
		connected = new Connection(PacketFlow.CLIENTBOUND);
		assertTrue(ServerConfigRuntime.beginConnection(connected, queue::add));
		CommentedConfig game = settings(ModConfig.GAMEPLAY_SERVER_SPEC);
		game.set("myriadCreationsEnabled", false);
		ModConfig.GAMEPLAY_SERVER_SPEC.setConfig(game);
		ServerConfigRuntime.onServerConfigData(game, true);
		CommentedConfig machines = settings(ModConfig.MACHINES_SERVER_SPEC);
		ModConfig.MACHINES_SERVER_SPEC.setConfig(machines);
		ServerConfigRuntime.onServerConfigData(machines, true);
		assertTrue(queue.isEmpty());
		CommentedConfig capacities = bindCapacities(5);
		ServerConfigRuntime.onServerConfigData(capacities, true);
		assertEquals(1, queue.size());
		queue.remove().run();
		assertEquals(5, capacity());
	}

	private static CommentedConfig settings(ForgeConfigSpec spec) {
		CommentedConfig settings = CommentedConfig.inMemory();
		spec.correct(settings);
		return settings;
	}

	private static CommentedConfig bind(BalancePreset preset, int basic) {
		CommentedConfig game = settings(ModConfig.GAMEPLAY_SERVER_SPEC);
		game.set("myriadCreationsEnabled", false);
		game.set("balanceProfile", preset.name());
		game.set("balance.productivityUpgradeTiersExclusive", false);
		ModConfig.GAMEPLAY_SERVER_SPEC.setConfig(game);
		ModConfig.MACHINES_SERVER_SPEC.setConfig(settings(ModConfig.MACHINES_SERVER_SPEC));
		bindCapacities(basic);
		return game;
	}

	private static CommentedConfig bindCapacities(int basic) {
		CommentedConfig capacities = settings(ModConfig.CAPACITIES_SERVER_SPEC);
		capacities.set("mek_apiary.stack_multiplier.mekanism", List.of(basic, 2 * basic, 4 * basic, 8 * basic));
		ModConfig.CAPACITIES_SERVER_SPEC.setConfig(capacities);
		return capacities;
	}

	private static int capacity() {
		return FactoryTierConfigService.current().apiaryOutputStack(FactoryTierKey.BASIC);
	}
}
