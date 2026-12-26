package com.ayoshiko.productivebeesgenesis.mek.ae2;

import appeng.api.stacks.AEItemKey;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
	 * AE2 输入过滤器 — 蜜脾种类的白名单/黑名单数据模型（位置固定 + 精确模式）
	 * <br/>
	 * 提供 per-tile 的蜜蜂类型过滤能力，独立于全局配置，由 {@link Ae2OutputStateHolder} 持有引用。
	 * <p>
	 * <b>V15 变更</b>：
	 * <ul>
	 *   <li>filterEntries 从 {@code List<String>} 改为固定大小 {@code String[]} 数组，
	 *       支持"空槽位"表达，实现真正的"位置固定"语义（参考 AE2 GenericStackInv）</li>
	 *   <li>removeEntryAt 仅清空目标位，不再移位，保证其他条目位置不变</li>
	 *   <li>新增 ensureCapacity / setEntryAtIndex / getCapacity / getNonEmptyEntries / IndexedEntry</li>
	 *   <li>序列化改为带 index 的 CompoundTag 列表，向后兼容旧 StringTag 紧凑格式</li>
	 * </ul>
	 * <p>
	 * <b>线程安全</b>：filterMode/preciseMode/slots 均使用 volatile 发布，
	 * 每次修改都 clone→set→publish（CopyOnWrite 语义），遍历弱一致。
	 * 写方法使用 synchronized 互斥，防止并发 clone→modify→publish 丢失修改。
	 * 设计上保证 AE2 拉取 tick 线程与 GUI 配置线程并发访问安全。
	 *
	 * @since 1.0.0
	 */
public final class Ae2InputFilter {

	/** 过滤模式枚举 */
	public enum FilterMode {
		/** 禁用过滤 */
		DISABLED,
		/** 白名单：仅拉取列表中的种类 */
		WHITELIST,
		/** 黑名单：拉取列表外的种类 */
		BLACKLIST
	}

	/** Default persistent capacity; the client may paginate it with a different column count. */
	private static final int DEFAULT_CAPACITY = 36;

	/** 过滤槽位最大数量（合法索引 0..MAX_FILTER_SLOTS-1，排他上限，防止恶意 index 导致 OOM） */
	static final int MAX_FILTER_SLOTS = 1024;
	static final String DIRECT_ENTRY_PREFIX = "@";
	/** Default per-entry pull request before the amount editor is used. */
	public static final long DEFAULT_DIRECT_AMOUNT = 64L;
	/** Fallback used while the server configuration is still unavailable. */
	public static final long MAX_DIRECT_AMOUNT = 8_192L;
	/** Reserve values are stock floors, so they are not tied to the per-pull rate. */
	public static final long MAX_DIRECT_RESERVE_AMOUNT = Long.MAX_VALUE;

	public static long clampDirectReserveAmount(long amount) {
		return Math.max(0L, Math.min(MAX_DIRECT_RESERVE_AMOUNT, amount));
	}
	/** Sentinel returned by the allocation-free pull-candidate decision path. */
	static final long PULL_DISALLOWED = Ae2FilterPullPolicy.PULL_DISALLOWED;

	/**
	 * Returns the configured per-pull cap. The same value is used by the puller,
	 * amount editor, NBT persistence and network validation so a client cannot
	 * configure an amount that the server will silently clamp differently.
	 */
	public static long getMaxDirectAmount() {
		try {
			if (ModConfig.SERVER != null && ModConfig.SERVER.mekCentrifugeAeInputRatePerTick != null) {
				return Math.max(1L, ModConfig.SERVER.mekCentrifugeAeInputRatePerTick.get());
			}
		} catch (LinkageError | RuntimeException ignored) {
			// Client screens can be constructed before the server config is attached.
		}
		return MAX_DIRECT_AMOUNT;
	}

	/** 默认持久化容量（供 NBT 编解码等内部模块使用） */
	static int getDefaultCapacity() {
		return DEFAULT_CAPACITY;
	}

	/** 最大槽位数（供 NBT 编解码等内部模块使用） */
	static int getMaxFilterSlots() {
		return MAX_FILTER_SLOTS;
	}

	/** 过滤模式（默认 DISABLED） */
	private volatile FilterMode filterMode = FilterMode.DISABLED;

	/**
	 * 精确模式 — true 时区分蜜脾和蜜脾块
	 * <br/>
	 * false（默认）：同种 beeType 的蜜脾和蜜脾块一起拉取（向后兼容）
	 * true：仅拉取精确匹配的物品类型（蜜脾标记不会拉取蜜脾块，反之亦然）
	 */
	private volatile boolean preciseMode = false;

