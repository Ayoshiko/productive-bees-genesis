package com.ayoshiko.productivebeesgenesis.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.toml.TomlWriter;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 真实 Forge 规格与 NightConfig 落盘回读，覆盖文件选择、重启和事务中断。 */
class ServerConfigMigrationForgeTest {
	private static final String OLD = ModConfig.LEGACY_SERVER_FILE_NAME;
	private static final String PLAY = ModConfig.GAMEPLAY_SERVER_FILE_NAME;
	private static final String MACHINES = ModConfig.MACHINES_SERVER_FILE_NAME;
	private static final String CAPACITIES = ModConfig.CAPACITIES_SERVER_FILE_NAME;
	private static final String INTERVAL = "mek_centrifuge.ae2.aeInputIntervalTicks";
	private static final String STORAGE = "mek_centrifuge.basic.energyStorage";
	private static final String STACK = "mek_apiary.stack_multiplier.mekanism";
	private static final String MARKER = ".productivebeesgenesis-server-migration.pending";
	private static final long EXACT = 9_007_199_254_740_992L;

	@TempDir Path root;
	private Path world;
	private Path base;
	private Path defaults;

	@BeforeEach
	void directories() throws IOException {
		world = Files.createDirectories(root.resolve("first/serverconfig"));
		base = Files.createDirectories(root.resolve("config"));
		defaults = Files.createDirectories(root.resolve("defaultconfigs"));
	}

	@Test
	void redistributionAndUpdatePreserveSingleUnitPlayerEdits() throws IOException {
		String old = legacy(17, EXACT, 3);
		Files.writeString(world.resolve(OLD), old);
		prepare(world);
		assertFalse(Files.exists(world.resolve(OLD)));
		assertEquals(old, Files.readString(ServerConfigMigrationBackups.primaryBackup(world)));
		assertEquals("CUSTOM", read(world, PLAY).get("balanceProfile"));
		assertEquals(List.of(3, 6, 12, 24), read(world, CAPACITIES).get(STACK));
		assertEquals(17, read(world, MACHINES).getInt(INTERVAL));
		assertEquals(EXACT, read(world, MACHINES).getLong(STORAGE));
		for (var target : realTargets()) {
			assertTrue(target.spec().isCorrect(read(world, target.fileName())), target.fileName());
		}

		CommentedConfig machines = read(world, MACHINES);
		machines.set(STORAGE, EXACT + 1);
		machines.removeComment(INTERVAL);
		write(world.resolve(MACHINES), machines);
		String edited = Files.readString(world.resolve(MACHINES));
		Files.writeString(world.resolve(OLD), old);
		prepare(world);
		assertEquals(edited, Files.readString(world.resolve(MACHINES)));
		assertFalse(Files.exists(world.resolve(OLD + ".migrated-2.bak")));

		String next = legacy(23, EXACT + 2, 4);
		Files.writeString(world.resolve(OLD), next);
		prepare(world);
		assertEquals(EXACT + 1, read(world, MACHINES).getLong(STORAGE));
		assertEquals(23, read(world, MACHINES).getInt(INTERVAL));
		assertEquals(List.of(4, 8, 16, 32), read(world, CAPACITIES).get(STACK));
		assertTrue(ModConfig.MACHINES_SERVER_SPEC.isCorrect(read(world, MACHINES)));
		assertEquals(next, Files.readString(world.resolve(OLD + ".migrated-2.bak")));
		prepare(world);
		assertFalse(Files.exists(world.resolve(OLD + ".migrated-3.bak")));
	}

