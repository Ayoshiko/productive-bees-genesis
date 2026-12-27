package com.ayoshiko.productivebeesgenesis.client.screen;

import appeng.api.stacks.AEItemKey;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter.EntryInfo;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2ItemFingerprint;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2OutputStateHolder;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2TagFilter;
import com.ayoshiko.productivebeesgenesis.mek.ae2.CombFuzzyMatcher;
import com.ayoshiko.productivebeesgenesis.mek.ae2.IAe2InputHost;
import com.ayoshiko.productivebeesgenesis.mek.MekCentrifugeFactoryHelper;
import com.ayoshiko.productivebeesgenesis.network.CycleAeInputFilterModePayload;
import com.ayoshiko.productivebeesgenesis.network.NetworkSecurityConstants;
import com.ayoshiko.productivebeesgenesis.network.OpenAeInputConfigPayload;
import com.ayoshiko.productivebeesgenesis.network.SetAeInputFilterEntryPayload.OperationType;
import com.ayoshiko.productivebeesgenesis.network.SetAeInputFilterEntryPayload;
import com.ayoshiko.productivebeesgenesis.network.ToggleAllAeInputFilterUnlimitedPayload;
import com.ayoshiko.productivebeesgenesis.network.ToggleAllAeInputFilterNetworkStockPayload;
import com.ayoshiko.productivebeesgenesis.network.ToggleAeInputNbtIgnorePayload;
import com.ayoshiko.productivebeesgenesis.network.ToggleAeInputPayload;
import com.ayoshiko.productivebeesgenesis.network.ToggleAeInputPreciseModePayload;
import com.ayoshiko.productivebeesgenesis.util.BeeInfoHelper;
import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.GuiElementHolder;
import mekanism.client.gui.element.GuiInnerScreen;
import com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.MekanismButton;
import com.ayoshiko.productivebeesgenesis.client.screen.PinnableGuiWindow;
import mekanism.client.gui.element.window.GuiWindow;
import com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.TextAlignment;
import mekanism.common.inventory.container.SelectedWindowData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import com.ayoshiko.productivebeesgenesis.network.ForgeNetwork;
import org.jetbrains.annotations.NotNull;

import java.util.Optional;

/**
	 * AE2 input pull configuration window.
	 * <p>
	 * Layout mirrors the AE2LT overloaded ME interface (OverloadedInterfaceScreen):
	 * a 9 x 2 grid where each cell stacks the amount/unlimited gear button on top,
	 * the marker (ghost) slot 18px below and a network output slot 18px further
	 * down. The output slot shows the pullable network stock and lets the player
	 * take items from / put items back into the ME network directly, matching the
	 * ProxiedStorageInv behaviour of AE2LT (gear on top, marker row, output row).
	 */
public final class GuiAeInputConfig extends PinnableGuiWindow {

	private final IAe2InputHost host;
	private final BlockPos pos;
	private final GhostItemWidget[] ghostSlots;
	private final StockGearButton[] stockButtons;
	private final OutputSlotWidget[] outputSlots;
	private final MekanismButton toggleBtn;
	private final MekanismButton nbtBtn;
	private final MekanismButton filterModeBtn;
	private final MekanismButton preciseBtn;
	private final ReserveModeButton reserveBtn;
	private final MekanismButton tagFilterBtn;
	private final GlobalGearButton globalGearBtn;
	private final MekanismButton prevPageBtn;
	private final MekanismButton nextPageBtn;
	private final MekanismButton clearBtn;
	private final GuiInnerScreen infoScreen;
	private int currentPage;
	private int stockSyncTicks;
	/** Minimum page count (from config), guarantees spare pages in fixed-position mode. */
	private int minPages = 2;