	/**
	 * 过滤条目固定大小数组（位置固定模式）
	 * <br/>
	 * 使用 volatile 发布，每次修改都 clone→set→publish（CopyOnWrite 语义）。
	 * null 表示空槽位，非 null 字符串为条目。
	 * <p>
	 * 模糊条目格式为 {@code beeType} 或 {@code beeType#block}（后缀 #block 表示蜜脾块）：
	 * 后缀始终写入，只有精确模式才参与匹配判定，非精确模式下仅用于界面还原图标。
	 * 精确条目则以 {@code @} 前缀 + AE 物品指纹存储。
	 */
	private volatile String[] slots = new String[DEFAULT_CAPACITY];
	/**
	 * 直连条目解析缓存（fingerprint → AEItemKey）— 懒创建
	 * <br/>
	 * <b>禁止字段初始化器创建</b>：{@code new AEItemKey[...]} 是构造器 &lt;init&gt; 的一部分，
	 * anewarray 指令会立即解析组件类 AEItemKey — AE2 未安装时 new 本类即 NoClassDefFoundError
	 * （Issue #8：GUI tracker 的 getFilterMode 同步在无 AE2 环境触发构造）。
	 * 改为 null 起始 + {@link #ensureKeys()} 首次写入时创建；读取路径容忍 null。
	 */
	private volatile AEItemKey[] resolvedDirectKeys;
	private volatile long[] directAmounts = new long[DEFAULT_CAPACITY];
	/** Minimum AE2 network stock to keep for each exact entry in network-stock mode. */
	private volatile long[] directReserveAmounts = new long[DEFAULT_CAPACITY];
	/** Client-side network stock snapshot; this is never persisted or trusted for pulls. */
	private volatile long[] directVisibleAmounts = new long[DEFAULT_CAPACITY];
	/**
	 * 客户端快照：该槽位配置的物品「本机能否加工」。
	 * <p>
	 * 仅用于配置界面灰显提示，不参与任何拉取判定（拉取侧由
	 * {@link Ae2CombProcessableCache} 在服务端独立判定），也不持久化。
	 * 服务端始终按 true 填充，避免服务端逻辑误读这份展示态数据。
	 * <p>
	 * 初值必须全 true：首次同步包到达前按「可加工」呈现，否则玩家一打开界面就看到满屏灰。
	 * 数组长度可能小于 {@code slots}（grow 不同步扩容），越界读由
	 * {@link #isDirectProcessableAt(int)} 兜底为 true。
	 */
	private volatile boolean[] directProcessable = allProcessable(DEFAULT_CAPACITY);
	private volatile boolean[] directUnlimited = new boolean[DEFAULT_CAPACITY];
	private volatile boolean[] directNetworkStock = new boolean[DEFAULT_CAPACITY];
	/** Filter-level network stock policy applied to every allowed comb candidate. */
	private volatile boolean globalNetworkStock;
	/** Default stock floor used by {@link #globalNetworkStock}. */
	private volatile long globalReserveAmount;
	/** Immutable direct-entry snapshot; invalidated only by configuration changes. */
	private volatile DirectEntriesSnapshot directEntriesCache;
	/** Parsed fuzzy entries keyed by the copy-on-write slots array identity. */
	private volatile FuzzyEntriesCache fuzzyEntriesCache;
	/** 精确条目 {@code AEItemKey → 槽位} 索引，按 slots+keys 两个数组身份判版本 */
	private volatile Ae2DirectKeyIndex<AEItemKey> directKeyIndexCache;
	private volatile Ae2FilterMatchCache matchCache;

	/** 过滤器准入后对所有允许蜜脾生效的全局无限拉取开关。 */
	private volatile boolean unlimitedAllFallback = false;

	/**
	 * 懒创建 resolvedDirectKeys — 仅写入路径调用（GUI 配置/网络包/AE2 拉取解析，均处 AE2 环境）
	 * <br/>
	 * 调用方均为 synchronized 方法，无竞态；读取路径（getResolvedDirectKey 等）容忍 null 不经此方法。
	 */
	private AEItemKey[] ensureKeys() {
		AEItemKey[] local = resolvedDirectKeys;
		if (local == null) {
			local = new AEItemKey[Math.max(DEFAULT_CAPACITY, slots.length)];
			resolvedDirectKeys = local;
		}
		return local;
	}

	public FilterMode getFilterMode() {
		return filterMode;
	}

	public synchronized void setFilterMode(FilterMode mode) {
		if (filterMode == mode) return;
		this.filterMode = mode;
		invalidateDirectEntries();
	}

	/** 循环切换过滤模式：DISABLED → WHITELIST → BLACKLIST → DISABLED */
	public synchronized void cycleFilterMode() {
		FilterMode[] modes = FilterMode.values();
		setFilterMode(modes[(filterMode.ordinal() + 1) % modes.length]);
	}

	public boolean isPreciseMode() {
		return preciseMode;
	}

	public synchronized void setPreciseMode(boolean precise) {
		if (this.preciseMode == precise) return;
		this.preciseMode = precise;
		// 关精确模式时不再抹掉 #block 后缀：匹配层在非精确模式下本就忽略该后缀
		// （见 Ae2FilterEntryMatcher.matches），抹掉只会让蜜脾块标记退化成蜜脾图标，
		// 而且是不可逆的信息丢失 —— 再开精确模式时形态已经找不回来了。
		invalidateDirectEntries();
	}

	/** 切换精确模式 */
	public synchronized void togglePreciseMode() {
		setPreciseMode(!this.preciseMode);
	}