	@Test
	void globalSettingsSeedOnlyMissingFilesAndNeverReadAnotherWorld() throws IOException {
		Files.writeString(base.resolve(OLD), legacy(17, EXACT, 3));
		String player = "[mek_centrifuge.ae2]\naeInputIntervalTicks = 19\n";
		Files.writeString(world.resolve(MACHINES), player);
		prepare(world);
		assertEquals(player, Files.readString(world.resolve(MACHINES)));
		assertEquals(17, read(base, MACHINES).getInt(INTERVAL));
		assertTrue(Files.isRegularFile(ServerConfigMigrationBackups.primaryBackup(base)));
		assertFalse(Files.exists(ServerConfigMigrationBackups.primaryBackup(world)));

		Path second = root.resolve("second/serverconfig");
		prepare(second);
		assertEquals(17, read(second, MACHINES).getInt(INTERVAL));
		Files.writeString(base.resolve(OLD), legacy(23, EXACT + 3, 4));
		prepare(world);
		prepare(second);
		assertEquals(player, Files.readString(world.resolve(MACHINES)));
		assertEquals(17, read(second, MACHINES).getInt(INTERVAL));
		Path third = root.resolve("third/serverconfig");
		prepare(third);
		assertEquals(23, read(third, MACHINES).getInt(INTERVAL));
		assertEquals(List.of(4, 8, 16, 32), read(third, CAPACITIES).get(STACK));
	}

	@Test
	void worldWinsOverGlobalAndDefaultsOnFirstAndLaterStarts() throws IOException {
		String template = legacy(67, 867L, 7);
		Files.writeString(defaults.resolve(OLD), template);
		Files.writeString(base.resolve(OLD), legacy(32, 234L, 4));
		Files.writeString(world.resolve(OLD), legacy(17, 123L, 3));
		prepare(world);
		assertTrue(Files.exists(base.resolve(OLD)));
		prepare(world);
		assertEquals(17, read(world, MACHINES).getInt(INTERVAL));
		assertEquals(32, read(base, MACHINES).getInt(INTERVAL));
		assertEquals(template, Files.readString(defaults.resolve(OLD)));
	}

	@Test
	void defaultsDoNotRevertAnExplicitlyMigratedWorldOnRestart() throws IOException {
		Files.writeString(world.resolve(OLD), legacy(17, 123L, 3));
		Files.writeString(defaults.resolve(OLD), legacy(67, 867L, 7));
		prepare(world);
		prepare(world);
		assertEquals(17, read(world, MACHINES).getInt(INTERVAL));
		assertFalse(Files.exists(world.resolve(OLD + ".migrated-2.bak")));
		Path second = root.resolve("second/serverconfig");
		prepare(second);
		assertEquals(67, read(second, MACHINES).getInt(INTERVAL));
	}

	@Test
	void templatesAndExistingWorldFilesAreReadOnlyEvenForWorldDefaults() throws IOException {
		String template = legacy(31, 999L, 7);
		Files.writeString(defaults.resolve(OLD), template);
		String partial = "[mek_centrifuge.fluid_tank_multiplier]\nmekanism = [3, 6, 12, 24]\n";
		Files.writeString(defaults.resolve(CAPACITIES), partial);
		Files.writeString(defaults.resolve(MACHINES), "[unused-broken-template");
		write(world.resolve(MACHINES), realTargets().get(1).current());
		String before = Files.readString(world.resolve(MACHINES));
		prepare(world);
		prepare(world);
		assertEquals(before, Files.readString(world.resolve(MACHINES)));
		assertEquals(List.of(3, 6, 12, 24), read(world, CAPACITIES).get("mek_centrifuge.fluid_tank_multiplier.mekanism"));
		assertEquals(List.of(7, 14, 28, 56), read(world, CAPACITIES).get(STACK));
		assertEquals(template, Files.readString(defaults.resolve(OLD)));
		assertEquals(partial, Files.readString(defaults.resolve(CAPACITIES)));
		assertEquals("[unused-broken-template", Files.readString(defaults.resolve(MACHINES)));
		assertFalse(Files.exists(ServerConfigMigrationBackups.primaryBackup(defaults)));
		assertEquals(template, Files.readString(ServerConfigMigrationBackups.primaryBackup(world)));
	}

	@Test
	void invalidLegacyAndInvalidTemplateLeaveNoPartialWorldState() throws IOException {
		String malformed = "balanceProfile = [";
		Files.writeString(world.resolve(OLD), malformed);
		assertThrows(ParsingException.class, () -> prepare(world));
		assertEquals(malformed, Files.readString(world.resolve(OLD)));
		assertFalse(Files.exists(world.resolve(PLAY)));
		Files.move(world.resolve(OLD), defaults.resolve(OLD));
		assertThrows(ParsingException.class, () -> prepare(world));
		assertEquals(malformed, Files.readString(defaults.resolve(OLD)));
		try (var files = Files.list(world)) {
			assertTrue(files.findAny().isEmpty());
		}
		Files.writeString(defaults.resolve(OLD), legacy(13, 81L, 2));
		prepare(world);
		assertEquals(13, read(world, MACHINES).getInt(INTERVAL));
	}