	public GuiAeInputConfig(IGuiWrapper gui, int x, int y, IAe2InputHost host, SelectedWindowData windowData) {
		super(gui, x, y, AeInputConfigLayout.WINDOW_WIDTH, AeInputConfigLayout.WINDOW_HEIGHT,
				windowData == null ? AeInputWindowData.INSTANCE : windowData);
		this.host = host;
		this.pos = host.productivebeesgenesis$getAe2BlockPos();
		this.currentPage = 0;
		this.stockSyncTicks = 0;
		this.interactionStrategy = InteractionStrategy.ALL;

		addChild(new GuiPinButton(gui(), relativeX + AeInputConfigLayout.PIN_X_OFFSET,
				relativeY + AeInputConfigLayout.PIN_Y_OFFSET, this));
		addChild(new GuiElementHolder(gui(), relativeX + AeInputConfigLayout.GRID_X,
				relativeY + AeInputConfigLayout.GRID_Y, AeInputConfigLayout.GRID_WIDTH,
				AeInputConfigLayout.GRID_HEIGHT));
		infoScreen = addChild(new GuiInnerScreen(gui(), relativeX + AeInputConfigLayout.INFO_X,
				relativeY + AeInputConfigLayout.GRID_Y, AeInputConfigLayout.INFO_WIDTH,
				AeInputConfigLayout.INFO_HEIGHT));

		// Control buttons (I/N/F/P)
		int btnX = 8;
		toggleBtn = addChild(new CtrlButton(gui(), relativeX + btnX,
				AeInputConfigLayout.controlY(relativeY), AeInputConfigLayout.TOGGLE_BTN_WIDTH, AeInputConfigLayout.CTRL_BTN_HEIGHT,
				"I", (e, mx, my) -> { ForgeNetwork.sendToServer(new ToggleAeInputPayload(pos)); return true; }));
		toggleBtn.setTooltip(Tooltip.create(
				Component.translatable("productivebeesgenesis.gui.ae_input_config.toggle.tooltip")));
		btnX += AeInputConfigLayout.TOGGLE_BTN_WIDTH + 2;
		nbtBtn = addChild(new CtrlButton(gui(), relativeX + btnX,
				AeInputConfigLayout.controlY(relativeY),
				AeInputConfigLayout.TOGGLE_BTN_WIDTH, AeInputConfigLayout.CTRL_BTN_HEIGHT, "N",
				(e, mx, my) -> { ForgeNetwork.sendToServer(new ToggleAeInputNbtIgnorePayload(pos)); return true; }));
		nbtBtn.setTooltip(Tooltip.create(
				Component.translatable("productivebeesgenesis.gui.ae_input_config.nbt_ignore.tooltip")));
		btnX += AeInputConfigLayout.TOGGLE_BTN_WIDTH + 2;
		filterModeBtn = addChild(new CtrlButton(gui(), relativeX + btnX,
				AeInputConfigLayout.controlY(relativeY),
				AeInputConfigLayout.TOGGLE_BTN_WIDTH, AeInputConfigLayout.CTRL_BTN_HEIGHT, "F",
				(e, mx, my) -> { ForgeNetwork.sendToServer(new CycleAeInputFilterModePayload(pos)); return true; }));
		filterModeBtn.setTooltip(Tooltip.create(
				Component.translatable("productivebeesgenesis.gui.ae_input_config.filter_mode.tooltip")));
		btnX += AeInputConfigLayout.TOGGLE_BTN_WIDTH + 2;
		preciseBtn = addChild(new CtrlButton(gui(), relativeX + btnX,
				AeInputConfigLayout.controlY(relativeY),
				AeInputConfigLayout.TOGGLE_BTN_WIDTH, AeInputConfigLayout.CTRL_BTN_HEIGHT, "P",
				(e, mx, my) -> { ForgeNetwork.sendToServer(new ToggleAeInputPreciseModePayload(pos)); return true; }));
		preciseBtn.setTooltip(Tooltip.create(
				Component.translatable("productivebeesgenesis.gui.ae_input_config.precise_mode.tooltip")));
		btnX += AeInputConfigLayout.TOGGLE_BTN_WIDTH + 2;
		// 与下方逐槽齿轮一致：16×16 方形按钮，垂直方向相对 14px 控制行居中
		globalGearBtn = addChild(new GlobalGearButton(gui(), relativeX + btnX, AeInputConfigLayout.controlY(relativeY) - 1,
				this::onOpenGlobalAmount,
				() -> ForgeNetwork.sendToServer(new ToggleAllAeInputFilterUnlimitedPayload(pos))));
		globalGearBtn.setTooltip(Tooltip.create(Component.translatable(
				"productivebeesgenesis.gui.ae_input_config.global_gear.tooltip")));
		btnX += AeInputConfigLayout.GEAR_SIZE + 4;
		reserveBtn = addChild(new ReserveModeButton(gui(), relativeX + btnX,
				AeInputConfigLayout.controlY(relativeY),
				() -> onOpenGlobalReserve(),
				() -> ForgeNetwork.sendToServer(new ToggleAllAeInputFilterNetworkStockPayload(pos))));
		reserveBtn.setTooltip(Tooltip.create(Component.translatable(
				"productivebeesgenesis.gui.ae_input_config.reserve_button.tooltip")));
		btnX += AeInputConfigLayout.RESERVE_BTN_WIDTH + 2;
		// 标签过滤入口（T）：打开表达式编辑窗口，约束所有 AE2 输入候选
		tagFilterBtn = addChild(new CtrlButton(gui(), relativeX + btnX,
				AeInputConfigLayout.controlY(relativeY),
				AeInputConfigLayout.TAG_BTN_WIDTH, AeInputConfigLayout.CTRL_BTN_HEIGHT, "T",
				(e, mx, my) -> { onOpenTagFilter(); return true; }));
		tagFilterBtn.setTooltip(Tooltip.create(
				Component.translatable("productivebeesgenesis.gui.ae_input_config.tag_filter.tooltip")));

		// Page buttons (prev / clear / next)
		prevPageBtn = addChild(new CtrlButton(gui(), relativeX + AeInputConfigLayout.WINDOW_WIDTH
				- 3 * (AeInputConfigLayout.PAGE_BTN_WIDTH + 2) - 8,
				AeInputConfigLayout.controlY(relativeY),
				AeInputConfigLayout.PAGE_BTN_WIDTH, AeInputConfigLayout.CTRL_BTN_HEIGHT,
					"\u25C0", (e, mx, my) -> { changePage(-1); return true; }));
		prevPageBtn.setTooltip(Tooltip.create(
				Component.translatable("productivebeesgenesis.gui.ae_input_config.prev_page.tooltip")));
		clearBtn = addChild(new CtrlButton(gui(), relativeX + AeInputConfigLayout.WINDOW_WIDTH
				- 2 * (AeInputConfigLayout.PAGE_BTN_WIDTH + 2) - 8,
				AeInputConfigLayout.controlY(relativeY),
				AeInputConfigLayout.PAGE_BTN_WIDTH, AeInputConfigLayout.CTRL_BTN_HEIGHT,
					"C", (e, mx, my) -> { sendClear(); return true; }));
		clearBtn.setTooltip(Tooltip.create(
				Component.translatable("productivebeesgenesis.gui.ae_input_config.clear.tooltip")));
		nextPageBtn = addChild(new CtrlButton(gui(), relativeX + AeInputConfigLayout.WINDOW_WIDTH
				- (AeInputConfigLayout.PAGE_BTN_WIDTH + 2) - 8,
				AeInputConfigLayout.controlY(relativeY),
				AeInputConfigLayout.PAGE_BTN_WIDTH, AeInputConfigLayout.CTRL_BTN_HEIGHT,
					"\u25B6", (e, mx, my) -> { changePage(1); return true; }));
		nextPageBtn.setTooltip(Tooltip.create(
				Component.translatable("productivebeesgenesis.gui.ae_input_config.next_page.tooltip")));

		// AE2LT overloaded-interface cells: gear (top) / marker (middle) / output (bottom)
		ghostSlots = new GhostItemWidget[AeInputConfigLayout.SLOTS_PER_PAGE];
		stockButtons = new StockGearButton[AeInputConfigLayout.SLOTS_PER_PAGE];
		outputSlots = new OutputSlotWidget[AeInputConfigLayout.SLOTS_PER_PAGE];
		for (int i = 0; i < AeInputConfigLayout.SLOTS_PER_PAGE; i++) {
			int col = i % AeInputConfigLayout.GRID_COLS;
			int row = i / AeInputConfigLayout.GRID_COLS;
			int cellX = AeInputConfigLayout.GRID_X + col * AeInputConfigLayout.CELL_PITCH_X;
			int cellY = AeInputConfigLayout.GRID_Y + row * AeInputConfigLayout.CELL_PITCH_Y;
			ghostSlots[i] = addChild(new GhostItemWidget(gui(), relativeX + cellX,
					relativeY + cellY + 18, i,
					null, false, this::onSlotPlaced, this::onSlotRemoved));
			stockButtons[i] = addChild(new StockGearButton(gui(), relativeX + cellX,
					relativeY + cellY, AeInputConfigLayout.GEAR_SIZE, i,
					this::onSlotConfigureAmount, this::onSlotToggleUnlimited,
					this::onSlotToggleNetworkStock, this::onSlotConfigureReserve));
			outputSlots[i] = addChild(new OutputSlotWidget(gui(), relativeX + cellX,
					relativeY + cellY + 36, pos, i));
		}
	}

