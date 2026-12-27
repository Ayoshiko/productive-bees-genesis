package com.ayoshiko.productivebeesgenesis.config;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.logistics.ExternalLogisticsSettings;
import com.ayoshiko.productivebeesgenesis.mek.DevModeManager;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeFactoryHelper;
import com.ayoshiko.productivebeesgenesis.util.BeeConfigApplier;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import mekanism.common.CommonWorldTickHandler;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.config.ModConfig.Type;

import java.util.concurrent.Executor;

/** 世界或远端连接持有配置代际；配置回调不写入共享蜜蜂 NBT 或运行缓存。 */
public final class ServerConfigRuntime {
	private static final Object LOCK = new Object();
	private static volatile Session current;

	private ServerConfigRuntime() {
	}

	public static void beginServer(MinecraftServer server) {
		Session session = new Session(server, server::execute, true);
		synchronized (LOCK) {
			current = session;
			resetPublished();
		}
	}

	/** 同一连接重新进入配置阶段不解冻容量；集成服务器使用自己的权威会话。 */
	public static boolean beginConnection(Connection connection, Executor executor) {
		if (connection.isMemoryConnection()) {
			return false;
		}
		Session session = new Session(connection, executor, false);
		synchronized (LOCK) {
			if (current != null && current.owner == connection) {
				return false;
			}
			current = session;
			resetPublished();
		}
		if (ModConfig.areServerSpecsLoaded()) {
			refreshSessionSnapshot(session, null, false, false);
		}
		return true;
	}

	/** 正常 FML 加载及启动监听器全部成功返回后，才发布首份配置。 */
	public static void finishServerStart(MinecraftServer server) {
		Session session;
		synchronized (LOCK) {
			session = current;
			if (session == null || session.owner != server) {
				return;
			}
		}
		// 三份文件全部绑定且 Forge 启动监听器已返回，才能冻结本世界的容量。
		if (!ModConfig.areServerSpecsLoaded()) {
			throw new IllegalStateException("Forge 未完成 Genesis 服务端配置加载");
		}
		refreshSessionSnapshot(session, null, false, false);
		synchronized (LOCK) {
			if (current != session) return;
			session.ready = true;
			if (session.pending == null || session.scheduled) {
				return;
			}
			session.scheduled = true;
		}
		session.executor.execute(() -> publish(session));
	}

	public static void endServer(MinecraftServer server) {
		end(server);
	}

	public static boolean endConnection(Connection connection) {
		return connection != null && end(connection);
	}

	private static boolean end(Object owner) {
		synchronized (LOCK) {
			if (current == null || current.owner != owner) {
				return false;
			}
			current = null;
			resetPublished();
			return true;
		}
	}

	private static void resetPublished() {
		BalanceConfig.reset();
		FactoryTierConfigService.resetToDefaults();
		MyriadCreationsEventHandler.publishEnabled(true);
		MekCentrifugeFactoryHelper.publishSmeltingCompatConfig(true);
		ExternalLogisticsSettings.invalidate();
		DevModeManager.reset();
	}

	public static void onConfig(net.minecraftforge.fml.config.ModConfig config, boolean reloading) {
		if (config == null || !ProductiveBeesGenesis.MOD_ID.equals(config.getModId())
				|| config.getType() != Type.SERVER || !ModConfig.isServerSpec(config.getSpec())) {
			return;
		}
		onServerConfigData(config.getConfigData(), reloading);
	}

	/** Forge 的远端同步触发 Reloading，卸载后载入的内存默认值则触发 Loading。 */
	static void onServerConfigData(CommentedConfig data, boolean reloading) {
		Session session = current;
		if (data == null || session == null || session.server != (data instanceof CommentedFileConfig)
				|| (!session.server && !reloading)) {
			return;
		}
		BalanceConfig.Update previous;
		synchronized (LOCK) {
			if (current != session || !session.ready) {
				return;
			}
			previous = session.prepared;
		}
		// 远端 CUSTOM 已由服务端解析，不能再用本地看到的上一个预设覆盖它。
		refreshSessionSnapshot(session, previous, session.server && reloading, false);
	}

