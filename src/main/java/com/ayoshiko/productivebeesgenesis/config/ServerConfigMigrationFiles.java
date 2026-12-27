package com.ayoshiko.productivebeesgenesis.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.electronwill.nightconfig.toml.TomlWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;

/** 配置迁移的文件事务、回滚和崩溃恢复实现。 */
final class ServerConfigMigrationFiles {

	private static final Logger LOGGER = LoggerFactory.getLogger(
			"ProductiveBeesGenesis/ConfigMigrationFiles");
	private static final String MARKER_FILE_NAME =
			".productivebeesgenesis-server-migration.pending";
	private static final String STAGE_SUFFIX = ".migration.tmp";
	private static final String ROLLBACK_SUFFIX = ".migration.rollback";
	private static final String ABSENT_SUFFIX = ".migration.absent";

	private ServerConfigMigrationFiles() {
	}

	static void commitFiles(
			Path directory,
			Path legacyPath,
			Path backupPath,
			ServerConfigMigrationService.MigrationPlan plan,
			ReplacementObserver observer) throws IOException {
		Path marker = directory.resolve(MARKER_FILE_NAME);
		if (Files.exists(marker)) throw new IOException("上一轮配置迁移尚未完成恢复: " + marker);
		Map<Path, RollbackState> rollbacks = new LinkedHashMap<>();
		Map<Path, Path> stages = new LinkedHashMap<>();
		boolean replacing = false;
		try {
			if (Files.exists(backupPath)) {
				throw new IOException("迁移备份已存在，拒绝覆盖: " + backupPath);
			}
			for (ServerConfigMigrationService.PlannedTarget target : plan.targets()) {
				Path destination = target.target().path();
				Path stage = stagePath(destination);
				stages.put(destination, stage);
				writeConfig(stage, target.content());
				CommentedConfig staged = parse(stage);
				if (!target.target().spec().isCorrect(staged) || !sameValues(target, staged)) {
					throw new IOException("临时配置校验失败: " + stage);
				}
			}
			for (Path destination : stages.keySet()) {
				if (Files.isRegularFile(destination)) {
					Path rollback = rollbackPath(destination);
					Files.deleteIfExists(absentPath(destination));
					Files.copy(destination, rollback,
							StandardCopyOption.REPLACE_EXISTING,
							StandardCopyOption.COPY_ATTRIBUTES);
					rollbacks.put(destination, new RollbackState(rollback, false));
				} else if (Files.exists(destination)) {
					throw new IOException("新配置目标不是常规文件: " + destination);
				} else {
					Path absentMarker = absentPath(destination);
					Files.deleteIfExists(rollbackPath(destination));
					Files.writeString(absentMarker, "absent\n", StandardCharsets.US_ASCII);
					rollbacks.put(destination, new RollbackState(absentMarker, true));
				}
			}
			// 所有副本写完后才发布标记，崩溃恢复不能把写了一半的副本当作原文件。
			writeMarker(marker, legacyPath, backupPath, rollbacks);
			replacing = true;
			int index = 0;
			for (Map.Entry<Path, Path> entry : stages.entrySet()) {
				observer.beforeReplace(index++, entry.getKey());
				moveReplace(entry.getValue(), entry.getKey());
			}
			moveWithoutReplace(legacyPath, backupPath);
		} catch (IOException | RuntimeException exception) {
			try {
				if (replacing) {
					recoverInterruptedMigration(directory, List.copyOf(stages.keySet()), legacyPath, backupPath);
				}
			} catch (IOException | RuntimeException recoveryFailure) {
				exception.addSuppressed(recoveryFailure);
				// 回滚不完整时保留 marker 与原文件副本，下一次启动必须先完成恢复。
				throw exception;
			}
			if (!replacing) cleanup(marker, stages.values(), rollbackPaths(rollbacks));
			throw exception;
		}
		cleanup(marker, stages.values(), rollbackPaths(rollbacks));
	}

	static void recoverInterruptedMigration(
			Path directory,
			List<Path> destinations,
			Path legacyPath,
			Path backupPath) throws IOException {
		Path marker = directory.resolve(MARKER_FILE_NAME);
		if (!Files.exists(marker)) return;
		Properties recorded = new Properties();
		try (Reader reader = Files.newBufferedReader(marker, StandardCharsets.US_ASCII)) {
			recorded.load(reader);
		}
		boolean legacyMarker = recorded.size() == 1 && "".equals(recorded.getProperty("pending"));
		boolean committed = legacyMarker ? !Files.exists(legacyPath) && Files.isRegularFile(backupPath)
				: hasCommittedBackup(directory, recorded);
		List<Path> stages = new ArrayList<>();
		Map<Path, RollbackState> rollbacks = new LinkedHashMap<>();
		for (Path destination : destinations) {
			String expected = recorded.getProperty(destination.getFileName().toString());
			if (!legacyMarker && expected == null) continue;
			stages.add(stagePath(destination));
			Path rollback = rollbackPath(destination);
			Path absentMarker = absentPath(destination);
			if (legacyMarker && !Files.exists(rollback) && !Files.exists(absentMarker)) continue;
			boolean absent = legacyMarker ? !Files.exists(rollback) : "absent".equals(expected);
			RollbackState state = new RollbackState(absent ? absentMarker : rollback, absent);
			if (!committed && (!Files.isRegularFile(state.path())
					|| (!legacyMarker && !state.signature().equals(expected)))) {
				throw new IOException("迁移恢复副本丢失或损坏: " + state.path());
			}
			rollbacks.put(destination, state);
		}
		if (!legacyMarker && (!Integer.toString(rollbacks.size()).equals(recorded.getProperty("count"))
				|| recorded.size() != rollbacks.size() + 3)) {
			throw new IOException("迁移恢复记录不完整: " + marker);
		}
		if (!committed) {
			restoreRollbacks(rollbacks);
			LOGGER.warn("检测到未完成的配置迁移，已恢复迁移前的新配置文件");
		}
		cleanup(marker, stages, rollbackPaths(rollbacks));
	}