	@Test
	void unreadableGlobalSplitFileIsNotPublishedAsAWorldOverride() throws IOException {
		Files.writeString(base.resolve(MACHINES), "[broken");
		assertThrows(ParsingException.class, () -> prepare(world));
		assertFalse(Files.exists(world.resolve(MACHINES)));
		Files.writeString(base.resolve(MACHINES), "[mek_centrifuge.ae2]\naeInputIntervalTicks = 37\n");
		prepare(world);
		assertEquals(37, read(world, MACHINES).getInt(INTERVAL));
	}

	@Test
	void groupedAndSparseMatricesAreDetachedAndPreserveMissingValues() throws IOException {
		var targets = realTargets();
		var baseline = targets.get(2).current();
		List<Integer> initial = new ArrayList<>(List.of(3, 6, 12, 24));
		baseline.set(STACK, initial);
		String other = "mek_centrifuge.fluid_tank_multiplier.mekanism";
		baseline.set(other, initial);
		var old = CommentedConfig.inMemory();
		old.set("balanceProfile", "CUSTOM");
		old.set("mek_apiary.stack_multiplier.advanced", 7);
		old.set("mek_apiary.stack_multiplier.elite", 0);
		old.set(INTERVAL, 19);
		var planned = ServerConfigMigrationService.createPlan(old, targets);
		var migrated = planned.targets().get(2).content();
		assertEquals(List.of(3, 7, 12, 24), migrated.get(STACK));
		assertEquals(List.of(3, 6, 12, 24), baseline.get(STACK));
		assertNotSame(initial, migrated.get(other));
		assertEquals(10, targets.get(1).current().getInt(INTERVAL));
		assertEquals(19, planned.targets().get(1).content().getInt(INTERVAL));
		assertEquals(1, planned.invalidValues());
		old.set(STACK, List.of(4, 8, 16, 32));
		var grouped = ServerConfigMigrationService.createPlan(old, targets);
		assertEquals(List.of(4, 8, 16, 32), grouped.targets().get(2).content().get(STACK));
		assertTrue(grouped.unknownPaths().isEmpty());
	}

	@Test
	void updateKeepsPlayerChangedGroupAsAUnitAndMigratesOtherSettings() throws IOException {
		Files.writeString(world.resolve(OLD), legacy(17, EXACT, 3));
		prepare(world);
		var current = read(world, CAPACITIES);
		List<Integer> player = List.of(3, 7, 12, 24);
		current.set(STACK, player);
		write(world.resolve(CAPACITIES), current);
		Files.writeString(world.resolve(OLD), legacy(23, EXACT, 4));
		prepare(world);
		assertEquals(player, read(world, CAPACITIES).get(STACK));
		assertEquals(23, read(world, MACHINES).getInt(INTERVAL));
	}

	@Test
	void malformedNumbersDoNotSilentlyTruncateAndBooleanStringsAreTyped() throws IOException {
		CommentedConfig old = CommentedConfig.inMemory();
		old.set(INTERVAL, 15.5D);
		old.set(STORAGE, Math.scalb(1.0, 63));
		old.set("mek_apiary.pb_upgrade.productivityMaxCount", 3.5D);
		old.set("myriadCreationsEnabled", "false");
		var plan = ServerConfigMigrationService.createPlan(old, realTargets());
		assertEquals(3, plan.invalidValues());
		assertEquals(false, plan.targets().get(0).content().get("myriadCreationsEnabled"));
		CommentedConfig machines = plan.targets().get(1).content();
		assertEquals(10, machines.getInt(INTERVAL));
		assertEquals(100_000L, machines.getLong(STORAGE));
		assertEquals(8, machines.getInt("mek_apiary.pb_upgrade.productivityMaxCount"));
	}