	/**
	 * Sets the filter entry at the given slot index (position-fixed semantics).
	 * Implementation moved to {@link Ae2InputFilterSlotOps#setEntry}.
	 * <p>
	 * 条目一律带上形态后缀：非精确模式的匹配层会忽略 {@code #block}，但界面要靠它把
	 * 蜜脾块画成蜜脾块（否则从 JEI 拖蜜脾块会显示成蜜脾），切换精确模式也不再丢形态。
	 */
	public synchronized void setEntryAt(int index, ResourceLocation beeType, boolean isBlock) {
		if (beeType == null || index < 0 || index >= MAX_FILTER_SLOTS) return;
		ensureCapacity(index + 1);
		String entry = Ae2FilterEntrySupport.formatEntry(beeType, isBlock);
		publish(Ae2InputFilterSlotOps.setEntry(slots, ensureKeys(), directAmounts, directReserveAmounts,
				directVisibleAmounts, directUnlimited, directNetworkStock,
				index, entry, DEFAULT_DIRECT_AMOUNT));
	}

	/** Removes the entry at the given slot index (implementation moved to {@link Ae2InputFilterSlotOps#removeEntry}). */
	public synchronized void removeEntryAt(int index) {
		Ae2InputFilterSlotOps.StateArrays s = Ae2InputFilterSlotOps.removeEntry(slots, ensureKeys(), directAmounts,
				directReserveAmounts,
				directVisibleAmounts, directUnlimited, directNetworkStock, index);
		if (s != null) {
			publish(s);
		}
	}

	/** Returns the entry at the given slot index (implementation moved to {@link Ae2InputFilterQuerySupport#entryAt}). */
	public EntryInfo getEntryAt(int index) {
		return Ae2InputFilterQuerySupport.entryAt(slots, index);
	}

	/**
	 * Clears all filter entries, keeping the capacity (implementation moved to
	 * {@link Ae2InputFilterSlotOps#clearAll}).
	 */
	public synchronized void clearEntries() {
		publish(Ae2InputFilterSlotOps.clearAll(slots, ensureKeys(), directAmounts, directReserveAmounts, directVisibleAmounts,
			directUnlimited, directNetworkStock));
	}

	/** Whitelist/blacklist check for a bee type (implementation moved to {@link Ae2InputFilterQuerySupport#isAllowed}). */
	public boolean isAllowed(ResourceLocation beeType, boolean isBlock) {
		String[] currentSlots = slots;
		return Ae2InputFilterQuerySupport.isAllowed(
				beeType, isBlock, filterMode, preciseMode, getFuzzyEntries(currentSlots));
	}

	/**
	 * Grows the fixed-size arrays to at least minCapacity (filled with null/0/false).
	 * Implementation moved to {@link Ae2InputFilterSlotOps#grow}.
	 */
	public synchronized void ensureCapacity(int minCapacity) {
		if (minCapacity > MAX_FILTER_SLOTS) return;
		if (slots.length >= minCapacity) return;
		publish(Ae2InputFilterSlotOps.grow(slots, ensureKeys(), directAmounts, directReserveAmounts, directVisibleAmounts,
			directUnlimited, directNetworkStock,
			minCapacity));
	}

	/**
	 * 从原始字符串设置指定槽位的条目（实现已移至 {@link Ae2InputFilterSlotOps#setEntry}）。
	 */
	public synchronized void setEntryAtIndex(int index, String rawEntry) {
		if (index < 0 || index >= MAX_FILTER_SLOTS) return;
		ensureCapacity(index + 1);
		String entry = (rawEntry == null || rawEntry.isBlank()) ? null : rawEntry;
		long amount = isDirectFingerprint(entry) ? DEFAULT_DIRECT_AMOUNT : 0L;
		publish(Ae2InputFilterSlotOps.setEntry(slots, ensureKeys(), directAmounts, directReserveAmounts,
				directVisibleAmounts, directUnlimited, directNetworkStock,
				index, entry, amount));
	}

	/** 返回当前数组容量 */
	public int getCapacity() {
		return slots.length;
	}

	/**
	 * Non-empty slots as index+entry pairs (implementation moved to
	 * {@link Ae2InputFilterQuerySupport#nonEmptyEntries}).
	 */
	public List<IndexedEntry> getNonEmptyEntries() {
		return Ae2InputFilterQuerySupport.nonEmptyEntries(slots);
	}

	/**
	 * Stores a component-aware fingerprint supplied by {@link Ae2ItemFingerprint}
	 * (implementation moved to {@link Ae2InputFilterSlotOps#setEntry}).
	 */
	public synchronized void setDirectEntryFingerprintAt(int index, String fingerprint) {
		if (fingerprint == null || fingerprint.isBlank() || index < 0 || index >= MAX_FILTER_SLOTS) return;
		ensureCapacity(index + 1);
		publish(Ae2InputFilterSlotOps.setEntry(slots, ensureKeys(), directAmounts, directReserveAmounts,
				directVisibleAmounts, directUnlimited, directNetworkStock,
				index, DIRECT_ENTRY_PREFIX + fingerprint, DEFAULT_DIRECT_AMOUNT));
	}

	public AEItemKey getResolvedDirectKey(int index) {
		return Ae2InputFilterQuerySupport.resolvedDirectKey(resolvedDirectKeys, index);
	}

