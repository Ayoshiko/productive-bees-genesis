package com.ayoshiko.productivebeesgenesis.network;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerProtocol;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerServer;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2IntegrationLoader;
import com.ayoshiko.productivebeesgenesis.network.ForgeNetwork;
import com.ayoshiko.productivebeesgenesis.network.ForgePayloadContext;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
	 * 模组网络数据包注册与服务端处理入口（Task 12）
	 * <p>
	 * 职责：
	 * <ol>
	 *   <li>注册所有 play 阶段数据包（Client→Server 与 Server→Client）</li>
	 *   <li>频率限制：每玩家 3 秒冷却，防止恶意高频发包</li>
	 *   <li>万象创世过滤配置同步包的服务端处理：权限校验 → 数据校验 → 写入配置 → 持久化 → 失效缓存</li>
	 * </ol>
	 * 原理：NeoForge 的 SERVER 配置在客户端是只读同步副本，客户端修改不会回传服务端。
	 * 通过自定义数据包将修改请求发送到服务端，服务端写入后由 NeoForge 原生 ConfigSync
	 * 自动同步到所有客户端。单机模式下集成服务器同样走此流程（内存连接，无额外网络开销）。
	 * <p>
	 * 处理逻辑拆分：蜂箱相关 handler 委托给 {@link ApiaryPayloadHandlers}，
	 * AE2 相关 handler 委托给 {@link Ae2PayloadHandlers}，
	 * 本类仅保留配置同步包的专属处理逻辑（含频率限制状态）。
	 * <p>
	 * 注：NeoForge 1.21.1 的 {@code @EventBusSubscriber} 会根据事件类型自动判定总线，
	 * {@code RegisterPayloadHandlersEvent} 实现 {@code IModBusEvent}，自动挂载到模组事件总线。
	 * 显式声明 {@code bus} 参数在 1.21.1 已被标记为过时（自动判定机制取代），保持不声明以避免警告。
	 */
@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID)
public final class ModPayloads {

	/** 修改服务端配置所需权限等级（与原版配置界面一致：OP 2 级） */
	private static final int REQUIRED_PERMISSION_LEVEL = 2;

	/** 频率限制：玩家 UUID → 上次接受配置同步包的时间戳（毫秒） */
	private static final ConcurrentHashMap<UUID, AtomicLong> FILTER_SYNC_LAST_ACCEPT = new ConcurrentHashMap<>();

	/** 配置同步包冷却时间：3 秒（3000ms），防止恶意客户端高频发包导致磁盘 I/O 风暴 */
	private static final long FILTER_SYNC_COOLDOWN_MS = 3000L;

	/** 惰性清理触发阈值：每处理 64 个包清理一次过期条目 */
	private static final int LAZY_CLEANUP_THRESHOLD = 64;

	/** 条目过期时间：5 分钟（300000ms）未活动则视为可清理 */
	private static final long ENTRY_EXPIRATION_MS = 5 * 60 * 1000L;

	/** 包处理计数器，用于触发惰性清理 */
	private static final AtomicInteger packetCounter = new AtomicInteger(0);

	private ModPayloads() {
	}