	@Test
	void rollbackPrecedesFirstEligibilityCheckAndHandlesAbsentFiles() throws IOException {
		var player = realTargets().get(0).current();
		player.set("myriadCreationsEnabled", false);
		write(world.resolve(PLAY), player);
		String before = Files.readString(world.resolve(PLAY));
		Files.writeString(world.resolve(OLD), "myriadCreationsEnabled = true\n" + legacy(17, 241L, 3));
		simulatePowerLoss();
		assertEquals(true, read(world, PLAY).get("myriadCreationsEnabled"));
		assertTrue(Files.isRegularFile(world.resolve(MACHINES)));
		prepare(world);
		assertEquals(before, Files.readString(world.resolve(PLAY)));
		assertEquals(17, read(world, MACHINES).getInt(INTERVAL));
		assertTrue(Files.exists(ServerConfigMigrationBackups.primaryBackup(world)));
		assertFalse(Files.exists(world.resolve(MARKER)));
		try (var paths = Files.list(world)) {
			assertTrue(paths.noneMatch(path -> path.getFileName().toString().contains("migration")));
		}
	}

	@Test
	void brokenRollbackCannotReplaceTheOriginalOrDiscardRecoveryEvidence() throws IOException {
		write(world.resolve(PLAY), realTargets().get(0).current());
		String old = legacy(17, 71L, 3);
		Files.writeString(world.resolve(OLD), old);
		simulatePowerLoss();
		String staged = Files.readString(world.resolve(PLAY));
		Path rollback = world.resolve("." + PLAY + ".migration.rollback");
		Files.writeString(rollback, "damaged");
		assertThrows(IOException.class, () -> prepare(world));
		assertEquals(staged, Files.readString(world.resolve(PLAY)));
		assertEquals("damaged", Files.readString(rollback));
		assertEquals(old, Files.readString(world.resolve(OLD)));
		assertTrue(Files.exists(world.resolve(MARKER)));
		assertFalse(Files.exists(ServerConfigMigrationBackups.primaryBackup(world)));
	}

	@Test
	void damagedPreviousRevisionProtectsExistingNonDefaultsAndKeepsBothBackups() throws IOException {
		Files.writeString(world.resolve(OLD), legacy(17, EXACT, 3));
		prepare(world);
		Path first = ServerConfigMigrationBackups.primaryBackup(world);
		Files.writeString(first, "[damaged");
		String update = "myriadCreationsEnabled = false\n" + legacy(23, EXACT + 2, 4);
		Files.writeString(world.resolve(OLD), update);
		prepare(world);
		assertEquals("[damaged", Files.readString(first));
		assertEquals(update, Files.readString(world.resolve(OLD + ".migrated-2.bak")));
		assertEquals(17, read(world, MACHINES).getInt(INTERVAL));
		assertEquals(EXACT, read(world, MACHINES).getLong(STORAGE));
		assertEquals(List.of(3, 6, 12, 24), read(world, CAPACITIES).get(STACK));
		assertEquals(false, read(world, PLAY).get("myriadCreationsEnabled"));
	}

	@Test
	void committedMigrationIsNotReplayedAfterRedistributionBetweenCommitAndCleanup() throws IOException {
		String old = legacy(17, EXACT, 3);
		Files.writeString(world.resolve(OLD), old);
		simulatePowerLoss();
		Files.move(world.resolve("." + CAPACITIES + ".migration.tmp"), world.resolve(CAPACITIES));
		Files.move(world.resolve(OLD), ServerConfigMigrationBackups.primaryBackup(world));
		Files.writeString(world.resolve(OLD), old);
		prepare(world);
		assertEquals(17, read(world, MACHINES).getInt(INTERVAL));
		assertEquals(EXACT, read(world, MACHINES).getLong(STORAGE));
		assertEquals(List.of(3, 6, 12, 24), read(world, CAPACITIES).get(STACK));
		assertFalse(Files.exists(world.resolve(MARKER)));
		assertFalse(Files.exists(world.resolve(OLD + ".migrated-2.bak")));
	}