	/**
	 * 改写某个精确条目指向的键，<b>保留</b>该槽位已配置的拉取量/保留量/无限与库存模式。
	 * <p>
	 * 与 {@link #setDirectEntryFingerprintAt} 的区别：后者语义是「在这一格放一个新标记」，
	 * 会把逐槽设置复位为默认值；本方法只是把同一个标记对齐到网络里真实存在的键
	 * （见 {@link Ae2CombKeyAlignment}），玩家调过的数值必须原样留下。
	 *
	 * @return true 表示确实改写了（调用方据此决定是否 markForSave）
	 */
	synchronized boolean repointDirectEntryAt(int index, String fingerprint, AEItemKey key) {
		if (fingerprint == null || fingerprint.isBlank() || key == null) return false;
		if (index < 0 || index >= slots.length || !isDirectFingerprint(slots[index])) return false;
		String entry = DIRECT_ENTRY_PREFIX + fingerprint;
		if (entry.equals(slots[index])) return false;
		AEItemKey[] keys = ensureKeys();
		if (index >= keys.length) return false;
		// 先发布键、再发布条目串：匹配层在键已解析时只看键（Ae2FilterEntrySupport.matchesDirectEntry），
		// 因此中间态读到的语义就是新键，不会出现「新串配旧键」的错配。
		resolvedDirectKeys = Ae2InputFilterSlotOps.setKey(keys, index, key);
		String[] updated = slots.clone();
		updated[index] = entry;
		slots = updated;
		invalidateDirectEntries();
		return true;
	}

	public synchronized void resolveDirectKey(int index, AEItemKey key) {
		AEItemKey[] keys = ensureKeys();
		if (index < 0 || index >= keys.length || !isDirectEntry(index) || key == null) return;
		resolvedDirectKeys = Ae2InputFilterSlotOps.setKey(keys, index, key);
		invalidateDirectEntries();
	}

	public long getDirectAmountAt(int index) {
		return Ae2InputFilterQuerySupport.directAmountAt(directAmounts, index);
	}

	public synchronized void setDirectAmountAt(int index, long amount) {
		if (index < 0 || index >= directAmounts.length) return;
		directAmounts = Ae2InputFilterSlotOps.setAmount(directAmounts, index,
				Math.max(0L, Math.min(getMaxDirectAmount(), amount)));
		invalidateDirectEntries();
	}

	/** Returns the minimum AE2 network stock to keep for this exact entry. */
	public long getDirectReserveAmountAt(int index) {
		return Ae2InputFilterQuerySupport.directAmountAt(directReserveAmounts, index);
	}

	/** Updates the minimum network stock retained for this exact entry. */
	public synchronized void setDirectReserveAmountAt(int index, long amount) {
		if (index < 0 || index >= directReserveAmounts.length) return;
		directReserveAmounts = Ae2InputFilterSlotOps.setReserve(directReserveAmounts, index,
				clampDirectReserveAmount(amount));
		invalidateDirectEntries();
	}

	/** Returns the last server-provided visible AE stock for a direct entry. */
	public long getDirectVisibleAmountAt(int index) {
		return Ae2InputFilterQuerySupport.directVisibleAmountAt(directVisibleAmounts, index);
	}

	/** Updates the client stock snapshot without changing the configured request amount. */
	public synchronized void setDirectVisibleAmountAt(int index, long amount) {
		if (index < 0 || index >= directVisibleAmounts.length) return;
		directVisibleAmounts = Ae2InputFilterSlotOps.setVisible(directVisibleAmounts, index, amount);
	}

	/**
	 * 该槽位配置的物品本机能否加工（客户端展示态）。
	 * <p>
	 * 越界或尚未收到同步时返回 true（fail-open）：宁可不提示，也不要在界面上误标灰
	 * 让玩家以为配置坏了。
	 */
	public boolean isDirectProcessableAt(int index) {
		boolean[] current = directProcessable;
		return index < 0 || index >= current.length || current[index];
	}

	/**
	 * Whether the direct entry at the index is unlimited (implementation moved to
	 * {@link Ae2InputFilterQuerySupport#isDirectUnlimitedAt}).
	 */
	public boolean isDirectUnlimitedAt(int index) {
		return Ae2InputFilterQuerySupport.isDirectUnlimitedAt(directUnlimited, index);
	}

	/**
	 * Toggles the unlimited flag of the direct entry at the index (implementation moved to
	 * {@link Ae2InputFilterSlotOps#toggleUnlimited}).
	 */
	public synchronized void toggleDirectUnlimitedAt(int index) {
		if (index < 0 || index >= slots.length || !isDirectFingerprint(slots[index])) return;
		directUnlimited = Ae2InputFilterSlotOps.toggleUnlimited(directUnlimited, index);
		invalidateDirectEntries();
	}

	/** Returns whether this exact entry uses the AE2 network-stock floor. */
	public boolean isDirectNetworkStockAt(int index) {
		return Ae2InputFilterQuerySupport.isDirectUnlimitedAt(directNetworkStock, index);
	}