	/**
	 * 注册数据包 — 由 {@code @EventBusSubscriber} 自动挂载到模组事件总线
	 * <p>
	 * handler 方法引用指向各专门处理类：
	 * <ul>
	 *   <li>蜂箱类（选中 / 蜂笼 / 排序 / PB 升级）→ {@link ApiaryPayloadHandlers}</li>
	 *   <li>AE2 类（输出 / 输入 / 过滤 / 同步）→ {@link Ae2PayloadHandlers}</li>
	 *   <li>万象创世配置同步 → 本类 {@link #handleFilterConfigSync}</li>
	 * </ul>
	 */
	public static void register() {



		// 万象创世过滤配置同步包 — 由客户端配置界面发送

		ForgeNetwork.register(FilterConfigSyncPayload.class, FilterConfigSyncPayload::encode, FilterConfigSyncPayload::decode, ModPayloads::handleFilterConfigSync, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 工厂版蜂箱排序切换包 — 由 GuiApiarySortingTab 发送

		ForgeNetwork.register(ApiaryToggleSortingPayload.class, ApiaryToggleSortingPayload::encode, ApiaryToggleSortingPayload::decode, ApiaryPayloadHandlers::handleApiaryToggleSorting, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// PB升级物品提取包 — 由 GuiPbUpgradeWindow 卸载按钮发送

		ForgeNetwork.register(PbUpgradeExtractPayload.class, PbUpgradeExtractPayload::encode, PbUpgradeExtractPayload::decode, ApiaryPayloadHandlers::handlePbUpgradeExtract, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// Bug 9：蜜蜂槽位选择包 — 由 GuiMekApiary 点击蜜蜂槽发送

		ForgeNetwork.register(ApiarySelectBeePayload.class, ApiarySelectBeePayload::encode, ApiarySelectBeePayload::decode, ApiaryPayloadHandlers::handleApiarySelectBee, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 桶式蜂笼操作包 — 由 GuiMekApiary 右键点击蜜蜂槽发送

		ForgeNetwork.register(ApiaryCageOperationPayload.class, ApiaryCageOperationPayload::encode, ApiaryCageOperationPayload::decode, ApiaryPayloadHandlers::handleApiaryCageOperation, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 蜂箱内基因小食喂食包 — 由 GuiMekApiary 右键点击蜜蜂槽发送

		ForgeNetwork.register(ApiaryFeedBeePayload.class, ApiaryFeedBeePayload::encode, ApiaryFeedBeePayload::decode, ApiaryPayloadHandlers::handleApiaryFeedBee, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		ForgeNetwork.register(ToggleApiaryDirectEjectPayload.class, ToggleApiaryDirectEjectPayload::encode, ToggleApiaryDirectEjectPayload::decode, ApiaryPayloadHandlers::handleToggleApiaryDirectEject, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 喂食槽转化开关包 — 由 GuiFeederWindow 的转化开关按钮发送（与 AE2 无关，无条件注册）

		ForgeNetwork.register(ToggleApiaryFeederConversionPayload.class, ToggleApiaryFeederConversionPayload::encode, ToggleApiaryFeederConversionPayload::decode, ApiaryPayloadHandlers::handleToggleApiaryFeederConversion, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		ForgeNetwork.register(ToggleApiaryGeneTreatRestockPayload.class, ToggleApiaryGeneTreatRestockPayload::encode, ToggleApiaryGeneTreatRestockPayload::decode, ApiaryPayloadHandlers::handleToggleApiaryGeneTreatRestock, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 喂食槽逐格禁用包 — 由 GuiFeederWindow 在禁用编辑模式（或 Alt+左键）点击格子发送

		ForgeNetwork.register(ToggleFeederSlotDisabledPayload.class, ToggleFeederSlotDisabledPayload::encode, ToggleFeederSlotDisabledPayload::decode, ApiaryPayloadHandlers::handleToggleFeederSlotDisabled, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 喂食槽批量禁用/恢复包 — 由 Shift + 点击「禁」按钮发送

		ForgeNetwork.register(SetAllFeederSlotsDisabledPayload.class, SetAllFeederSlotsDisabledPayload::encode, SetAllFeederSlotsDisabledPayload::decode, ApiaryPayloadHandlers::handleSetAllFeederSlotsDisabled, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// Smelting compatibility is a core centrifuge feature and remains available without AE2.

		ForgeNetwork.register(ToggleSmeltingCompatPayload.class, ToggleSmeltingCompatPayload::encode, ToggleSmeltingCompatPayload::decode, SmeltingCompatPayloadHandler::handle, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 产物直通 per-tile 开关（蜂箱/离心机共用）：写相邻容器能力，与 AE2 无关，无条件注册

		ForgeNetwork.register(ToggleDirectContainerOutputPayload.class, ToggleDirectContainerOutputPayload::encode, ToggleDirectContainerOutputPayload::decode, DirectContainerOutputPayloadHandler::handle, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 核心返还包不依赖 AE2：在线时延迟进入 AE2 服务，离线时走 Mekanism 物品输出面。

		ForgeNetwork.register(ReturnCentrifugeInputPayload.class, ReturnCentrifugeInputPayload::encode, ReturnCentrifugeInputPayload::decode, CentrifugeInputReturnPayloadHandler::handle, net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// Keep the same Forge discriminators with or without AE2. Only the handlers depend on its API.

		// per-tile AE2 输出切换包 — 由 AeOutputButton 点击发送

		ForgeNetwork.register(CycleAeOutputPayload.class, CycleAeOutputPayload::encode, CycleAeOutputPayload::decode, optionalAe2(() -> Ae2PayloadHandlers::handleCycleAeOutput), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// per-tile AE2 输入拉取开关包 — 由 AeInputButton 点击发送

		ForgeNetwork.register(ToggleAeInputPayload.class, ToggleAeInputPayload::encode, ToggleAeInputPayload::decode, optionalAe2(() -> Ae2PayloadHandlers::handleToggleAeInput), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// per-tile AE2 输入 NBT 忽略开关包 — 由 AeInputNbtIgnoreButton 点击发送

		ForgeNetwork.register(ToggleAeInputNbtIgnorePayload.class, ToggleAeInputNbtIgnorePayload::encode, ToggleAeInputNbtIgnorePayload::decode, optionalAe2(() -> Ae2PayloadHandlers::handleToggleAeInputNbtIgnore), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// per-tile AE2 输入过滤模式循环切换包 — 由 AeInputFilterModeButton 点击发送

		ForgeNetwork.register(CycleAeInputFilterModePayload.class, CycleAeInputFilterModePayload::encode, CycleAeInputFilterModePayload::decode, optionalAe2(() -> Ae2PayloadHandlers::handleCycleAeInputFilterMode), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// V13: per-tile AE2 输入精确模式切换包 — 区分蜜脾/蜜脾块

		ForgeNetwork.register(ToggleAeInputPreciseModePayload.class, ToggleAeInputPreciseModePayload::encode, ToggleAeInputPreciseModePayload::decode, optionalAe2(() -> Ae2FilterPayloadHandlers::handleToggleAeInputPreciseMode), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// per-tile AE2 输入过滤条目增删包 — 由过滤列表 GUI 发送

		ForgeNetwork.register(SetAeInputFilterEntryPayload.class, SetAeInputFilterEntryPayload::encode, SetAeInputFilterEntryPayload::decode, optionalAe2(() -> Ae2FilterPayloadHandlers::handleSetAeInputFilterEntry), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		ForgeNetwork.register(SetAeInputFilterAmountPayload.class, SetAeInputFilterAmountPayload::encode, SetAeInputFilterAmountPayload::decode, optionalAe2(() -> Ae2FilterPayloadHandlers::handleSetAeInputFilterAmount), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		ForgeNetwork.register(SetAllAeInputFilterAmountPayload.class, SetAllAeInputFilterAmountPayload::encode, SetAllAeInputFilterAmountPayload::decode, optionalAe2(() -> Ae2FilterPayloadHandlers::handleSetAllAeInputFilterAmount), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		ForgeNetwork.register(ToggleAllAeInputFilterUnlimitedPayload.class, ToggleAllAeInputFilterUnlimitedPayload::encode, ToggleAllAeInputFilterUnlimitedPayload::decode, optionalAe2(() -> Ae2FilterPayloadHandlers::handleToggleAllAeInputFilterUnlimited), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		ForgeNetwork.register(ToggleAllAeInputFilterNetworkStockPayload.class, ToggleAllAeInputFilterNetworkStockPayload::encode, ToggleAllAeInputFilterNetworkStockPayload::decode, optionalAe2(() -> Ae2FilterPayloadHandlers::handleToggleAllAeInputFilterNetworkStock), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// AE2LT-style virtual output slot interaction (take out / put back)

		ForgeNetwork.register(AeInputOutputSlotPayload.class, AeInputOutputSlotPayload::encode, AeInputOutputSlotPayload::decode, optionalAe2(() -> Ae2PayloadHandlers::handleAeInputOutputSlot), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// per-tile AE2 输入配置窗口打开请求包 — 由 AeInputButton 点击发送

		// 服务端不直接打开 Screen（NeoForge 限制），而是推送最新过滤器状态到客户端，

		// 客户端按钮点击时已立即打开 GuiAeInputConfig，此包仅用于状态同步

		ForgeNetwork.register(OpenAeInputConfigPayload.class, OpenAeInputConfigPayload::encode, OpenAeInputConfigPayload::decode, optionalAe2(() -> Ae2FilterPayloadHandlers::handleOpenAeInputConfig), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		// 服务端 → 客户端：同步完整过滤器条目列表（tracker 无法同步集合数据）

		ForgeNetwork.register(SyncAeInputFilterEntriesPayload.class, SyncAeInputFilterEntriesPayload::encode, SyncAeInputFilterEntriesPayload::decode, optionalAe2(() -> Ae2FilterPayloadHandlers::handleSyncAeInputFilterEntries), net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);

		// smelt 输入标签过滤表达式：保存请求（C→S）与归一化结果回传（S→C）

		ForgeNetwork.register(SetAeInputTagFilterPayload.class, SetAeInputTagFilterPayload::encode, SetAeInputTagFilterPayload::decode, optionalAe2(() -> Ae2TagFilterPayloadHandlers::handleSetAeInputTagFilter), net.minecraftforge.network.NetworkDirection.PLAY_TO_SERVER);

		ForgeNetwork.register(SyncAeInputTagFilterPayload.class, SyncAeInputTagFilterPayload::encode, SyncAeInputTagFilterPayload::decode, optionalAe2(() -> Ae2TagFilterPayloadHandlers::handleSyncAeInputTagFilter), net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);

		// 服务端 → 客户端：开发者模式状态同步包（玩家登录时推送 + 命令切换时广播）

		ForgeNetwork.register(DevModeStateSyncPacket.class, DevModeStateSyncPacket::encode, DevModeStateSyncPacket::decode, DevModeStateSyncPacket::handleClient, net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);

        com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerProtocol.register();
        var resourcePackets = new com.ayoshiko.productivebeesgenesis.port.RegisterPayloadHandlersEvent();
        com.ayoshiko.productivebeesgenesis.resource.ResourceMenuSync.register(resourcePackets);
        com.ayoshiko.productivebeesgenesis.resource.ResourceSideConfigSync.register(resourcePackets);
        com.ayoshiko.productivebeesgenesis.resource.ResourceCatalogSync.register(resourcePackets);
        ForgeNetwork.register(FilterConfigResultPayload.class, FilterConfigResultPayload::encode, FilterConfigResultPayload::decode, (payload, context) -> FilterConfigResultPayload.receiver.accept(payload), net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);
		ForgeNetwork.register(Ae2FilterSyncPart.class, Ae2FilterSyncPart::encode, Ae2FilterSyncPart::decode,
				optionalAe2(() -> Ae2FilterPayloadHandlers::handleFilterSyncPart), net.minecraftforge.network.NetworkDirection.PLAY_TO_CLIENT);
	}

	private static <T> BiConsumer<T, ForgePayloadContext> optionalAe2(Supplier<BiConsumer<T, ForgePayloadContext>> handler) {
		if (Ae2IntegrationLoader.isAe2Loaded()) {
			return handler.get();
		}
		return (payload, context) -> {};
	}

	/**
	 * 服务端处理：万象创世过滤配置同步
	 * <p>
	 * 默认在主线程执行（{@link PayloadRegistrar} 默认 {@code HandlerThread.MAIN}），
	 * 保证配置写入与 {@code ModConfigEvent} 事件回调的线程一致性。
	 * <p>
	 * 处理流程：
	 * <ol>
	 *   <li>权限校验 — 非 OP 玩家拒绝，发送聊天提示</li>
	 *   <li>配置加载状态校验 — SERVER_SPEC 未加载时拒绝</li>
	 *   <li>过滤模式校验 — 枚举名称必须可解析</li>
	 *   <li>蜜蜂类型列表校验 — 逐条 ResourceLocation 格式校验 + 去重</li>
	 *   <li>写入配置 + spec.save() 持久化</li>
	 *   <li>失效过滤缓存 — 让下次 tick 重建反映最新配置</li>
	 * </ol>
	 * NeoForge 原生 ConfigSync 会在 spec.save() 后自动将变更同步到所有客户端。
	 */
	private static void handleFilterConfigSync(FilterConfigSyncPayload payload, ForgePayloadContext context) {
		// 仅服务端处理（playToServer 保证方向，防御性 instanceof 检查）
		if (!(context.player() instanceof ServerPlayer serverPlayer)) {
			return;
		}
		if (!payload.save()) {
			if (payload.page() >= 0) {
				if (!PayloadRateLimiter.tryAccept(serverPlayer, "filter_config_catalog", 150)) {
					filterReply(serverPlayer, payload, false, "designer.filter_rate");
					return;
				}
				try {
					JsonObject page = com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerFilterCatalog.page(
							serverPlayer.server, payload.page(), payload.generation());
					ForgeNetwork.sendToPlayer(serverPlayer, new FilterConfigResultPayload(payload.request(), true, "designer.filter_catalog", page.toString()));
				} catch (RuntimeException failure) {
					filterReply(serverPlayer, payload, false, BeeDesignerServer.safeMessage(failure));
				}
				return;
			}
			if (!PayloadRateLimiter.tryAccept(serverPlayer, "filter_config_read", 500)) {
				filterReply(serverPlayer, payload, false, "designer.filter_rate");
				return;
			}
			filterReply(serverPlayer, payload, true, "designer.filter_loaded");
			return;
		}

		// 0. 频率限制：每玩家 3 秒冷却，防止恶意客户端高频发包
		// 采用 ConcurrentHashMap + AtomicLong + CAS 模式，采用与其它热路径缓存一致的并发安全思路
		UUID playerId = serverPlayer.getUUID();
		long now = System.currentTimeMillis();
		// 惰性清理：每处理 64 个包清理一次过期条目，防止离线玩家条目累积导致内存泄漏
		// 三层防护：1) PlayerLoggedOutEvent 主动清理 2) ServerStoppedEvent 全量清理 3) 惰性清理兜底
		if (packetCounter.incrementAndGet() % LAZY_CLEANUP_THRESHOLD == 0) {
			cleanupExpiredEntries(now);
		}
		AtomicLong lastAccept = FILTER_SYNC_LAST_ACCEPT.computeIfAbsent(playerId, k -> new AtomicLong(0));
		long last = lastAccept.get();
		if (now - last < FILTER_SYNC_COOLDOWN_MS) {
			filterReply(serverPlayer, payload, false, "designer.filter_rate");
			long remainingSeconds = (FILTER_SYNC_COOLDOWN_MS - (now - last) + 999) / 1000;
			serverPlayer.sendSystemMessage(Component.translatable(
					"productivebeesgenesis.config.sync.rate_limited", remainingSeconds));
			return;
		}
		// CAS 推进时间戳，防止并发包穿透冷却窗口
		if (!lastAccept.compareAndSet(last, now)) {
			filterReply(serverPlayer, payload, false, "designer.filter_rate");
			// CAS 失败说明已被其他线程更新，本包拒绝（保守策略，让客户端稍后重试）
			return;
		}

		// 1. 权限校验
		if (!serverPlayer.hasPermissions(REQUIRED_PERMISSION_LEVEL)
				&& (serverPlayer.server.isDedicatedServer() || !serverPlayer.server.isSingleplayerOwner(serverPlayer.getGameProfile()))) {
			filterReply(serverPlayer, payload, false, "designer.error.permission");
			serverPlayer.sendSystemMessage(Component.translatable(
					"productivebeesgenesis.config.sync.permission_denied"));
			LogThrottle.warn("filter_sync_permission", "玩家 {} 尝试修改服务端过滤配置但权限不足",
					serverPlayer.getName().getString());
			return;
		}

		// 2. 配置加载状态校验（防御性，理论上 join 后已加载）
		if (!ModConfig.areServerSpecsLoaded()) {
			filterReply(serverPlayer, payload, false, "designer.filter_unavailable");
			serverPlayer.sendSystemMessage(Component.translatable(
					"productivebeesgenesis.config.sync.not_loaded"));
			// 热路径日志：多玩家场景下可累积刷屏（10 玩家 × 3 次/秒 = 30 条/秒），使用 LogThrottle 全局节流
			LogThrottle.warn("filter_sync_spec_not_loaded", "收到过滤配置同步包但 SERVER_SPEC 未加载");
			return;
		}

		// 2.5 防御性输入长度校验：StreamCodec 已限制字符串与列表上限，此处冗余校验防止协议层变更后绕过
		if (!filterSnapshot().get("baseline").getAsString().equals(payload.baseline())) {
			filterReply(serverPlayer, payload, false, "designer.filter_conflict");
			return;
		}
		String filterModeName = payload.filterModeName();
		if (filterModeName == null
				|| filterModeName.length() > NetworkSecurityConstants.MAX_FILTER_MODE_NAME_LENGTH) {
			filterReply(serverPlayer, payload, false, "designer.filter_invalid");
			LogThrottle.warn("filter_sync_mode_too_long", "收到过长的过滤模式名称：长度 {}",
					filterModeName == null ? "null" : filterModeName.length());
			return;
		}
		List<String> rawBeeTypes = payload.beeTypes();
		if (rawBeeTypes != null && rawBeeTypes.size() > NetworkSecurityConstants.MAX_BEE_TYPES_LIST_SIZE) {
			filterReply(serverPlayer, payload, false, "designer.filter_invalid");
			LogThrottle.warn("filter_sync_list_too_long", "收到过长的蜜蜂类型列表：大小 {}", rawBeeTypes.size());
			return;
		}

		// 3. 过滤模式校验
		ModConfig.FilterMode filterMode;
		try {
			filterMode = ModConfig.FilterMode.valueOf(filterModeName);
		} catch (IllegalArgumentException e) {
			filterReply(serverPlayer, payload, false, "designer.filter_invalid");
			serverPlayer.sendSystemMessage(Component.translatable(
					"productivebeesgenesis.config.sync.invalid_mode", filterModeName));
			LogThrottle.warn("filter_sync_invalid_mode", "收到无效的过滤模式: {}", filterModeName);
			return;
		}

		// 4. 蜜蜂类型列表校验（格式 + 去重）
		List<String> validated = validateAndDeduplicate(payload.beeTypes(), serverPlayer);
		if (validated == null) {
			filterReply(serverPlayer, payload, false, "designer.filter_invalid");
			// 校验失败已通过 sendSystemMessage 通知玩家
			return;
		}

		// 5. 写入配置并持久化
		try {
			JsonObject expected = filterSnapshot(filterMode.name(), validated);
			BeeDesignerProtocol.checkSize(expected.toString());
			BeeDesignerServer.saveFilterConfig(serverPlayer.server, filterMode, validated, message -> {
				if (serverPlayer.server.getPlayerList().getPlayer(serverPlayer.getUUID()) != serverPlayer) {
					return;
				}
				boolean success = message.equals("designer.filter_saved");
				if (success && !expected.equals(filterSnapshot())) {
					filterReply(serverPlayer, payload, false, "designer.filter_conflict");
				} else {
					filterReply(serverPlayer, payload, success, message);
				}
			});
		} catch (Exception e) {
			filterReply(serverPlayer, payload, false, BeeDesignerServer.safeMessage(e));
			// 异常路径日志使用 LogThrottle.error 节流；
			// SLF4J 会将最后一个 Throwable 参数识别为堆栈打印对象，保留完整堆栈输出
			LogThrottle.error("filter_sync_exception", "处理过滤配置同步包时发生异常", e);
			serverPlayer.sendSystemMessage(Component.translatable(
					"productivebeesgenesis.config.sync.error"));
		}
	}

	private static JsonObject filterSnapshot() {
		if (!ModConfig.areServerSpecsLoaded()) {
			return new JsonObject();
		}
		return filterSnapshot(ModConfig.SERVER.myriadCreationsFilterMode.get().name(), ModConfig.SERVER.myriadCreationsFilteredBeeTypes.get());
	}

	private static JsonObject filterSnapshot(String mode, List<? extends String> values) {
		var data = new JsonObject();
		data.addProperty("mode", mode);
		var types = new JsonArray();
		values.forEach(types::add);
		data.add("types", types);
		data.addProperty("baseline", BeeDesignerDocument.fingerprint(data));
		return data;
	}

	private static void filterReply(ServerPlayer player, FilterConfigSyncPayload request, boolean success, String message) {
		String snapshot = "";
		if (!ModConfig.areServerSpecsLoaded()) {
			success = false;
			message = "designer.filter_unavailable";
		} else if (success || message.equals("designer.filter_conflict")) {
			try {
				var current = filterSnapshot();
				if (current.getAsJsonArray("types").size() > 512) {
					throw new IllegalArgumentException("designer.filter_limit");
				}
				snapshot = current.toString();
				BeeDesignerProtocol.checkSize(snapshot);
			} catch (IllegalArgumentException tooLarge) {
				snapshot = "";
				success = false;
				message = "designer.filter_config_large";
			}
		}
		ForgeNetwork.sendToPlayer(player,
				new FilterConfigResultPayload(request.request(), success, message, snapshot));
	}

	/**
	 * 校验蜜蜂类型列表并去重
	 *
	 * @param beeTypes     待校验列表
	 * @param serverPlayer 用于发送错误提示的玩家
	 * @return 校验通过的去重列表；校验失败返回 null（已发送错误提示）
	 */
	private static List<String> validateAndDeduplicate(List<String> beeTypes, ServerPlayer serverPlayer) {
		// 使用 LinkedHashSet 去重：O(1) 查询替代 ArrayList.contains() 的 O(N)，整体从 O(N²) 降为 O(N)
		// 同时保持插入顺序（与原 ArrayList 行为一致），最后转为 ArrayList 返回保持可变性
		LinkedHashSet<String> validated = new LinkedHashSet<>(beeTypes.size());
		for (String raw : beeTypes) {
			if (raw == null || raw.isBlank()) {
				continue;
			}
			String trimmed = raw.trim();
			// 防御性长度校验：StreamCodec 已限制单条 256 字符，此处冗余校验防止协议层变更后绕过
			if (trimmed.length() > NetworkSecurityConstants.MAX_BEE_TYPE_KEY_LENGTH) {
				serverPlayer.sendSystemMessage(Component.translatable(
						"productivebeesgenesis.config.sync.invalid_type", trimmed));
				LogThrottle.warn("filter_sync_bee_too_long", "收到过长的蜜蜂类型：长度 {}", trimmed.length());
				return null;
			}
			if (!ModConfig.isValidBeeTypeEntry(trimmed)) {
				serverPlayer.sendSystemMessage(Component.translatable(
						"productivebeesgenesis.config.sync.invalid_type", trimmed));
				LogThrottle.warn("filter_sync_invalid_bee", "收到无效的蜜蜂类型: {}", trimmed);
				return null;
			}
			validated.add(trimmed);
		}
		return new ArrayList<>(validated);
	}

	/**
	 * 清理过期的频率限制条目
	 * <p>
	 * 采用惰性清理策略：每处理 {@link #LAZY_CLEANUP_THRESHOLD} 个包触发一次，
	 * 移除超过 {@link #ENTRY_EXPIRATION_MS} 未活动的条目。
	 * <p>
	 * 此策略不依赖玩家退出事件 API，避免 NeoForge 版本间事件包路径差异导致的编译问题。
	 * ConcurrentHashMap.entrySet().removeIf 是线程安全的迭代器移除操作。
	 *
	 * @param now 当前时间戳（毫秒）
	 */
	private static void cleanupExpiredEntries(long now) {
		FILTER_SYNC_LAST_ACCEPT.entrySet().removeIf(entry ->
				now - entry.getValue().get() > ENTRY_EXPIRATION_MS);
	}

	/**
	 * 清理指定玩家的过滤同步频率限制记录（玩家下线时调用）
	 * <br/>
	 * 与 {@link PayloadRateLimiter#clear} 配合，统一在玩家退出时释放频次限制状态。
	 * 即使玩家很快重新上线，旧记录也无意义（冷却窗口已重置），主动清理可减少长期运行服务器的内存占用。
	 *
	 * @param uuid 玩家 UUID
	 */
	public static void clearFilterSyncRateLimit(UUID uuid) {
		FILTER_SYNC_LAST_ACCEPT.remove(uuid);
	}

	/** 服务器停止时释放全部配置同步限频记录，并复位惰性清理计数。 */
	public static void clearFilterSyncRateLimits() {
		FILTER_SYNC_LAST_ACCEPT.clear();
		packetCounter.set(0);
	}
}