	private static boolean hasCommittedBackup(Path directory, Properties recorded) throws IOException {
		if (!recorded.containsKey("backup") || !recorded.containsKey("source")) {
			throw new IOException("配置迁移标记损坏: " + directory);
		}
		// 备份落盘即为提交点。此后即使整合包再次放入旧文件，也不能撤销本次已提交的配置。
		Path newest = ServerConfigMigrationBackups.newestBackup(directory);
		if (newest == null || !newest.getFileName().toString().equals(recorded.getProperty("backup"))) {
			return false;
		}
		if (!Files.isRegularFile(newest) || !checksum(newest).equals(recorded.getProperty("source"))) {
			throw new IOException("配置迁移备份损坏: " + newest);
		}
		return true;
	}

	private static void writeMarker(Path marker, Path legacy, Path backup, Map<Path, RollbackState> rollbacks)
			throws IOException {
		Properties recorded = new Properties();
		recorded.setProperty("backup", backup.getFileName().toString());
		recorded.setProperty("source", checksum(legacy));
		recorded.setProperty("count", Integer.toString(rollbacks.size()));
		for (var entry : rollbacks.entrySet()) {
			recorded.setProperty(entry.getKey().getFileName().toString(), entry.getValue().signature());
		}
		Path temporary = stagePath(marker);
		try {
			try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.US_ASCII)) {
				recorded.store(writer, null);
			}
			moveWithoutReplace(temporary, marker);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	private static boolean sameValues(ServerConfigMigrationService.PlannedTarget target, CommentedConfig staged) {
		for (var setting : ConfigTraversal.configValues(target.target().spec())) {
			if (!ConfigTraversal.sameValue(target.content().get(setting.getPath()), staged.get(setting.getPath()))) {
				return false;
			}
		}
		return true;
	}

	static void copyInitialConfig(Path source, Path destination) throws IOException {
		Path stage = stagePath(destination);
		try {
			Files.copy(source, stage, StandardCopyOption.REPLACE_EXISTING);
			parse(stage);
			moveWithoutReplace(stage, destination);
		} finally {
			Files.deleteIfExists(stage);
		}
	}

	static CommentedConfig parse(Path path) throws IOException {
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			return new TomlParser().parse(reader);
		}
	}

	private static void restoreRollbacks(Map<Path, RollbackState> rollbacks) throws IOException {
		IOException failure = null;
		for (Map.Entry<Path, RollbackState> entry : rollbacks.entrySet()) {
			try {
				if (entry.getValue().wasAbsent()) {
					Files.deleteIfExists(entry.getKey());
				} else {
					Files.copy(entry.getValue().path(), entry.getKey(),
							StandardCopyOption.REPLACE_EXISTING,
							StandardCopyOption.COPY_ATTRIBUTES);
				}
			} catch (IOException exception) {
				if (failure == null) failure = exception;
				else failure.addSuppressed(exception);
			}
		}
		if (failure != null) throw failure;
	}

	private static List<Path> rollbackPaths(Map<Path, RollbackState> rollbacks) {
		return rollbacks.values().stream().map(RollbackState::path).toList();
	}

	private static void writeConfig(Path path, CommentedConfig config) throws IOException {
		try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
				StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
			new TomlWriter().write(config, writer);
		}
	}

	private static void moveReplace(Path source, Path target) throws IOException {
		try {
			Files.move(source, target,
					StandardCopyOption.ATOMIC_MOVE,
					StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException exception) {
			Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static void moveWithoutReplace(Path source, Path target) throws IOException {
		if (Files.exists(target)) throw new IOException("目标文件已存在: " + target);
		try {
			Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException exception) {
			Files.move(source, target);
		}
	}

	private static void cleanup(Path marker, Iterable<Path> stages, Iterable<Path> rollbacks) {
		deleteQuietly(marker);
		if (Files.exists(marker)) return;
		for (Path stage : stages) deleteQuietly(stage);
		for (Path rollback : rollbacks) deleteQuietly(rollback);
	}

	private static void deleteQuietly(Path path) {
		try {
			Files.deleteIfExists(path);
		} catch (IOException exception) {
			LOGGER.warn("无法删除配置迁移临时文件：{}", path, exception);
		}
	}

	private static Path stagePath(Path target) {
		return target.resolveSibling("." + target.getFileName() + STAGE_SUFFIX);
	}

	private static Path rollbackPath(Path target) {
		return target.resolveSibling("." + target.getFileName() + ROLLBACK_SUFFIX);
	}

	private static Path absentPath(Path target) {
		return target.resolveSibling("." + target.getFileName() + ABSENT_SUFFIX);
	}

	private static String checksum(Path path) throws IOException {
		CRC32 checksum = new CRC32();
		try (var input = new CheckedInputStream(Files.newInputStream(path), checksum)) {
			input.transferTo(OutputStream.nullOutputStream());
		}
		return Long.toHexString(checksum.getValue());
	}

	private record RollbackState(Path path, boolean wasAbsent) {
		String signature() throws IOException {
			return wasAbsent ? "absent" : checksum(path);
		}
	}

	@FunctionalInterface
	interface ReplacementObserver {
		ReplacementObserver NONE = (index, target) -> { };

		void beforeReplace(int index, Path target) throws IOException;
	}
}