	/**
	 * 在单人世界中应用配置界面刚保存的服务端配置。
	 * 配置界面直接调用 {@code ForgeConfigSpec.save()}，不会经过 ModConfigEvent，
	 * 所以必须显式重新准备快照并交给世界主线程发布。
	 *
	 * <pre>{@code
	 * ServerConfigRuntime.refreshSavedConfig(minecraft.getSingleplayerServer());
	 * }</pre>
	 *
	 * @param server 当前单人世界的服务端；不匹配活动会话或配置未加载时不执行
	 */
	public static void refreshSavedConfig(MinecraftServer server) {
		if (server == null) {
			return;
		}
		server.execute(() -> refreshSavedConfigOnServer(server));
	}

	private static void refreshSavedConfigOnServer(MinecraftServer server) {
		Session session;
		BalanceConfig.Update previous;
		synchronized (LOCK) {
			session = current;
			if (session == null || session.owner != server || !session.server
					|| !ModConfig.areServerSpecsLoaded()) {
				return;
			}
			previous = session.prepared;
		}
		refreshSessionSnapshot(session, previous, true, true);
	}

	private static void refreshSessionSnapshot(
			Session session, BalanceConfig.Update previous, boolean inheritNamedPreset,
			boolean refreshCapacity) {
		long revision;
		synchronized (LOCK) {
			if (current != session || !ModConfig.areServerSpecsLoaded()) {
				return;
			}
			revision = ++session.revision;
		}

		// 配置回调可能持有 FML 锁，在会话锁之外读取和校正整份快照。
		boolean changed = session.server && ModConfig.validateAndFixCrossFields();
		BalanceConfig.Update balance = BalanceConfig.prepare(previous, inheritNamedPreset, session.server);
		changed |= balance.changed();
		FactoryTierConfigSnapshot capacity = FactoryTierConfigSnapshot.from(ModConfig.SERVER);
		BeeConfigApplier.Snapshot bees = BeeConfigApplier.captureOverrides();
		boolean enabled = ModConfig.SERVER.myriadCreationsEnabled.get();
		boolean smelting = ModConfig.SERVER.mekCentrifugeSmeltingCompatEnabled.get();
		boolean enqueue;
		synchronized (LOCK) {
			if (current != session || revision != session.revision) {
				return;
			}
			session.prepared = balance;
			if (session.capacity == null || refreshCapacity) {
				session.capacity = capacity;
			}
			session.pending = new Snapshot(balance, session.capacity, bees, enabled, smelting);
			enqueue = session.ready && !session.scheduled;
			session.scheduled |= enqueue;
		}
		if (enqueue) {
			session.executor.execute(() -> publish(session));
		}
		if (changed && session.server && current == session) {
			ModConfig.saveServerSpecs();
		}
	}

	private static void publish(Session session) {
		synchronized (LOCK) {
			if (current != session) {
				return;
			}
			Snapshot snapshot = session.pending;
			session.pending = null;
			session.scheduled = false;
			BalanceConfig.publish(snapshot.balance());
			FactoryTierConfigService.publish(snapshot.capacity());
			MyriadCreationsEventHandler.publishEnabled(snapshot.enabled());
			MekCentrifugeFactoryHelper.publishSmeltingCompatConfig(snapshot.smelting());
			snapshot.bees().apply();
			MyriadCreationsEventHandler.invalidateFilterCache();
			ExternalLogisticsSettings.invalidate();
			if (session.server) {
				CommonWorldTickHandler.flushTagAndRecipeCaches = true;
			}
			session.published = snapshot;
		}
	}

	/** 数据包重新载入只复用本会话已经发布的封闭配置。 */
	public static void reapplyBeeOverrides() {
		Session session;
		Snapshot snapshot;
		synchronized (LOCK) {
			session = current;
			if (session == null || session.published == null) {
				return;
			}
			snapshot = session.published;
		}
		session.executor.execute(() -> {
			synchronized (LOCK) {
				if (current == session && session.published == snapshot) {
					snapshot.bees().apply();
				}
			}
		});
	}

	private record Snapshot(BalanceConfig.Update balance, FactoryTierConfigSnapshot capacity,
			BeeConfigApplier.Snapshot bees, boolean enabled, boolean smelting) {
	}

	private static final class Session {
		private final Object owner;
		private final Executor executor;
		private final boolean server;
		private long revision;
		private boolean scheduled;
		private boolean ready;
		private BalanceConfig.Update prepared;
		private FactoryTierConfigSnapshot capacity;
		private Snapshot pending;
		private Snapshot published;

		private Session(Object owner, Executor executor, boolean server) {
			this.owner = owner;
			this.executor = executor;
			this.server = server;
			this.ready = !server;
		}
	}
}