	@Override
	protected int getTitlePadStart() {
		return 14 + GuiPinButton.WIDTH;
	}

	@Override
	public void renderForeground(@NotNull GuiGraphics guiGraphics, int mouseX, int mouseY) {
		super.renderForeground(guiGraphics, mouseX, mouseY);
		drawTitleText(guiGraphics, Component.translatable("productivebeesgenesis.gui.ae_input_config.title"), 5);

		// Read-only rendering: state updates (clampCurrentPage/refreshGhostSlots/
		// updateButtonStates) happen in tick() to avoid recursive rendering.
		Ae2InputFilter filter = getFilter();
		int entryCount = filter == null ? 0 : filter.getNonEmptyEntries().size();
		renderInfoPanel(guiGraphics, filter, entryCount);
	}

	/**
	 * State refresh moved to tick(): avoids recursive rendering and keeps the
	 * ghost/output slots and buttons in sync with the server filter snapshot.
	 */
	@Override
	public void tick() {
		super.tick();
		Ae2InputFilter filter = getFilter();
		// Edits reply only to their sender. Keep an open empty or fuzzy-only view in sync
		// when another player adds the first marker or changes the filter settings.
		if (filter != null) {
			if (++stockSyncTicks >= 20) {
				stockSyncTicks = 0;
				ForgeNetwork.sendToServer(new OpenAeInputConfigPayload(pos));
			}
		} else {
			stockSyncTicks = 0;
		}
		int slotCount = filter == null ? 0 : filter.getCapacity();
		clampCurrentPage(slotCount);
		refreshGhostSlots(filter);
		updateButtonStates(filter);
	}