	/** Toggles network-stock mode independently of the unlimited-pull mode. */
	public synchronized void toggleDirectNetworkStockAt(int index) {
		if (index < 0 || index >= slots.length || !isDirectFingerprint(slots[index])) return;
		directNetworkStock = Ae2InputFilterSlotOps.toggleNetworkStock(directNetworkStock, index);
		invalidateDirectEntries();
	}

	/** Sets all direct-entry request amounts (implementation moved to {@link Ae2InputFilterSlotOps#setAllAmounts}). */
	public synchronized int setAllDirectAmounts(long amount) {
		long clamped = Math.max(0L, Math.min(getMaxDirectAmount(), amount));
		Ae2InputFilterSlotOps.AmountChange change = Ae2InputFilterSlotOps.setAllAmounts(slots, directAmounts, clamped);
		if (change.changed() > 0) {
			directAmounts = change.amounts();
			invalidateDirectEntries();
		}
		return change.changed();
	}

	/** Sets the minimum retained network stock for all exact entries. */
	public synchronized int setAllDirectReserveAmounts(long amount) {
		long clamped = clampDirectReserveAmount(amount);
		Ae2InputFilterSlotOps.AmountChange change = Ae2InputFilterSlotOps.setAllReserves(slots,
				directReserveAmounts, clamped);
		if (change.changed() > 0) {
			directReserveAmounts = change.amounts();
			invalidateDirectEntries();
		}
		return change.changed();
	}

	/** Publishes a clone-modify result and invalidates the direct-entry cache (CopyOnWrite). */
	private void publish(Ae2InputFilterSlotOps.StateArrays s) {
		resolvedDirectKeys = s.keys();
		directAmounts = s.amounts();
		directReserveAmounts = s.reserves();
		directVisibleAmounts = s.visible();
		directUnlimited = s.unlimited();
		directNetworkStock = s.networkStock();
		slots = s.slots();
		invalidateDirectEntries();
	}

	/**
	 * Sets the unlimited flag of every direct entry (implementation moved to
	 * {@link Ae2InputFilterSlotOps#setAllUnlimited}).
	 */
	public synchronized int setAllDirectUnlimited(boolean unlimited) {
		Ae2InputFilterSlotOps.UnlimitedChange change = Ae2InputFilterSlotOps.setAllUnlimited(slots, directUnlimited,
			unlimited);
		if (change.changed() > 0) {
			directUnlimited = change.unlimited();
			invalidateDirectEntries();
		}
		return change.changed();
	}

	/** Sets network-stock mode for every exact entry. */
	public synchronized int setAllDirectNetworkStock(boolean networkStock) {
		Ae2InputFilterSlotOps.UnlimitedChange change = Ae2InputFilterSlotOps.setAllNetworkStock(slots,
				directNetworkStock, networkStock);
		if (change.changed() > 0) {
			directNetworkStock = change.unlimited();
			invalidateDirectEntries();
		}
		return change.changed();
	}

	public boolean isAllowed(AEItemKey key) {
		return isAllowed(key, false);
	}

	/**
	 * Direct entries match an exact AE key while NBT matching is enabled. With NBT
	 * ignored they retain bee type and, when precise mode is enabled, block form.
	 * (implementation moved to {@link Ae2InputFilterQuerySupport#isAllowed})
	 */
	public boolean isAllowed(AEItemKey key, boolean ignoreNbt) {
		return isAllowed(key, ignoreNbt, null);
	}

	public boolean isAllowed(AEItemKey key, boolean ignoreNbt, HolderLookup.Provider registries) {
		String[] currentSlots = slots;
		return Ae2InputFilterQuerySupport.isAllowed(key, filterMode, preciseMode, currentSlots,
				getFuzzyEntries(currentSlots), resolvedDirectKeys, ignoreNbt, registries);
	}

	public boolean isDirectEntry(int index) {
		return Ae2InputFilterQuerySupport.isDirectEntry(slots, index);
	}

	public boolean hasDirectEntries() {
		return !getDirectEntries().isEmpty();
	}

	/** Returns true when at least one exact entry uses live network stock. */
	public boolean hasNetworkStockEntries() {
		return Ae2InputFilterQuerySupport.hasNetworkStockEntries(slots, directNetworkStock);
	}

	/** Returns whether all filter-allowed combs use the default network stock floor. */
	public boolean isGlobalNetworkStock() {
		return globalNetworkStock;
	}

	/** Enables or disables the filter-level network stock policy. */
	public synchronized void setGlobalNetworkStock(boolean enabled) {
		globalNetworkStock = enabled;
		invalidateDirectEntries();
	}

	/** Toggles the filter-level network stock policy. */
	public synchronized void toggleGlobalNetworkStock() {
		setGlobalNetworkStock(!globalNetworkStock);
	}

	/** Returns the default stock floor for all allowed candidates. */
	public long getGlobalReserveAmount() {
		return globalReserveAmount;
	}

	/** Updates the default stock floor for all allowed candidates. */
	public synchronized void setGlobalReserveAmount(long amount) {
		globalReserveAmount = clampDirectReserveAmount(amount);
		invalidateDirectEntries();
	}

	/** True when global unlimited or at least one exact-entry unlimited flag is enabled. */
	public boolean hasUnlimitedEntries() {
		return unlimitedAllFallback || Ae2InputFilterQuerySupport.hasUnlimitedEntries(slots, directUnlimited);
	}