	@Test
	void damagedCommitBackupLeavesBothTransactionAndRecoveryArtifactsInPlace() throws IOException {
		Files.writeString(world.resolve(OLD), legacy(17, EXACT, 3));
		simulatePowerLoss();
		Files.move(world.resolve("." + CAPACITIES + ".migration.tmp"), world.resolve(CAPACITIES));
		Path backup = ServerConfigMigrationBackups.primaryBackup(world);
		Files.move(world.resolve(OLD), backup);
		Files.writeString(backup, "truncated");
		assertThrows(IOException.class, () -> prepare(world));
		assertTrue(Files.exists(world.resolve(MARKER)));
		assertTrue(Files.exists(world.resolve("." + PLAY + ".migration.absent")));
		assertEquals("truncated", Files.readString(backup));
		assertEquals(17, read(world, MACHINES).getInt(INTERVAL));
	}

	@Test
	void partialPlansReportOnlyKeysUnknownToTheFullSchema() throws IOException {
		var old = CommentedConfig.inMemory();
		old.set("balanceProfile", "CUSTOM");
		old.set("mek_apiary.stack_multiplier.advanced", 7);
		old.set("mek_apiary.stack_multiplier.future", 9);
		old.set(INTERVAL, 19);
		old.set("untouched.optionalSetting", false);
		var plan = ServerConfigMigrationService.createPlan(old, List.of(realTargets().get(1)));
		assertEquals(Set.of("mek_apiary.stack_multiplier.future", "untouched.optionalSetting"), plan.unknownPaths());
		assertEquals(19, plan.targets().get(0).content().getInt(INTERVAL));
	}

	@Test
	void removingOlderBackupsDoesNotChangeTheLatestRevision() throws IOException {
		Path newest = world.resolve(OLD + ".migrated-3.bak");
		Files.writeString(newest, legacy(17, EXACT, 3));
		assertEquals(newest, ServerConfigMigrationBackups.newestBackup(world));
		assertEquals(world.resolve(OLD + ".migrated-4.bak"), ServerConfigMigrationBackups.nextFreeBackup(world));
	}

	private void simulatePowerLoss() throws IOException {
		var old = read(world, OLD);
		var plan = ServerConfigMigrationService.createPlan(old, realTargets());
		assertThrows(InterruptedWrite.class, () -> ServerConfigMigrationFiles.commitFiles(world,
				world.resolve(OLD), ServerConfigMigrationBackups.nextFreeBackup(world), plan,
				(index, path) -> {
					if (index == 2) throw new InterruptedWrite();
				}));
	}

	private static final class InterruptedWrite extends Error {
	}

	private void prepare(Path directory) throws IOException {
		ServerConfigMigrationService.prepare(directory, base, defaults);
	}

	private static String legacy(int interval, long storage, int basic) {
		return """
				balanceProfile = "CUSTOM"
				[mek_centrifuge.basic]
				energyStorage = %d
				[mek_centrifuge.ae2]
				aeInputIntervalTicks = %d
				[mek_apiary.stack_multiplier]
				basic = %d
				advanced = %d
				elite = %d
				ultimate = %d
				""".formatted(storage, interval, basic, 2 * basic, 4 * basic, 8 * basic);
	}

	private List<ServerConfigMigrationService.MigrationTarget> realTargets() {
		return List.of(target(PLAY, ModConfig.GAMEPLAY_SERVER_SPEC), target(MACHINES, ModConfig.MACHINES_SERVER_SPEC),
				target(CAPACITIES, ModConfig.CAPACITIES_SERVER_SPEC));
	}

	private ServerConfigMigrationService.MigrationTarget target(String file, ForgeConfigSpec spec) {
		var current = CommentedConfig.inMemory();
		spec.correct(current);
		return new ServerConfigMigrationService.MigrationTarget(file, spec, world.resolve(file), current);
	}

	private static CommentedConfig read(Path directory, String file) throws IOException {
		return ServerConfigMigrationFiles.parse(directory.resolve(file));
	}

	private static void write(Path file, CommentedConfig config) throws IOException {
		try (var writer = Files.newBufferedWriter(file)) {
			new TomlWriter().write(config, writer);
		}
	}
}