	private void renderInfoPanel(GuiGraphics guiGraphics, Ae2InputFilter filter, int entryCount) {
		int startX = AeInputConfigLayout.INFO_X + 4;
		int startY = AeInputConfigLayout.GRID_Y + 4;
		int panelWidth = AeInputConfigLayout.INFO_WIDTH - 8;

		// Right info panel mirrors the two-row grid height (AeInputConfigLayout.INFO_HEIGHT =
				// AeInputConfigLayout.GRID_HEIGHT).
		Component modeText = filter == null
				? Component.translatable("productivebeesgenesis.gui.ae_input_config.mode")
						.copy().append(" --")
				: switch (filter.getFilterMode()) {
					case DISABLED -> Component.translatable("productivebeesgenesis.gui.ae_input_config.mode")
							.copy().append(" ").append(Component.translatable(
									"productivebeesgenesis.gui.ae_input_config.filter_mode.disabled"));
					case WHITELIST -> Component.translatable("productivebeesgenesis.gui.ae_input_config.mode")
							.copy().append(" ").append(Component.translatable(
									"productivebeesgenesis.gui.ae_input_config.filter_mode.whitelist"));
					case BLACKLIST -> Component.translatable("productivebeesgenesis.gui.ae_input_config.mode")
							.copy().append(" ").append(Component.translatable(
									"productivebeesgenesis.gui.ae_input_config.filter_mode.blacklist"));
				};
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, modeText, startX, startY, TextAlignment.LEFT,
				screenTextColor(), panelWidth, 3, false, 0.7F);