	/** Returns whether this specific key has opted into unlimited pulling. */
	public boolean isUnlimitedForKey(AEItemKey key, boolean ignoreNbt) {
		if (key == null) return false;
		if (unlimitedAllFallback) return true;
		ResourceLocation candidateBeeType = CombFuzzyMatcher.getBeeType(key);
		boolean candidateBlock = CombFuzzyMatcher.isCombBlock(key);
		String[] currentSlots = slots;
		AEItemKey[] currentKeys = resolvedDirectKeys;
		for (int i = 0; i < currentSlots.length; i++) {
			if (!Ae2InputFilter.isDirectFingerprint(currentSlots[i])
					|| i >= directUnlimited.length || !directUnlimited[i]) continue;
			AEItemKey configured = currentKeys != null && i < currentKeys.length ? currentKeys[i] : null;
			if (Ae2FilterEntrySupport.matchesDirectEntry(FilterMode.DISABLED, currentSlots[i], configured, key,
					candidateBeeType, candidateBlock, ignoreNbt, preciseMode)) return true;
		}
		return false;
	}

	public boolean hasFuzzyEntries() {
		String[] currentSlots = slots;
		for (Ae2InputFilterQuerySupport.FuzzyEntry entry : getFuzzyEntries(currentSlots)) {
			if (entry != null) return true;
		}
		return false;
	}

	public boolean isUnlimitedAllFallback() {
		return unlimitedAllFallback;
	}

	public synchronized void toggleUnlimitedAllFallback() {
		unlimitedAllFallback = !unlimitedAllFallback;
		invalidateDirectEntries();
	}

	/** True when every configured entry has opted into exact network-stock mode. */
	public boolean hasOnlyNetworkStockEntries() {
		return Ae2InputFilterQuerySupport.hasOnlyNetworkStockEntries(slots, directNetworkStock);
	}

	public List<DirectEntry> getDirectEntries() {
		return directEntrySnapshot().entries();
	}

	DirectEntriesSnapshot directEntrySnapshot() {
		DirectEntriesSnapshot cached = directEntriesCache;
		if (cached != null) return cached;
		synchronized (this) {
			cached = directEntriesCache;
			if (cached != null) return cached;
			List<DirectEntry> entries = List.copyOf(Ae2InputFilterQuerySupport.collectDirectEntries(
					slots, resolvedDirectKeys, directAmounts, directReserveAmounts, directUnlimited, directNetworkStock));
			boolean hasUnresolvedKeys = entries.stream().anyMatch(entry -> entry.key() == null);
			cached = new DirectEntriesSnapshot(entries, hasUnresolvedKeys);
			directEntriesCache = cached;
			return cached;
		}
	}

	/** Replaces a client-side synchronized snapshot with one set of array publications. */
	public synchronized void replaceClientSnapshot(FilterMode mode, boolean precise,
			List<Integer> indices, List<String> entries, List<Long> amounts, List<Long> reserveAmounts,
			List<Long> visibleAmounts, List<Boolean> unlimitedFlags, List<Boolean> networkStockFlags,
			boolean unlimitedAllFallbackFlag, boolean globalNetworkStockFlag, long globalReserveAmountValue) {
		replaceClientSnapshot(mode, precise, indices, entries, amounts, reserveAmounts, visibleAmounts,
				unlimitedFlags, networkStockFlags, null, unlimitedAllFallbackFlag, globalNetworkStockFlag,
				globalReserveAmountValue);
	}

	/** 带「本机可加工」展示态标记的客户端快照替换。 */
	public synchronized void replaceClientSnapshot(FilterMode mode, boolean precise,
			List<Integer> indices, List<String> entries, List<Long> amounts, List<Long> reserveAmounts,
			List<Long> visibleAmounts, List<Boolean> unlimitedFlags, List<Boolean> networkStockFlags,
			List<Boolean> processableFlags,
			boolean unlimitedAllFallbackFlag, boolean globalNetworkStockFlag, long globalReserveAmountValue) {
		Ae2InputFilterSnapshot.Snapshot snapshot = Ae2InputFilterSnapshot.build(
				mode, precise, indices, entries, amounts, reserveAmounts, visibleAmounts, unlimitedFlags,
				networkStockFlags, processableFlags, slots.length);
		filterMode = snapshot.mode();
		preciseMode = snapshot.precise();
		resolvedDirectKeys = snapshot.keys();
		directAmounts = snapshot.amounts();
		directReserveAmounts = snapshot.reserves();
		directVisibleAmounts = snapshot.visible();
		directUnlimited = snapshot.unlimited();
		directNetworkStock = snapshot.networkStock();
		directProcessable = snapshot.processable();
		slots = snapshot.slots();
		unlimitedAllFallback = unlimitedAllFallbackFlag;
		globalNetworkStock = globalNetworkStockFlag;
		globalReserveAmount = clampDirectReserveAmount(globalReserveAmountValue);
		invalidateDirectEntries();
	}

	private void invalidateDirectEntries() {
		directEntriesCache = null;
		matchCache = null;
	}

	private Ae2InputFilterQuerySupport.FuzzyEntry[] getFuzzyEntries(String[] currentSlots) {
		FuzzyEntriesCache cached = fuzzyEntriesCache;
		if (cached != null && cached.slots == currentSlots) return cached.entries;
		Ae2InputFilterQuerySupport.FuzzyEntry[] entries =
				Ae2InputFilterQuerySupport.compileFuzzyEntries(currentSlots);
		fuzzyEntriesCache = new FuzzyEntriesCache(currentSlots, entries);
		return entries;
	}

	/**
	 * 精确条目索引（懒构建 + 数组身份判版本）。
	 * <p>
	 * 与 {@link #getFuzzyEntries} 同一模式：所有写操作 clone→发布，故数组对象身份即版本号。
	 * 这里必须同时比较 slots 与 resolvedDirectKeys 两个身份，因为
	 * {@link #resolveDirectKey(int, AEItemKey)} 只替换 keys 数组而不动 slots。
	 */
	private Ae2DirectKeyIndex<AEItemKey> getDirectKeyIndex(String[] currentSlots, AEItemKey[] currentKeys) {
		Ae2DirectKeyIndex<AEItemKey> index = Ae2DirectKeyIndex.of(currentSlots, currentKeys, directKeyIndexCache);
		directKeyIndexCache = index;
		return index;
	}

	private record FuzzyEntriesCache(String[] slots, Ae2InputFilterQuerySupport.FuzzyEntry[] entries) {
	}

	/** 同一收集轮持有旧快照也保持完整配置；编辑只影响之后取得的快照。 */
	Ae2FilterMatchCache pullSnapshot(boolean tagFilterActive) {
		long globalCap = getMaxDirectAmount();
		Ae2FilterMatchCache cached = matchCache;
		if (cached != null && cached.valid(tagFilterActive, globalCap)) return cached;
		synchronized (this) {
			cached = matchCache;
			if (cached != null && cached.valid(tagFilterActive, globalCap)) return cached;
			Ae2FilterMatchCache snapshot = new Ae2FilterMatchCache(filterMode, slots, resolvedDirectKeys,
					preciseMode, directAmounts, directReserveAmounts, directUnlimited, directNetworkStock,
					unlimitedAllFallback, globalNetworkStock, globalReserveAmount, globalCap, tagFilterActive,
					getFuzzyEntries(slots), getDirectKeyIndex(slots, resolvedDirectKeys), getDirectEntries());
			matchCache = snapshot;
			return snapshot;
		}
	}

	/**
	 * Returns true when the key matches at least one configured entry (direct or
	 * fuzzy), regardless of whitelist/blacklist mode. The puller uses this to rank
	 * marked entries ahead of unmarked ones ("mark first" AE2LT semantics).
	 * (implementation moved to {@link Ae2InputFilterQuerySupport#matchesAnyEntry})
	 */
	public boolean matchesAnyEntry(AEItemKey key, boolean ignoreNbt) {
		String[] currentSlots = slots;
		return Ae2InputFilterQuerySupport.matchesAnyEntry(key, currentSlots, getFuzzyEntries(currentSlots),
				resolvedDirectKeys, preciseMode, ignoreNbt);
	}

	/**
	 * Returns the pull cap for a configured key, using the same NBT/precise matching
	 * rules as {@link #isAllowed(AEItemKey, boolean)}. Duplicate matching entries are
	 * summed; any network-stock entry uses the current visible stock instead.
	 * Direct entries without an explicit stock override use the filter-level reserve
	 * when global stock mode is enabled.
	 * (implementation moved to {@link Ae2InputFilterQuerySupport#directPullLimit})
	 */
	public long getDirectPullLimit(AEItemKey key, long visibleStock, boolean ignoreNbt) {
		return getDirectPullLimit(key, visibleStock, ignoreNbt, null);
	}

	public long getDirectPullLimit(AEItemKey key, long visibleStock, boolean ignoreNbt,
			HolderLookup.Provider registries) {
		return Ae2InputFilterQuerySupport.directPullLimit(key, visibleStock, ignoreNbt, registries, slots, resolvedDirectKeys,
				directAmounts, directReserveAmounts, directUnlimited, directNetworkStock, preciseMode,
				globalNetworkStock, globalReserveAmount);
	}

	/** Returns admission and the effective direct pull limit from one filter-slot traversal. */
	long getPullLimitIfAllowed(AEItemKey key, long visibleStock, boolean ignoreNbt) {
		return getPullLimitIfAllowed(key, visibleStock, ignoreNbt, false);
	}

	/**
	 * 返回已通过独立标签过滤候选的准入结果和精确条目有效拉取上限。
	 * 存在标记时，黑白名单会对标签候选执行二次过滤；没有标记时仅使用标签结果。
	 *
	 * @param tagFilterActive true 表示标签过滤已负责候选的第一层准入
	 */
	long getPullLimitIfAllowed(AEItemKey key, long visibleStock, boolean ignoreNbt,
			boolean tagFilterActive) {
		return getPullLimitIfAllowed(key, visibleStock, ignoreNbt, tagFilterActive, null);
	}