		boolean inputEnabled = host.productivebeesgenesis$isAeItemInputEnabled();
		Component inputText = Component.translatable(inputEnabled
				? "productivebeesgenesis.gui.ae_input_config.info.input_on"
				: "productivebeesgenesis.gui.ae_input_config.info.input_off");
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, inputText, startX, startY + 9, TextAlignment.LEFT,
				screenTextColor(), panelWidth, 3, false, 0.7F);

		boolean nbtIgnore = host.productivebeesgenesis$isAeInputNbtIgnore();
		Component nbtText = Component.translatable(nbtIgnore
				? "productivebeesgenesis.gui.ae_input_config.info.nbt_ignore"
				: "productivebeesgenesis.gui.ae_input_config.info.nbt_match");
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, nbtText, startX, startY + 18, TextAlignment.LEFT,
				screenTextColor(), panelWidth, 3, false, 0.7F);

		boolean precise = filter != null && filter.isPreciseMode();
		Component preciseText = Component.translatable(precise
				? "productivebeesgenesis.gui.ae_input_config.info.precise_on"
				: "productivebeesgenesis.gui.ae_input_config.info.precise_off");
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, preciseText, startX, startY + 27, TextAlignment.LEFT,
				screenTextColor(), panelWidth, 3, false, 0.7F);

		int slotCount = filter == null ? 0 : filter.getCapacity();
		int total = AeInputConfigLayout.computeTotalPages(slotCount, minPages);
		Component pageText = Component.translatable("productivebeesgenesis.gui.ae_input_config.page")
				.copy().append(" ").append((currentPage + 1) + "/" + total);
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, pageText, startX, startY + 36, TextAlignment.LEFT,
				screenTextColor(), panelWidth, 3, false, 0.7F);

		Component countText = Component.translatable("productivebeesgenesis.gui.ae_input_config.entries")
				.copy().append(" ").append(Integer.toString(entryCount));
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, countText, startX, startY + 45, TextAlignment.LEFT,
				screenTextColor(), panelWidth, 3, false, 0.7F);

		Ae2OutputStateHolder holder = host.productivebeesgenesis$getAe2StateHolder();
		if (holder != null) {
			Component rateText = Component.translatable("productivebeesgenesis.gui.ae_input_config.info.rate",
					Integer.toString(holder.getCachedInputRatePerTick()));
			com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, rateText, startX, startY + 54, TextAlignment.LEFT,
					screenTextColor(), panelWidth, 3, false, 0.7F);

			Component intervalText = Component.translatable("productivebeesgenesis.gui.ae_input_config.info.interval",
					Integer.toString(holder.getCachedInputIntervalTicks()));
			com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, intervalText, startX, startY + 63, TextAlignment.LEFT,
					screenTextColor(), panelWidth, 3, false, 0.7F);

			Component cooldownText = Component.translatable(
					"productivebeesgenesis.gui.ae_input_config.info.cooldown",
					Integer.toString(holder.getInputPullCooldownTicks()));
			com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, cooldownText, startX, startY + 72, TextAlignment.LEFT,
					screenTextColor(), panelWidth, 3, false, 0.7F);
		}

		int unlimitedCount = 0;
		if (filter != null) {
			for (Ae2InputFilter.IndexedEntry ie : filter.getNonEmptyEntries()) {
				if (filter.isDirectUnlimitedAt(ie.index())) unlimitedCount++;
			}
		}
		Component unlimitedText = Component.translatable(
				"productivebeesgenesis.gui.ae_input_config.info.unlimited_count",
				Integer.toString(unlimitedCount));
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, unlimitedText, startX, startY + 81, TextAlignment.LEFT,
				screenTextColor(), panelWidth, 3, false, 0.7F);

		boolean unlimitedAll = filter != null && filter.isUnlimitedAllFallback();
		Component unlimitedAllText = Component.translatable(
				"productivebeesgenesis.gui.ae_input_config.info.unlimited_all",
				stateLabel(unlimitedAll));
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, unlimitedAllText, startX, startY + 90, TextAlignment.LEFT,
				unlimitedAll ? 0x55FF55 : screenTextColor(), panelWidth, 3, false, 0.7F);

		boolean globalStock = filter != null && filter.isGlobalNetworkStock();
		Component reserveText = Component.translatable(
				"productivebeesgenesis.gui.ae_input_config.info.reserve_status",
				stateLabel(globalStock),
				filter == null ? "0" : AeInputConfigText.formatCompactAmount(filter.getGlobalReserveAmount()));
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, reserveText, startX, startY + 99, TextAlignment.LEFT,
				globalStock ? 0x55FF55 : screenTextColor(),
				panelWidth, 3, false, 0.7F);

		// 标签过滤状态：约束所有 AE2 输入候选；语法错误用红色提示该侧已失效
		Ae2TagFilter tagFilter = host.productivebeesgenesis$getAeTagFilter();
		boolean tagActive = tagFilter != null && tagFilter.isActive();
		boolean tagError = tagFilter != null && tagFilter.hasError();
		Component tagText = Component.translatable(
				"productivebeesgenesis.gui.ae_input_config.info.tag_filter", stateLabel(tagActive));
		com.ayoshiko.productivebeesgenesis.client.screen.ForgeGuiCompat.drawScaledScrollingString(this, guiGraphics, tagText, startX, startY + 108, TextAlignment.LEFT,
				tagError ? 0xFF5555 : (tagActive ? 0x55FF55 : screenTextColor()),
				panelWidth, 3, false, 0.7F);
	}

	@Override
	public void drawBackground(@NotNull GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
		super.drawBackground(guiGraphics, mouseX, mouseY, partialTick);
		guiGraphics.setColor(1, 1, 1, 1);
	}

	private Ae2InputFilter getFilter() {
		return host.productivebeesgenesis$getAeInputFilter();
	}

	private static Component stateLabel(boolean on) {
		return Component.translatable(on
				? "productivebeesgenesis.gui.ae_input_config.state.on"
				: "productivebeesgenesis.gui.ae_input_config.state.off");
	}

	/**
	 * Fills the current page's ghost slots from the fixed-position filter array.
	 * <br/>
	 * Position-fixed mode: entry index = currentPage * AeInputConfigLayout.SLOTS_PER_PAGE + page index.
	 */
	private void refreshGhostSlots(Ae2InputFilter filter) {
		int start = currentPage * AeInputConfigLayout.SLOTS_PER_PAGE;
		for (int i = 0; i < AeInputConfigLayout.SLOTS_PER_PAGE; i++) {
			int globalIdx = start + i;
			// The final page has only 16 valid cells (1024 slots across 18-cell pages).
			boolean available = globalIdx < NetworkSecurityConstants.MAX_AE_INPUT_FILTER_SLOTS;
			ghostSlots[i].visible = available;
			outputSlots[i].visible = available;
			outputSlots[i].clear();
			outputSlots[i].setTooltip((Tooltip) null);
			stockButtons[i].visible = false;
			stockButtons[i].setTooltip((Tooltip) null);
			if (filter != null && available) {
				// 服务端同步的「本机能否加工」展示态；false 时叠灰罩并在 tooltip 追加原因说明。
				// 每个分支单独调用 setProcessable：setEntry/setDirectEntry 不重置该标记，
				// 而 clear() 会重置为 true，故空槽自然不会残留灰罩。
				boolean processable = filter.isDirectProcessableAt(globalIdx);
				EntryInfo info = filter.getEntryAt(globalIdx);
				if (info != null && info.directFingerprint != null) {
					AEItemKey key = filter.getResolvedDirectKey(globalIdx);
					if (key == null && Minecraft.getInstance().level != null) {
						key = Ae2ItemFingerprint.decode(info.directFingerprint,
								Minecraft.getInstance().level.registryAccess());
					}
					if (key != null) filter.resolveDirectKey(globalIdx, key);
					long amount = filter.getDirectAmountAt(globalIdx);
					long reserveAmount = filter.getDirectReserveAmountAt(globalIdx);
					long visibleAmount = filter.getDirectVisibleAmountAt(globalIdx);
					boolean networkStock = filter.isDirectNetworkStockAt(globalIdx);
					boolean unlimited = filter.isDirectUnlimitedAt(globalIdx);
					boolean effectiveNetworkStock = networkStock || filter.isGlobalNetworkStock();
					long effectiveReserve = networkStock ? reserveAmount
							: (filter.isGlobalNetworkStock() ? filter.getGlobalReserveAmount() : 0L);
					if (key != null) {
						ItemStack icon = key.toStack(1);
						ghostSlots[i].setDirectEntry(icon, info.directFingerprint);
						ghostSlots[i].setProcessable(processable);
						ghostSlots[i].setTooltip(Tooltip.create(
								withUnprocessableHint(icon.getHoverName(), processable)));
						outputSlots[i].setDirectEntry(icon, visibleAmount, networkStock, globalIdx);
						outputSlots[i].setTooltip(Tooltip.create(Component.translatable(
								"productivebeesgenesis.gui.ae_input_config.output_slot.tooltip",
								AeInputConfigText.formatCompactAmount(visibleAmount))));
					} else {
						ghostSlots[i].setDirectFingerprint(info.directFingerprint);
						ghostSlots[i].setProcessable(processable);
						ghostSlots[i].setTooltip(Tooltip.create(withUnprocessableHint(
								Component.literal(info.directFingerprint), processable)));
					}
					stockButtons[i].visible = true;
					stockButtons[i].active = true;
					stockButtons[i].setNetworkStock(effectiveNetworkStock);
					stockButtons[i].setUnlimited(unlimited);
					Component stockTooltip = Component.translatable(
							"productivebeesgenesis.gui.ae_input_config.stock_button.tooltip",
							Component.translatable((networkStock || filter.isGlobalNetworkStock())
									? "productivebeesgenesis.gui.ae_input_config.state.on"
									: "productivebeesgenesis.gui.ae_input_config.state.off"),
							Component.translatable(unlimited
									? "productivebeesgenesis.gui.ae_input_config.state.on"
									: "productivebeesgenesis.gui.ae_input_config.state.off"),
							AeInputConfigText.formatCompactAmount(amount),
							AeInputConfigText.formatCompactAmount(visibleAmount),
							AeInputConfigText.formatCompactAmount(effectiveReserve));
					stockButtons[i].setTooltip(Tooltip.create(stockTooltip));
					continue;
				}
				if (info != null && info.beeType != null) {
					ghostSlots[i].setEntry(info.beeType, info.isBlock);
					ghostSlots[i].setProcessable(processable);
					ItemStack icon = BeeInfoHelper.resolveBeeIcon(
							Minecraft.getInstance().level, info.beeType, info.isBlock);
					if (!icon.isEmpty()) {
						ghostSlots[i].setTooltip(Tooltip.create(
								withUnprocessableHint(icon.getHoverName(), processable)));
					}
					continue;
				}
			}
			ghostSlots[i].clear();
			ghostSlots[i].setTooltip((Tooltip) null);
		}
	}

	/**
	 * 可加工时原样返回，不可加工时追加一行红色说明。
	 * <p>
	 * 说明必须写清「配置没错、是这台机器没有对应配方」，否则玩家会以为过滤器坏了 ——
	 * 这正是本提示要解决的问题：原先只能靠卡顿反推。
	 */
	private static Component withUnprocessableHint(Component base, boolean processable) {
		if (processable) return base;
		return base.copy().append("\n").append(Component.translatable(
				"productivebeesgenesis.gui.ae_input_config.unprocessable.tooltip"));
	}

	private void updateButtonStates(Ae2InputFilter filter) {
		toggleBtn.setMessage(Component.translatable(host.productivebeesgenesis$isAeItemInputEnabled()
				? "productivebeesgenesis.gui.ae_input_config.status.input_on"
				: "productivebeesgenesis.gui.ae_input_config.status.input_off"));
		nbtBtn.setMessage(Component.translatable(host.productivebeesgenesis$isAeInputNbtIgnore()
				? "productivebeesgenesis.gui.ae_input_config.status.nbt_on"
				: "productivebeesgenesis.gui.ae_input_config.status.nbt_off"));
		String modeKey = filter == null ? "productivebeesgenesis.gui.ae_input_config.status.filter_none"
				: switch (filter.getFilterMode()) {
					case DISABLED -> "productivebeesgenesis.gui.ae_input_config.status.filter_off";
					case WHITELIST -> "productivebeesgenesis.gui.ae_input_config.status.filter_wht";
					case BLACKLIST -> "productivebeesgenesis.gui.ae_input_config.status.filter_blk";
				};
		filterModeBtn.setMessage(Component.translatable(modeKey));
		boolean precise = filter != null && filter.isPreciseMode();
		preciseBtn.setMessage(Component.translatable(precise
				? "productivebeesgenesis.gui.ae_input_config.status.precise_on"
				: "productivebeesgenesis.gui.ae_input_config.status.precise_off"));
		globalGearBtn.setUnlimitedAllFallback(filter != null && filter.isUnlimitedAllFallback());
		reserveBtn.active = filter != null;
		reserveBtn.setGlobalStock(filter != null && filter.isGlobalNetworkStock());
		Ae2TagFilter tagFilter = host.productivebeesgenesis$getAeTagFilter();
		tagFilterBtn.active = tagFilter != null;
		// 标签过滤按钮始终可用；熔炼兼容开关只决定普通熔炼物品是否进入候选，
		// 不应阻止玩家为蜜脾输入配置标签约束。
		tagFilterBtn.setTooltip(Tooltip.create(Component.translatable(
				"productivebeesgenesis.gui.ae_input_config.tag_filter.tooltip")));
	}

	private void changePage(int delta) {
		Ae2InputFilter filter = getFilter();
		int slotCount = filter == null ? 0 : filter.getCapacity();
		int total = AeInputConfigLayout.computeTotalPages(slotCount, minPages);
		currentPage = (currentPage + delta + total) % total;
	}

	private void clampCurrentPage(int slotCount) {
		int total = AeInputConfigLayout.computeTotalPages(slotCount, minPages);
		if (currentPage >= total) currentPage = total - 1;
		if (currentPage < 0) currentPage = 0;
	}

	public void setMinPages(int minPages) {
		this.minPages = Math.max(1, minPages);
	}

	/**
	 * Sends an ADD operation (with isBlock and global slot index) for a placed item.
	 * <p>
	 * 蜜脾与普通物品一律先按<b>精确指纹</b>标记：逐槽齿轮（拉取数量/库存保留/无限/库存模式）
	 * 与下方网络库存行只对指纹条目渲染，1.0.6 把蜜脾降级成模糊条目正是这些控件消失的原因。
	 * 「蜜脾与蜜脾块共用一份配额」的模糊语义由服务端匹配层在非精确模式下按 bee_type 分组
	 * 保证（见 {@code Ae2FilterEntryMatcher.matchesDirect}），不需要牺牲条目形态。
	 * 蜜脾仍附带 beeType/isBlock，供服务端交叉校验指纹与声明是否一致。
	 */
	private void onSlotPlaced(int pageSlotIndex, ItemStack stack) {
		if (stack == null || stack.isEmpty()) return;
		int globalSlotIndex = currentPage * AeInputConfigLayout.SLOTS_PER_PAGE + pageSlotIndex;
		if (globalSlotIndex >= NetworkSecurityConstants.MAX_AE_INPUT_FILTER_SLOTS) return;
		ResourceLocation beeType = CombFuzzyMatcher.getBeeType(stack);
		boolean isBlock = beeType != null && CombFuzzyMatcher.isCombBlock(stack);
		String fingerprint = encodeFingerprint(stack);
		if (fingerprint != null) {
			ForgeNetwork.sendToServer(new SetAeInputFilterEntryPayload(
					pos, Optional.ofNullable(beeType), Optional.of(fingerprint), isBlock,
					globalSlotIndex, OperationType.ADD));
			ghostSlots[pageSlotIndex].setDirectEntry(stack, fingerprint);
			return;
		}
		// 指纹编码失败（世界未就绪 / AE 键构造异常）时蜜脾退回模糊条目；普通物品无从退回。
		if (beeType == null) return;
		ForgeNetwork.sendToServer(new SetAeInputFilterEntryPayload(
				pos, Optional.of(beeType), Optional.empty(), isBlock, globalSlotIndex, OperationType.ADD));
		ghostSlots[pageSlotIndex].setEntry(beeType, isBlock);
	}

	/** 客户端指纹编码：世界未就绪、编码异常、空串或超长都返回 null 交由调用方回退。 */
	private static String encodeFingerprint(ItemStack stack) {
		if (Minecraft.getInstance().level == null) return null;
		try {
			String fingerprint = Ae2ItemFingerprint.encode(AEItemKey.of(stack),
					Minecraft.getInstance().level.registryAccess());
			return fingerprint.isBlank()
					|| fingerprint.length() > NetworkSecurityConstants.MAX_AE_ITEM_FINGERPRINT_LENGTH
					? null : fingerprint;
		} catch (RuntimeException error) {
			return null;
		}
	}

	/** Sends a REMOVE operation for the given page-local slot. */
	private void onSlotRemoved(int pageSlotIndex) {
		int globalSlotIndex = currentPage * AeInputConfigLayout.SLOTS_PER_PAGE + pageSlotIndex;
		ForgeNetwork.sendToServer(new SetAeInputFilterEntryPayload(
				pos, Optional.empty(), false, globalSlotIndex, OperationType.REMOVE));
	}

	/** Opens the MEK amount editor for one exact AE entry. */
	private void onSlotConfigureAmount(int pageSlotIndex) {
		Ae2InputFilter filter = getFilter();
		int globalSlotIndex = currentPage * AeInputConfigLayout.SLOTS_PER_PAGE + pageSlotIndex;
		if (filter == null || !filter.isDirectEntry(globalSlotIndex)) return;

		AEItemKey key = filter.getResolvedDirectKey(globalSlotIndex);
		EntryInfo info = filter.getEntryAt(globalSlotIndex);
		if (key == null && info != null && info.directFingerprint != null
				&& Minecraft.getInstance().level != null) {
			key = Ae2ItemFingerprint.decode(info.directFingerprint,
					Minecraft.getInstance().level.registryAccess());
			if (key != null) filter.resolveDirectKey(globalSlotIndex, key);
		}
		ItemStack icon = key == null ? ItemStack.EMPTY : key.toStack(1);
		gui().addWindow(new GuiAeInputAmountConfig(gui(), relativeX + 38, relativeY + 18,
				pos, globalSlotIndex, icon, filter.getDirectAmountAt(globalSlotIndex)));
	}

	/** Opens the global amount editor applied to all direct entries (no marker required). */
	private void onOpenGlobalAmount() {
		Ae2InputFilter filter = getFilter();
		long initial = 0L;
		if (filter != null) {
			for (int i = 0; i < filter.getCapacity(); i++) {
				if (filter.isDirectEntry(i)) {
					initial = filter.getDirectAmountAt(i);
					break;
				}
			}
		}
		gui().addWindow(new GuiAeInputAmountConfig(gui(), relativeX + 38, relativeY + 18,
				pos, ItemStack.EMPTY, initial));
	}

	/** Opens the explicit global network-stock reserve editor. */
	private void onOpenGlobalReserve() {		Ae2InputFilter filter = getFilter();
		if (filter == null) return;
		long initial = filter.getGlobalReserveAmount();
		gui().addWindow(new GuiAeInputAmountConfig(gui(), relativeX + 38, relativeY + 18,
				pos, ItemStack.EMPTY, initial, true));
	}

	/**
	 * Opens the smelt-input tag expression editor (whitelist / blacklist).
	 * <p>
	 * 只让出 4px 的层叠偏移：标签窗口比本窗口更高（内含定高标签滚动列表），
	 * 偏移越大越容易在最小界面缩放（240px 可用高度）下把底部的保存按钮顶出屏幕。
	 */
	private void onOpenTagFilter() {
		gui().addWindow(new GuiAeInputTagFilterConfig(gui(), relativeX + 14, relativeY + 4,
				pos, host.productivebeesgenesis$getAeTagFilter()));
	}

	/** Toggle the unlimited-provide marker for a direct AE2 entry. */
	private void onSlotToggleUnlimited(int pageSlotIndex) {
		int globalSlotIndex = currentPage * AeInputConfigLayout.SLOTS_PER_PAGE + pageSlotIndex;
		ForgeNetwork.sendToServer(new SetAeInputFilterEntryPayload(
				pos, Optional.empty(), false, globalSlotIndex, OperationType.TOGGLE_UNLIMITED));
	}

	private void onSlotToggleNetworkStock(int pageSlotIndex) {
		int globalSlotIndex = currentPage * AeInputConfigLayout.SLOTS_PER_PAGE + pageSlotIndex;
		ForgeNetwork.sendToServer(new SetAeInputFilterEntryPayload(
				pos, Optional.empty(), false, globalSlotIndex, OperationType.TOGGLE_NETWORK_STOCK));
	}

	/** Opens the per-entry reserve editor (Shift+right-click on the gear). */
	private void onSlotConfigureReserve(int pageSlotIndex) {
		Ae2InputFilter filter = getFilter();
		int globalSlotIndex = currentPage * AeInputConfigLayout.SLOTS_PER_PAGE + pageSlotIndex;
		if (filter == null || !filter.isDirectEntry(globalSlotIndex)) return;
		AEItemKey key = filter.getResolvedDirectKey(globalSlotIndex);
		ItemStack icon = key == null ? ItemStack.EMPTY : key.toStack(1);
		gui().addWindow(new GuiAeInputAmountConfig(gui(), relativeX + 38, relativeY + 18,
				pos, globalSlotIndex, icon, filter.getDirectReserveAmountAt(globalSlotIndex), true));
	}

	private void sendClear() {
		ForgeNetwork.sendToServer(new SetAeInputFilterEntryPayload(
				pos, Optional.empty(), false, 0, OperationType.CLEAR));
		currentPage = 0;
	}

	/** Routes ghost ingredients (e.g. JEI) to the marker slot under the cursor. */
	public boolean acceptGhostIngredient(ItemStack stack, double mouseX, double mouseY) {
		for (GhostItemWidget slot : ghostSlots) {
			if (slot.contains(mouseX, mouseY)) {
				slot.acceptGhostIngredient(stack);
				return true;
			}
		}
		return false;
	}

}