	long getPullLimitIfAllowed(AEItemKey key, long visibleStock, boolean ignoreNbt,
			boolean tagFilterActive, Ae2PullDecision decision) {
		return pullSnapshot(tagFilterActive).pullLimit(key, visibleStock, ignoreNbt, decision);
	}

	/** Returns the reserve floor that must be rechecked immediately before extracting this key. */
	long getReserveFloorForKey(AEItemKey key, boolean ignoreNbt) {
		return Ae2InputFilterQuerySupport.reserveFloorForKey(key, ignoreNbt, preciseMode,
				slots, resolvedDirectKeys, directReserveAmounts, directNetworkStock,
				globalNetworkStock, globalReserveAmount);
	}

	/** Exact-key compatibility overload used by older integrations. */
	public long getDirectPullLimit(AEItemKey key, long visibleStock) {
		return getDirectPullLimit(key, visibleStock, false);
	}

	static boolean isDirectFingerprint(String entry) {
		return entry != null && entry.startsWith(DIRECT_ENTRY_PREFIX) && entry.length() > DIRECT_ENTRY_PREFIX.length();
	}

	/**
	 * 序列化到 NBT — 委托 {@link Ae2InputFilterNbtCodec#save}
	 *
	 * @param tag 目标 NBT 标签
	 */
	public synchronized void save(CompoundTag tag) {
		// synchronized：与 load/publish 的互斥保持一致，防止并发修改时
		// slots 与 directAmounts/directUnlimited 三组数组长度不一致导致撕裂读（AIOOBE）
		Ae2InputFilterNbtCodec.save(tag, filterMode, preciseMode, slots, directAmounts, directReserveAmounts,
				directUnlimited, directNetworkStock, unlimitedAllFallback, globalNetworkStock, globalReserveAmount);
	}

	/**
	 * 从 NBT 加载 — 委托 {@link Ae2InputFilterNbtCodec#load} 后一次性 volatile 发布
	 *
	 * @param tag 源 NBT 标签
	 */
	public synchronized void load(CompoundTag tag) {
		Ae2InputFilterNbtCodec.LoadResult result = Ae2InputFilterNbtCodec.load(tag);
		// 模式与精确标记始终应用（与历史行为一致）
		filterMode = result.filterMode();
		preciseMode = result.preciseMode();
		unlimitedAllFallback = result.unlimitedAllFallback();
		globalNetworkStock = result.globalNetworkStock();
		globalReserveAmount = result.globalReserveAmount();
		if (result.entriesPresent()) {
			// 一次性发布完整数组；resolvedDirectKeys 重置为未解析（null），
			// 避免 NBT 恢复路径触发 AEItemKey 数组创建（Issue #8 类加载安全）
			resolvedDirectKeys = null;
			directAmounts = result.directAmounts();
			directReserveAmounts = result.directReserveAmounts();
			directVisibleAmounts = new long[result.slots().length];
			directUnlimited = result.directUnlimited();
			directNetworkStock = result.directNetworkStock();
			// 展示态标记不持久化：重置为「可加工」，等下一次同步包填真值
			directProcessable = allProcessable(result.slots().length);
			slots = result.slots();
		}
		invalidateDirectEntries();
	}

	/** 展示态「可加工」标记的中性初值：全 true（fail-open，避免误标灰）。 */
	private static boolean[] allProcessable(int capacity) {
		boolean[] flags = new boolean[Math.max(DEFAULT_CAPACITY, capacity)];
		java.util.Arrays.fill(flags, true);
		return flags;
	}

	/** Resets every persisted setting when loading legacy data without a filter payload. */
	public synchronized void resetPersistentState() {
		filterMode = FilterMode.DISABLED;
		preciseMode = false;
		slots = new String[DEFAULT_CAPACITY];
		resolvedDirectKeys = null;
		directAmounts = new long[DEFAULT_CAPACITY];
		directReserveAmounts = new long[DEFAULT_CAPACITY];
		directVisibleAmounts = new long[DEFAULT_CAPACITY];
		directUnlimited = new boolean[DEFAULT_CAPACITY];
		directNetworkStock = new boolean[DEFAULT_CAPACITY];
		directProcessable = allProcessable(DEFAULT_CAPACITY);
		unlimitedAllFallback = false;
		globalNetworkStock = false;
		globalReserveAmount = 0L;
		fuzzyEntriesCache = null;
		invalidateDirectEntries();
	}

	/** 条目信息 — 解析后的过滤条目 */
	public static final class EntryInfo {
		public final ResourceLocation beeType;
		public final boolean isBlock;
		public final String directFingerprint;

		EntryInfo(ResourceLocation beeType, boolean isBlock) {
			this(beeType, isBlock, null);
		}

		EntryInfo(ResourceLocation beeType, boolean isBlock, String directFingerprint) {
			this.beeType = beeType;
			this.isBlock = isBlock;
			this.directFingerprint = directFingerprint;
		}
	}

	/** 带位置索引的条目记录 — 用于网络同步 */
	public record IndexedEntry(int index, String entry) {}

	record DirectEntriesSnapshot(List<DirectEntry> entries, boolean hasUnresolvedKeys) {}

	public record DirectEntry(int index, String fingerprint, AEItemKey key, long amount, long reserveAmount,
			boolean unlimited, boolean networkStock) {}
}
