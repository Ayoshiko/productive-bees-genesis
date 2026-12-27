package com.ayoshiko.productivebeesgenesis.client.screen.authoring;

import net.minecraft.client.Minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerFieldTypes;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerSelections;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerEggs;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.components.Renderable;
import com.ayoshiko.productivebeesgenesis.init.ModItems;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerFormLayout.Label;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerFormLayout.PositionedWidget;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerFormLayout.RecipeHeader;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.DesignerFormLayout.RowView;

/** 独立背包、固定操作区和按可见行实例化的连续滚动表单。 */
public abstract class DesignerFormScreen extends Screen {
	static final int BACKGROUND = 0xF21C2025;
	static int FOREGROUND = 0xFFE7E9EC;
	static int MUTED = 0xFFADB5BD;
	static int ACCENT = 0xFFE6BD50;
	final DesignerFormLayout formLayout = new DesignerFormLayout(this);
	protected final List<Row> rows = formLayout.rows;
	private final java.util.Set<String> collapsedGroups = new java.util.HashSet<>();
	private final java.util.Set<String> initializedGroups = new java.util.HashSet<>();
	private final java.util.Map<String, String> locationGroups = new java.util.HashMap<>();
	private String buildingGroup = "";
	protected int page;
	protected int left;
	protected int contentWidth;
	protected int contentTop = 76;
	protected String status = "";
	final DesignerGhostTargets ghosts = new DesignerGhostTargets(this);
	protected int frameLeft;
	protected int frameWidth;
	protected int frameTop;
	protected int frameHeight;
	private static final DesignerWindowLayout WINDOW = new DesignerWindowLayout();
	private final DesignerInventoryTray inventory = new DesignerInventoryTray();
	private Boolean inventoryOverride;
	private String inventoryPolicy = "inventory_auto";
	private DesignerDropdown popup;
	private boolean jeiDragging;
	private boolean scrollbarDragging;
	private double scrollbarOffset;
	protected int layoutWidth;
	protected int layoutHeight;
	private DesignerWindowLayout.Viewport viewport = new DesignerWindowLayout.Viewport(1, 1, 0, 0, 0, 0, new DesignerWindowLayout.Bounds(0, 0, 0, 0));
	private boolean returnButton;
	protected int titleWidth;
	final DesignerTransition transition = new DesignerTransition();
	private boolean rebuilding;
	private static boolean completingTransition;
	private final DesignerAutoScroll autoScroll = new DesignerAutoScroll();
	private int autoScrollStoppedButton = -1;
	private long lastScrollFrame;
	private String markedStatus = "";
	private int reservedStatusHeight;
	private final Map<String, Integer> locations = new LinkedHashMap<>();
	protected net.minecraft.client.gui.screens.Screen editorParent;
	private String locationScope = "";
	int highlightedSource = -1;
	boolean highlightedError;
	long highlightUntil;
	private final Map<String, DesignerMotionValue> tabIndicators = new LinkedHashMap<>();
	final DesignerOutputList outputs = new DesignerOutputList(this);
	private final DesignerFeedback feedback = new DesignerFeedback();

	protected DesignerFormScreen(Component title) {
		super(title);
	}

	static Component tr(String key) {
		return Component.translatable(key.startsWith("designer.") ? key : "designer." + key);
	}

	protected void begin() {
		autoScroll.stop();
		autoScrollStoppedButton = -1;
		DesignerPreferences.load();
		String policy = DesignerPreferences.text("inventory_visibility");
		if (!inventoryPolicy.equals(policy)) {
			inventoryOverride = null;
			inventoryPolicy = policy;
		}
		if (!inventoryVisible()) {
			inventory.release();
		}
		DesignerTheme.apply();
		font = DesignerFonts.body();
		if (!rebuilding) {
			transition.enter();
		}
		outputs.outputTransfer = null;
		clearWidgets();
		formLayout.rowViews.clear();
		formLayout.scrollingControls.clear();
		markedStatus = "";
		lastScrollFrame = 0;
		rows.clear();
		formLayout.groupStarts.clear();
		formLayout.groupSurfaces = List.of();
		locations.clear();
		locationGroups.clear();
		buildingGroup = "";
		highlightedSource = -1;
		highlightUntil = 0;
		highlightedError = false;
		locationScope = "";
		formLayout.recipeHeaders.clear();
		formLayout.labels.clear();
		formLayout.bands = List.of();
		formLayout.sections.clear();
		ghosts.targets.clear();
		popup = null;
		viewport = WINDOW.viewport(width, height, minecraft.getWindow().getGuiScale(),
				DesignerPreferences.number("ui_scale"), net.minecraftforge.fml.ModList.get().isLoaded("jei"), inventoryVisible());
		layoutWidth = viewport.layoutWidth();
		layoutHeight = viewport.layoutHeight();
		var bounds = viewport.contentBounds();
		frameLeft = bounds.left();
		frameTop = bounds.top();
		frameWidth = bounds.width();
		frameHeight = bounds.height();
		updateStatusHeight();
		left = frameLeft + 8;
		contentWidth = frameWidth - 24;
		contentTop = frameTop + 28;
		titleWidth = frameWidth - 201;
		if (inventoryVisible()) {
			inventory.layout(8, viewport.windowWidth() - 16, viewport.windowHeight());
		}
		returnButton = !(this instanceof BeeDesignerScreen);
		if (returnButton) {
			addRenderableWidget(new DesignerTheme.Icon(frameLeft + 6, frameTop + 5, DesignerTheme.Symbol.BACK, this::onClose));
			titleWidth -= 24;
		}
		Component inventoryAction = tr(inventoryVisible() ? "inventory_hide" : "inventory_show");
		DesignerStackButton inventoryToggle = addRenderableWidget(new DesignerStackButton(frameLeft + frameWidth - 129, frameTop + 4,
				22, new ItemStack(Items.CHEST), "", this::toggleInventory).square());
		inventoryToggle.setMessage(inventoryAction);
		inventoryToggle.setTooltip(Tooltip.create(inventoryAction.copy().append("\n").append(tr("inventory_toggle_help"))));
		inventoryToggle.setTooltipDelay((int) DesignerPreferences.number("tooltip_ms"));
		addRenderableWidget(new DesignerTheme.Icon(frameLeft + frameWidth - 104, frameTop + 5, DesignerTheme.Symbol.THEME, () -> {
			DesignerTheme.toggle();
			rebuild();
		}));
		addRenderableWidget(new DesignerTheme.Icon(frameLeft + frameWidth - 54, frameTop + 5, DesignerTheme.Symbol.SETTINGS,
				() -> leaveTo(() -> minecraft.setScreen(new DesignerSettingsScreen(this)))));
		addRenderableWidget(new DesignerTheme.Pin(frameLeft + frameWidth - 79, frameTop + 5, WINDOW.pinned(), () -> {
			WINDOW.togglePin();
			rebuild();
		}));
		addRenderableWidget(new DesignerTheme.Icon(frameLeft + frameWidth - 29, frameTop + 5, DesignerTheme.Symbol.CLOSE, this::closeWindow));
	}

	private void closeWindow() {
		if (!prepareWindowClose()) {
			return;
		}
		continueWindowClose();
	}

	protected final void continueWindowClose() {
		if (this instanceof BeeDesignerScreen) {
			onClose();
		} else if (editorParent instanceof DesignerFormScreen form) {
			form.closeWindow();
		} else {
			BeeDesignerClient.closeEditorWindow();
		}
	}

	protected boolean prepareWindowClose() {
		return true;
	}

	protected boolean showsInventory() {
		return false;
	}

	protected final boolean inventoryVisible() {
		if (inventoryOverride != null) {
			return inventoryOverride;
		}
		return switch (inventoryPolicy) {
			case "inventory_auto" -> showsInventory();
			case "inventory_always" -> true;
			case "inventory_never" -> false;
			default -> throw new IllegalStateException("Unknown inventory visibility policy: " + inventoryPolicy);
		};
	}

	private void toggleInventory() {
		inventoryOverride = !inventoryVisible();
		setFocused(null);
		rebuild();
	}

	protected void snapshotDraft(DesignerDraftSnapshot snapshot) {
	}

	protected String pendingDraftState() {
		return "";
	}

	protected final void resumePage(Runnable action) {
		leaveTo(() -> {
			minecraft.setScreen(this);
			action.run();
		});
	}

	protected Button button(int x, int y, int w, Component message, Runnable action) {
		int fitted = Math.max(10, w);
		if (y != footerY() && w > 160) {
			fitted = Math.min(w, Math.max(72, font.width(message) + 18));
		}
		if (y == footerY() && x + w >= left + contentWidth - 2) {
			x += w - fitted;
		}
		Button button = addRenderableWidget(new DesignerTheme.Action(x, y, fitted, message, action));
		if (!formLayout.creatingRows && y == footerY()) {
			fitFooter(button);
		}
		if (font.width(message) > w - 10) {
			button.setTooltip(Tooltip.create(message));
		}
		return button;
	}

	@Override
	protected <T extends GuiEventListener & Renderable & NarratableEntry> T addRenderableWidget(T widget) {
		return formLayout.creatingRows ? super.addWidget(widget) : super.addRenderableWidget(widget);
	}

	DesignerSlider slider(int x, int y, int w, double value, java.util.function.DoubleFunction<Component> label, java.util.function.DoubleConsumer changed) {
		return addRenderableWidget(new DesignerSlider(x, y, w, value, label, changed));
	}

	protected Button primaryButton(int x, int y, int w, Component message, Runnable action) {
		Button button = addRenderableWidget(new DesignerTheme.Action(x, y, Math.max(20, w), message, action).primary());
		if (!formLayout.creatingRows && y == footerY()) {
			fitFooter(button);
		}
		return button;
	}

	private void fitFooter(Button button) {
		button.setHeight(footerHeight());
		for (var child : children()) {
			if (child instanceof Button other && other != button && other.getY() == footerY()
					&& !formLayout.scrollingControls.contains(other)
					&& button.getX() < (other.getX() + other.getWidth()) + 6 && (button.getX() + button.getWidth()) + 6 > other.getX()) {
				if (button.getX() >= other.getX()) {
					other.setWidth(Math.max(16, button.getX() - other.getX() - 6));
				} else {
					button.setWidth(Math.max(16, other.getX() - button.getX() - 6));
				}
			}
		}
	}

	protected final void leaveTo(Runnable action) {
		autoScroll.stop();
		if (minecraft != null && minecraft.screen != this) {
			if (minecraft.screen instanceof DesignerFormScreen current) {
				current.leaveTo(action);
			} else {
				action.run();
			}
			return;
		}
		transition.leave(() -> {
			completingTransition = true;
			try {
				action.run();
			} finally {
				completingTransition = false;
			}
		});
	}

	static void opening(net.minecraftforge.client.event.ScreenEvent.Opening event) {
		if (completingTransition || !DesignerPreferences.animate()
				|| !(event.getCurrentScreen() instanceof DesignerFormScreen current)
				|| event.getNewScreen() != null && !(event.getNewScreen() instanceof DesignerFormScreen)
				|| event.getCurrentScreen() == event.getNewScreen()) {
			return;
		}
		var mc = net.minecraft.client.Minecraft.getInstance();
		if (mc.player == null || mc.level == null || mc.getConnection() == null) {
			return;
		}
		Screen next = event.getNewScreen();
		event.setCanceled(true);
		current.leaveTo(() -> {
			if (mc.screen == current && mc.player != null && mc.level != null) {
				mc.setScreen(next);
			}
		});
	}

	protected final void animatePage() {
		animatePage(1);
	}

	protected final void animatePage(int direction) {
		autoScroll.stop();
		formLayout.scroll.jump(0);
		formLayout.realizeRows();
		transition.enter(direction);
	}

	final void advanceTransition() {
		if (!minecraft.isWindowActive() || minecraft.getOverlay() != null) {
			autoScroll.stop();
		}
		transition.tick();
	}

	protected final int tabs(int x, int y, int available, String current, String[] values, Predicate<String> enabled,
			Consumer<String> selected) {
		int[] cells = java.util.Arrays.stream(values).mapToInt(value -> Math.max(36, font.width(navigationLabel(value)) + 16)).toArray();
		int required = java.util.Arrays.stream(cells).sum() + (values.length - 1) * 3;
		if (values.length > 3 && DesignerPreferences.text("navigation_layout").equals("menus")) {
			dropdown(x, y, available, current, values, enabled, selected);
			return y + 24;
		}
		if (required > available) {
			if (values.length <= 3) {
				dropdown(x, y, available, current, values, enabled, selected);
				return y + 24;
			}
			int currentIndex = Math.max(0, java.util.Arrays.asList(values).indexOf(current));
			List<Integer> visible = new ArrayList<>();
			int budget = available - 31;
			int[] priority = new int[]{currentIndex, 0, currentIndex - 1, currentIndex + 1, 1, 2, 3, 4, 5, 6, 7};
			for (int index : priority) {
				if (index >= 0 && index < values.length && !visible.contains(index)
						&& cells[index] + (visible.isEmpty() ? 0 : 3) <= budget) {
					budget -= cells[index] + (visible.isEmpty() ? 0 : 3);
					visible.add(index);
				}
			}
			if (visible.isEmpty() || !visible.contains(currentIndex)) {
				dropdown(x, y, available, current, values, enabled, selected);
				return y + 24;
			}
			visible.sort(Integer::compareTo);
			String[] direct = visible.stream().map(index -> values[index]).toArray(String[]::new);
			String[] overflow = java.util.stream.IntStream.range(0, values.length).filter(index -> !visible.contains(index))
					.mapToObj(index -> values[index]).toArray(String[]::new);
			int directWidth = available - 31;
			renderTabs(x, y, directWidth, current, direct, enabled, selected);
			menu(x + directWidth + 5, y, 26, "more_pages", overflow, enabled, selected);
			return y + 24;
		}
		renderTabs(x, y, available, current, values, enabled, selected);
		return y + 24;
	}

	private void renderTabs(int x, int y, int available, String current, String[] values, Predicate<String> enabled,
			Consumer<String> selected) {
		int[] cells = java.util.Arrays.stream(values).mapToInt(value -> Math.max(36, font.width(navigationLabel(value)) + 16)).toArray();
		int spare = Math.max(0, available - java.util.Arrays.stream(cells).sum() - (values.length - 1) * 3);
		for (int index = 0; index < cells.length; index++) {
			cells[index] += spare / cells.length + (index < spare % cells.length ? 1 : 0);
		}
		int currentIndex = Math.max(0, java.util.Arrays.asList(values).indexOf(current));
		String indicatorKey = locationScope + "|" + String.join(",", values);
		DesignerMotionValue indicator = indicator(indicatorKey, currentIndex);
		addRenderableWidget(new DesignerTabIndicator(x, y, cells, currentIndex, indicator));
		int offset = 0;
		for (int index = 0; index < values.length; index++) {
			String value = values[index];
			Component label = navigationLabel(value);
			int nextIndex = index;
			addRenderableWidget(new DesignerTheme.Tab(x + offset, y, cells[index], label,
					value.equals(current), () -> {
					if (value.equals(current)) {
						return;
					}
					selected.accept(value);
					if (minecraft.screen == this && nextIndex != currentIndex) {
						transition.enter(Integer.compare(nextIndex, currentIndex));
					}
				})).active = enabled.test(value);
			offset += cells[index] + 3;
		}
	}

	protected final void selection(int x, int y, int width, String current, String[] values, Consumer<String> selected) {
		int[] cells = Arrays.stream(values).mapToInt(value -> Math.max(28, font.width(selectionLabel(value)) + 16)).toArray();
		if (values.length < 2 || values.length > 6 || !java.util.Arrays.asList(values).contains(current)
					|| Arrays.stream(cells).sum() + (values.length - 1) * 3 > width) {
			dropdown(x, y, width, current, values, value -> {
				if (!value.equals(current)) {
					selected.accept(value);
				}
			});
			return;
		}
		String key = "choice|" + locationScope + "|" + x + "/" + y + "|" + String.join(",", values);
		segmented(x, y, current, values, cells, key, selected);
	}

	private void segmented(int x, int y, String current, String[] values, int[] cells, String key, Consumer<String> selected) {
		int currentIndex = Arrays.asList(values).indexOf(current);
		DesignerMotionValue indicator = indicator(key, currentIndex);
		addRenderableWidget(new DesignerTabIndicator(x, y, cells, currentIndex, indicator));
		int offset = 0;
		for (int index = 0; index < values.length; index++) {
			String value = values[index];
			addRenderableWidget(new DesignerTheme.Tab(x + offset, y, cells[index], selectionLabel(value),
					value.equals(current), () -> {
						if (value.equals(current)) {
							return;
						}
						selected.accept(value);
						if (minecraft.screen == this) {
							rebuild();
						}
					})).setTooltip(Tooltip.create(option(value)));
			offset += cells[index] + 3;
		}
	}

	private static Component selectionLabel(String value) {
		return value.equals("random") ? tr("option.random_short") : option(value);
	}

	private DesignerMotionValue indicator(String key, int currentIndex) {
		if (!tabIndicators.containsKey(key) && tabIndicators.size() >= 64) {
			tabIndicators.remove(tabIndicators.keySet().iterator().next());
		}
		return tabIndicators.computeIfAbsent(key, ignored -> {
			DesignerMotionValue value = new DesignerMotionValue();
			value.snap(currentIndex);
			return value;
		});
	}

	private static Component navigationLabel(String value) {
		return net.minecraft.locale.Language.getInstance().has("designer.tab." + value) ? tr("tab." + value) : option(value);
	}

	protected Button beeButton(int x, int y, int w, String id, Runnable action) {
		return addRenderableWidget(new DesignerBeeButton(x, y, w, id, action));
	}

	protected Button stackButton(int x, int y, int w, ItemStack stack, String fallback, Runnable action) {
		return addRenderableWidget(new DesignerStackButton(x, y, w, stack, fallback, action).fitted());
	}

	protected EditBox searchField(int y, String query, Consumer<String> changed) {
		return searchField(y, contentWidth, query, changed);
	}

	protected EditBox searchField(int y, int w, String query, Consumer<String> changed) {
		EditBox search = new DesignerTheme.Input(font, left + 4, y + 5, w - 8, 20, tr("search"));
		search.setMaxLength(128);
		search.setHint(tr("search"));
		search.setTooltip(Tooltip.create(tr("search_pinyin_help")));
		search.setValue(query);
		search.setResponder(changed);
		return addRenderableWidget(search);
	}

	final boolean invalidField(String label, JsonObject object, String key, String expected) {
		var value = object.get(key);
		if (BeeDesignerFieldTypes.matches(value, expected)
				|| expected.equals("number") && value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
			return false;
		}
		String raw = value.toString();
		String error = "designer.error.field_type|" + key + "|" + expected;
		rows.add(new Row(label, (x, y, w) -> {
			Button repair = button(x, y, w, Component.literal(raw).withStyle(style -> style.withColor(DesignerTheme.colors().error())),
					() -> minecraft.setScreen(new DesignerJsonScreen(this, object, tr(label).getString())));
			repair.setTooltip(Tooltip.create(statusMessage(error).copy().append("\n" + raw).append("\n").append(tr("edit_json"))));
		}));
		return true;
	}

	protected void text(String label, String value, Consumer<String> changed) {
		rows.add(new Row(label, (x, y, w) -> {
			EditBox field = new DesignerTheme.Input(font, x + 4, y + 5, w - 8, 20, tr(label));
			field.setMaxLength(4096);
			field.setValue(value);
			if (label.equals("name_zh") || label.equals("name_en")) {
				field.setHint(tr("inherit_name"));
			}
			field.setResponder(changed);
			addRenderableWidget(field);
		}));
	}

	protected void field(String label, JsonObject object, String key, String fallback) {
		field(label, object, key, fallback, () -> {});
	}

	protected void field(String label, JsonObject object, String key, String fallback, Runnable changed) {
		anchor(key);
		if (invalidField(label, object, key, "string")) {
			return;
		}
		if (key.endsWith("Color")) {
			rows.add(new Row(label, (x, y, w) -> {
				String color = com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument.text(object, key, fallback);
				addRenderableWidget(new DesignerTheme.Swatch(x, y, 34,
						() -> com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument.text(object, key, fallback),
						() -> minecraft.setScreen(new DesignerColorScreen(this, object, key))))
						.setTooltip(Tooltip.create(tr(label)));
				EditBox input = new DesignerTheme.Input(font, x + 44, y + 5, w - 48, 20, tr(label));
				input.setValue(color);
				input.setMaxLength(7);
				input.setResponder(value -> {
					object.addProperty(key, value);
					((DesignerTheme.Input) input).invalid(!value.matches("#[0-9a-fA-F]{6}"));
					changed.run();
				});
				addRenderableWidget(input);
			}));
			return;
		}
		text(label, com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument.text(object, key, fallback), value -> {
			if (value.isBlank() && fallback.isEmpty()) {
				object.remove(key);
			} else {
				object.addProperty(key, value);
			}
			changed.run();
		});
	}

	protected void number(String label, JsonObject object, String key, String fallback) {
		number(label, object, key, fallback, DesignerNumberRange.forField(label, key));
	}

	protected void number(String label, JsonObject object, String key, String fallback, DesignerNumberRange range) {
		number(label, object, key, fallback, range, value -> {});
	}

	protected void number(String label, JsonObject object, String key, String fallback, DesignerNumberRange range, Consumer<String> changed) {
		anchor(key);
		if (invalidField(label, object, key, "number")) {
			return;
		}
		boolean compact = key.equals("min") || key.equals("max") || key.toLowerCase(java.util.Locale.ROOT).contains("chance")
				|| label.equals("fluid_amount") || label.equals("processing_time") || label.equals("machine_amount")
				|| label.equals("machine_processing_time") || label.equals("machine_eu") || label.equals("machine_priority")
				|| key.equals("size") || key.equals("pollinatedSize") || key.equals("speed") || key.equals("attack")
				|| key.equals("breedingItemCount");
		rows.add(new Row(label, (x, y, w) -> {
			int controlWidth = Math.min(w, 160);
			EditBox input = new DesignerTheme.Input(font, x + 28, y + 5, Math.max(20, controlWidth - 56), 20, tr(label));
			((DesignerTheme.Input) input).bind(object, key);
			input.setValue(com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument.text(object, key, fallback));
			input.setTooltip(Tooltip.create(range.description()));
			((DesignerTheme.Input) input).invalid(!range.valid(input.getValue()));
			if (!compact) {
				formLayout.labels.add(new Label(range.description(), x + 4, y + 22, Math.max(1, w - 8), 1, true));
			}
			input.setResponder(value -> {
				try {
					object.addProperty(key, new java.math.BigDecimal(value));
					((DesignerTheme.Input) input).invalid(!range.valid(value));
				} catch (NumberFormatException exception) {
					object.addProperty(key, value);
					((DesignerTheme.Input) input).invalid(true);
				}
				changed.accept(value);
			});
			addRenderableWidget(input);
			for (int sign : new int[]{-1, 1}) {
				button(sign < 0 ? x : x + controlWidth - 20, y, 20, Component.literal(sign < 0 ? "−" : "+"), () -> {
					try {
						java.math.BigDecimal step = hasShiftDown() && !range.integer() ? new java.math.BigDecimal("0.1") : java.math.BigDecimal.ONE;
						var candidate = new java.math.BigDecimal(input.getValue()).add(step.multiply(java.math.BigDecimal.valueOf(sign)));
						input.setValue(range.clamp(candidate).stripTrailingZeros().toPlainString());
					} catch (NumberFormatException exception) {
						status = "designer.error.number";
					}
				});
			}
		}, compact ? 24 : 36, false, 124));
	}

	protected void toggle(String label, JsonObject object, String key, boolean fallback) {
		anchor(key);
		if (invalidField(label, object, key, "boolean")) {
			return;
		}
		rows.add(new Row(label, (x, y, w) -> {
			boolean value = object.has(key) ? object.get(key).getAsBoolean() : fallback;
			DesignerTheme.Switch control = addRenderableWidget(new DesignerTheme.Switch(x, y, Math.min(w, 74), value, () -> {
				boolean current = object.has(key) ? object.get(key).getAsBoolean() : fallback;
				object.addProperty(key, !current);
			}));
			control.setTooltip(Tooltip.create(tr(label)));
		}, 20, false, 74));
	}

	protected void choice(String label, JsonObject object, String key, String fallback, String... values) {
		choice(label, object, key, fallback, () -> {}, values);
	}

	protected void choice(String label, JsonObject object, String key, String fallback, Runnable changed, String... values) {
		anchor(key);
		if (invalidField(label, object, key, "string")) {
			return;
		}
		rows.add(new Row(label, (x, y, w) -> {
			String selected = com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument.text(object, key, fallback);
			dropdown(x, y, w, selected, values, value -> {
				if (!value.equals(selected)) {
					object.addProperty(key, value);
					changed.run();
				}
			});
		}));
	}

	void gene(String label, JsonObject definition, String key, String... values) {
		anchor("attributes/" + key);
		if (invalidField(label, definition, "attributes", "object")) {
			return;
		}
		String[] choices = new String[values.length + 1];
		choices[0] = "random";
		System.arraycopy(values, 0, choices, 1, values.length);
		JsonObject genes = definition.has("attributes") ? definition.getAsJsonObject("attributes") : new JsonObject();
		String current = BeeDesignerDocument.text(genes, key, "random");
		if (!java.util.Arrays.asList(choices).contains(current)) {
			choices = java.util.Arrays.copyOf(choices, choices.length + 1);
			choices[choices.length - 1] = current;
		}
		Consumer<String> select = value -> {
			if (value.equals(current)) {
				return;
			}
			if (value.equals("random")) {
				if (definition.has("attributes")) {
					definition.getAsJsonObject("attributes").remove(key);
				}
			} else {
				BeeDesignerDocument.object(definition, "attributes").addProperty(key, value);
			}
		};
		String[] options = choices;
		if (!DesignerPreferences.text("gene_layout").equals("buttons")) {
			rows.add(new Row(label, (x, y, w) -> dropdown(x, y, w, current, options, select)));
			return;
		}
		int minimum = Arrays.stream(options).mapToInt(value -> Math.max(28, font.width(selectionLabel(value)) + 16)).sum()
				+ (options.length - 1) * 3;
		Row inline = new Row(label, (x, y, w) -> geneSegments(x, y, w, current, options, key, select), 20, false, minimum);
		if (minimum <= 360 && (!DesignerFormLayout.stacked(inline, contentWidth) || minimum <= contentWidth - 4)) {
			rows.add(inline.flow(font.width(tr(label)) + minimum + 14));
			return;
		}
		List<GeneChoice> choicesByRow = geneChoices(options, contentWidth - 12);
		int height = 16 + (choicesByRow.get(choicesByRow.size() - 1).row() + 1) * 23;
		rows.add(new Row("", (x, y, w) -> {
			formLayout.labels.add(new Label(tr(label), x + 6, y + 2, w - 12, 1, true));
			geneSegments(x + 6, y + 16, w - 12, current, options, key, select);
		}, height, true));
	}

	private void geneSegments(int x, int y, int width, String current, String[] values, String field, Consumer<String> selected) {
		List<GeneChoice> choices = geneChoices(values, width);
		for (int row = 0; row <= choices.get(choices.size() - 1).row(); row++) {
			List<GeneChoice> line = new ArrayList<>();
			for (GeneChoice choice : choices) {
				if (choice.row() == row) {
					line.add(choice);
				}
			}
			String[] options = line.stream().map(GeneChoice::value).toArray(String[]::new);
			int[] cells = line.stream().mapToInt(GeneChoice::width).toArray();
			segmented(x, y + row * 23, current, options, cells, "gene|" + locationScope + "|" + field + "|" + row, selected);
		}
	}

	private List<GeneChoice> geneChoices(String[] values, int width) {
		List<GeneChoice> choices = new ArrayList<>();
		int x = 0;
		int row = 0;
		for (String value : values) {
			int size = Math.min(Math.max(1, width), Math.max(28, font.width(selectionLabel(value)) + 16));
			if (x > 0 && x + size > width) {
				x = 0;
				row++;
			}
			choices.add(new GeneChoice(value, row, size));
			x += size + 3;
		}
		return choices;
	}

	private record GeneChoice(String value, int row, int width) {}

	protected Button dropdown(int x, int y, int w, String current, String[] values, Consumer<String> selected) {
		return dropdown(x, y, w, current, values, value -> true, selected);
	}

	protected Button dropdown(int x, int y, int w, String current, String[] values, Predicate<String> enabled, Consumer<String> selected) {
		Button control = addRenderableWidget(new DesignerDropdown.Control(x, y, w, option(current), anchor -> {
			openOptions(anchor, current, values, enabled, selected);
		}));
		control.setTooltip(Tooltip.create(option(current)));
		return control;
	}

	protected final Button namedMenu(int x, int y, int width, String label, String[] values, Predicate<String> enabled,
			Consumer<String> selected) {
		Button control = addRenderableWidget(new DesignerDropdown.Control(x, y, width, tr(label),
				anchor -> openOptions(anchor, values[0], values, enabled, selected)));
		control.setTooltip(Tooltip.create(tr(label)));
		return control;
	}

	protected final Button menu(int x, int y, int width, String label, String[] values, Predicate<String> enabled,
			Consumer<String> selected) {
		Button control = addRenderableWidget(new DesignerTheme.Action(x, y, width, Component.literal("⋯"), anchor ->
				openOptions(anchor, values[0], values, enabled, selected)));
		control.setTooltip(Tooltip.create(tr(label)));
		return control;
	}

	private void openOptions(Button anchor, String current, String[] values, Predicate<String> enabled, Consumer<String> selected) {
		formLayout.scroll.stop();
		popup = new DesignerDropdown(anchor.getX(), anchor.getY(), anchor.getWidth(), current, values, enabled, value -> {
			popup = null;
			selected.accept(value);
			if (minecraft.screen == this) {
				rebuild();
			}
		}, new Rect2i(frameLeft + 4, frameTop + 4, frameWidth - 8, frameHeight - 8));
	}

	static Component option(String value) {
		if (value.equals("weather_tolerance.rain") || value.equals("weather_tolerance.none") || value.equals("weather_tolerance.any")) {
			return tr("option." + value);
		}
		String gene = "gui.productivebeesgenesis.bee_tooltip." + value;
        if (net.minecraft.locale.Language.getInstance().has(gene)) {
            return Component.translatable(gene);
        }
        gene = "productivebees.information.attribute." + value;
        if (net.minecraft.locale.Language.getInstance().has(gene)) {
            return Component.translatable(gene);
        }
		String key = "designer.option." + value;
		if (net.minecraft.locale.Language.getInstance().has(key)) {
			return Component.translatable(key);
		}
		key = "designer.tab." + value;
		if (net.minecraft.locale.Language.getInstance().has(key)) {
			return Component.translatable(key);
		}
		key = "designer." + value;
		return net.minecraft.locale.Language.getInstance().has(key) ? Component.translatable(key) : Component.translatable(value);
	}

	protected void item(String label, JsonObject object, String key, String fallback) {
		anchor(key);
		if (invalidField(label, object, key, "string")) {
			return;
		}
		rows.add(new Row(label, (x, y, w) -> {
			String id = com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument.text(object, key, fallback);
			com.google.gson.JsonObject item = new com.google.gson.JsonObject();
			item.addProperty("id", id);
			Consumer<ItemStack> chosen = stack -> {
				object.addProperty(key, BeeDesignerSelections.plainItemId(stack));
			};
			virtualItem(x, y, w, DesignerStackButton.decode(item), id, chosen);
		}));
	}

	protected void bee(String label, JsonObject object, String key, String fallback) {
		anchor(key);
		rows.add(new Row(label, (x, y, w) -> {
			String id = com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument.text(object, key, fallback);
			beeButton(x, y, Math.max(30, w - 28), id, () -> minecraft.setScreen(
					new DesignerBeePicker(this, value -> object.addProperty(key, value))));
			button(x + w - 24, y, 24, Component.literal("ID"), () -> minecraft.setScreen(
					new DesignerChoiceScreen(this, id, value -> object.addProperty(key, value))))
					.setTooltip(Tooltip.create(tr("edit_bee_id")));
			ghost(x, y, Math.max(30, w - 28), value -> value instanceof ItemStack, value -> {
				var selected = BeeDesignerEggs.bee((ItemStack) value);
				if (selected == null) {
					throw new IllegalArgumentException("designer.error.invalid_bee_egg");
				}
				object.addProperty(key, selected.toString());
			});
		}));
	}

	void blockFlower(JsonObject definition) {
		anchor("flowerBlock");
		rows.add(new Row("flower", (x, y, w) -> {
			String id = com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument.text(definition, "flowerBlock", "");
			var key = net.minecraft.resources.ResourceLocation.tryParse(id);
			var block = key == null ? net.minecraft.world.level.block.Blocks.AIR : net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(key);
			addRenderableWidget(new DesignerStackButton(x, y, w, new ItemStack(block), id, () -> minecraft.setScreen(
					DesignerResourcePicker.open(this, "block", value -> BeeDesignerSelections.flower(definition, value, true, minecraft.level.registryAccess())))));
			ghost(x, y, w, value -> value instanceof ItemStack, value -> BeeDesignerSelections.flower(definition,
					selection(value), true, minecraft.level.registryAccess()));
		}));
	}

	protected void finishRows() {
		formLayout.finishRows();
		addRenderableOnly(formLayout::renderRows);
	}

	void removeRowWidget(GuiEventListener widget) {
		removeWidget(widget);
	}

	protected final boolean isLeaving() {
		return transition.leaving();
	}

	static Component fieldHelp(String key) {
		String translation = "designer.field_help." + key;
		return net.minecraft.locale.Language.getInstance().has(translation) ? Component.translatable(translation) : null;
	}

	private int maxScrollRow() {
		return formLayout.scroll.maximum() > 0 ? formLayout.bandAtPixel(formLayout.scroll.maximum()) + 1 : 0;
	}

	protected boolean usesRowScrollbar() {
		return true;
	}

	protected final double scrollFraction() {
		return formLayout.scroll.maximum() <= 0 ? 0 : formLayout.scroll.position() / formLayout.scroll.maximum();
	}

	protected final double scrollOffset() {
		return formLayout.scroll.position();
	}

	protected DesignerScroll autoScrollAt(double x, double y) {
		if (x < left || x >= left + contentWidth + 10 || y < contentTop || y >= editorBottom()) {
			return null;
		}
		for (var child : children()) {
			if (child instanceof DesignerCodeEditor editor && editor.active && editor.isMouseOver(x, y)) {
				return editor.autoScroll();
			}
		}
		return usesRowScrollbar() ? formLayout.scroll : null;
	}

	protected final int rowOffset(int source) {
		return formLayout.bandOffsets[formLayout.bandAt(source)];
	}

	protected final double contentOffsetX() {
		return transition.contentOffsetX();
	}

	protected final void scrollToFraction(double fraction) {
		formLayout.scroll.jump(Math.max(0, Math.min(1, fraction)) * formLayout.scroll.maximum());
		formLayout.realizeRows();
	}

	protected final void pagination(int current, int total, boolean catalog, Runnable previous, Runnable next) {
		int x = catalog ? left + contentWidth - 112 : left;
		int y = footerY();
		button(x, y, 20, Component.literal("‹"), previous).active = current > 0;
		button(x + 24, y, 20, Component.literal("›"), next).active = current + 1 < total;
		formLayout.labels.add(new Label(Component.literal((current + 1) + "/" + total), x + 48, y + 6, 58));
	}

	protected final boolean compactHeight() {
		return frameHeight < 192;
	}

	protected final int editorBottom() {
		return footerY() - statusHeight() - 6;
	}

	private int statusHeight() {
		return reservedStatusHeight;
	}

	private void updateStatusHeight() {
		if (status.isBlank() || DesignerFeedback.transientStatus(status)) {
			reservedStatusHeight = idleStatus().getString().isBlank() ? 0 : 14;
		} else {
			reservedStatusHeight = frameHeight >= 200 ? 24 : 14;
		}
	}

	protected Component idleStatus() {
		return Component.empty();
	}

	protected Component statusTooltip(Component message) {
		return message;
	}

	protected boolean statusClicked() {
		return false;
	}

	private boolean overStatus(double x, double y, Component message) {
		int statusY = footerY() - statusHeight() - 3;
		int width = status.isBlank() ? Math.min(frameWidth - 16, font.width(message) + 26) : frameWidth - 12;
		int start = frameLeft + (status.isBlank() ? 8 : 6);
		return !message.getString().isBlank() && x >= start && x < start + width && y >= statusY && y < statusY + statusHeight();
	}

	protected final int footerY() {
		return frameTop + frameHeight - footerHeight() - 3;
	}

	private int footerHeight() {
		return frameHeight < 180 ? 22 : Math.max(24, Math.min(28, frameHeight / 14));
	}

	protected void rebuild() {
		EditBox focused = getFocused() instanceof EditBox input ? input : null;
		Component message = focused == null ? Component.empty() : focused.getMessage();
		String value = focused == null ? "" : focused.getValue();
		int cursor = focused == null ? 0 : focused.getCursorPosition();
		DesignerTheme.Input.State inputState = focused instanceof DesignerTheme.Input prior ? prior.state() : null;
		formLayout.restoredSource = page < formLayout.bands.size() ? formLayout.bands.get(page).source() : -1;
		formLayout.restoredWidth = contentWidth;
		setFocused(null);
		rebuilding = true;
		try {
			init();
		} finally {
			rebuilding = false;
		}
		if (focused != null) {
			for (var child : children()) {
				boolean sameField = focused instanceof DesignerTheme.Input prior && prior.bound()
						? child instanceof DesignerTheme.Input candidate && prior.sameField(candidate)
						: child instanceof EditBox unbound && unbound.getMessage().equals(message) && unbound.getValue().equals(value);
				if (child instanceof EditBox input && sameField) {
					setFocused(input);
					input.setCursorPosition(Math.min(cursor, input.getValue().length()));
					if (input instanceof DesignerTheme.Input target && inputState != null) {
						target.restore(inputState);
					} else {
						input.setHighlightPos(input.getCursorPosition());
					}
					break;
				}
			}
		}
	}

	@Override
	protected void repositionElements() {
		WINDOW.release();
		rebuild();
	}

	/** 同一目录的分页数据刷新保留中键会话；几何变化仍按普通重建取消。 */
	protected final void refreshScrollingRows() {
		boolean resume = autoScroll.targets(formLayout.scroll);
		double x = autoScroll.originX();
		double y = autoScroll.originY();
		Rect2i previousViewport = new Rect2i(left, contentTop, contentWidth, editorBottom() - contentTop);
		float scale = viewport.uiScale();
		rebuild();
		if (resume && scale == viewport.uiScale() && previousViewport.getX() == left && previousViewport.getY() == contentTop
				&& previousViewport.getWidth() == contentWidth && previousViewport.getHeight() == editorBottom() - contentTop) {
			autoScroll.start(formLayout.scroll, x, y);
		}
	}

	@Override
	public final void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		long now = System.nanoTime();
		if (feedback.observe(status, net.minecraft.Util.getMillis())) {
			status = "";
		}
		updateStatusHeight();
		formLayout.scroll.extent(formLayout.bandOffsets[formLayout.bandOffsets.length - 1], Math.max(1, editorBottom() - contentTop));
		if (autoScroll.active()) {
			if (!minecraft.isWindowActive() || minecraft.screen != this || popup != null || transition.leaving()) {
				autoScroll.stop();
			} else {
				autoScroll.advance(mouseY / viewport.uiScale(), lastScrollFrame == 0 ? 0 : (now - lastScrollFrame) / 1_000_000_000.0);
			}
		}
		if (outputs.outputTransfer != null && lastScrollFrame != 0 && mouseX / viewport.uiScale() >= left && mouseX / viewport.uiScale() < left + contentWidth) {
			double y = mouseY / viewport.uiScale();
			int direction = 0;
			if (y < contentTop + 18) {
				direction = -1;
			} else if (y > editorBottom() - 18) {
				direction = 1;
			}
			formLayout.scroll.by(direction * Math.min(0.05, (now - lastScrollFrame) / 1_000_000_000.0) * 180);
		}
		if (lastScrollFrame != 0 && popup == null && !scrollbarDragging && !transition.leaving()) {
			formLayout.scroll.advance((now - lastScrollFrame) / 1_000_000_000.0, DesignerPreferences.animate());
			formLayout.realizeRows();
		}
		lastScrollFrame = now;
		graphics.flush();
		// Forge 1.20.1 does not clear the previous menu when no level is being rendered.
		if (minecraft.level == null) {
			super.renderBackground(graphics);
		}
		graphics.pose().pushPose();
		graphics.pose().scale(viewport.uiScale(), viewport.uiScale(), 1);
		try {
			// Screen.render in 1.20.1 only draws the registered widgets.
			renderBackground(graphics);
			renderContent(graphics, (int) (mouseX / viewport.uiScale()), (int) (mouseY / viewport.uiScale()), partialTick);
			if (autoScroll.active()) {
				DesignerTheme.autoScrollMarker(graphics, (int) Math.round(autoScroll.originX()),
						(int) Math.round(autoScroll.originY()), autoScroll.direction());
			}
			DesignerTutorialScreen guide = DesignerTutorialScreen.current(this);
			if (guide != null && !jeiDragging) {
				guide.render(this, graphics, (int) (mouseX / viewport.uiScale()), (int) (mouseY / viewport.uiScale()));
			}
		} finally {
			graphics.flush();
			graphics.pose().popPose();
		}
	}

	protected Component compactTitle() {
		return title;
	}

	protected void renderContent(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		super.render(graphics, mouseX, mouseY, partialTick);
		var titleFont = DesignerFonts.title();
		int titleX = frameLeft + (returnButton ? 54 : 28);
		boolean shortened = titleFont.width(title) > titleWidth;
		String heading = (shortened ? compactTitle() : title).getString();
		if (titleFont.width(heading) > titleWidth) {
			heading = titleFont.plainSubstrByWidth(heading, Math.max(0, titleWidth - titleFont.width("…"))) + "…";
		}
		graphics.drawString(titleFont, heading, titleX, frameTop + 9, FOREGROUND, false);
		for (Label label : formLayout.labels) {
			if (label.scrolling) {
				continue;
			}
			if (!label.text.getString().equals("designer.")) {
				var lines = label.lines;
				for (int index = 0; index < Math.min(label.maxLines, lines.size()); index++) {
					graphics.drawString(font, lines.get(index), label.x, label.y + index * 10, MUTED, false);
				}
				if (mouseX >= label.x && mouseX < label.x + label.width && mouseY >= label.y - 3 && mouseY < label.y + 12
						&& font.width(label.text) > label.width) {
					graphics.renderTooltip(font, font.split(label.text, Math.min(300, layoutWidth - 30)), mouseX, mouseY);
				}
			}
		}
		for (var widget : children()) {
			if (outputs.outputTransfer == null && widget instanceof DesignerStackButton stack && stack.isHovered() && visibleControl(stack, mouseY)) {
				stack.renderDetails(graphics, mouseX, mouseY);
			} else if (widget instanceof DesignerMachineEntryButton entry && entry.isHovered() && visibleControl(entry, mouseY)) {
				entry.renderDetails(graphics, mouseX, mouseY);
			}
		}
		float inventoryScale = viewport.geometryScale() / viewport.uiScale();
		if (inventoryVisible()) {
			graphics.pose().pushPose();
			graphics.pose().scale(inventoryScale, inventoryScale, 1);
			inventory.render(graphics, (int) (mouseX / inventoryScale), (int) (mouseY / inventoryScale));
			graphics.pose().popPose();
		}
		int maximum = maxScrollRow();
		if (maximum > 0 && usesRowScrollbar()) {
			Rect2i thumb = scrollThumb();
			DesignerTheme.scrollbar(graphics, left + contentWidth + 2, contentTop, 7, editorBottom() - contentTop,
					thumb.getY(), thumb.getHeight(), scrollbarDragging || mouseX >= left + contentWidth && mouseX < left + contentWidth + 10);
		}
		Component message = status.isBlank() ? idleStatus() : statusMessage(status);
		if (!message.getString().isBlank()) {
			int statusY = footerY() - statusHeight() - 3;
			if (status.isBlank()) {
				DesignerTheme.badge(graphics, message, frameLeft + 8, statusY,
						Math.min(frameWidth - 16, font.width(message) + 26), false);
			} else {
				DesignerTheme.panel(graphics, "card", frameLeft + 6, statusY, frameWidth - 12, statusHeight());
				boolean error = DesignerFeedback.error(status);
				int color = error ? DesignerTheme.colors().error() : FOREGROUND;
				if (error) {
					DesignerTheme.errorFrame(graphics, frameLeft + 6, statusY, frameWidth - 12, statusHeight());
				}
				markInvalidFields(error);
				DesignerTheme.statusIcon(graphics, frameLeft + 13, statusY + 4,
						error ? DesignerTheme.Symbol.WARNING : DesignerTheme.Symbol.DOT, error ? color : ACCENT);
				var lines = font.split(message, frameWidth - 42);
				for (int index = 0; index < Math.min(statusHeight() >= 24 ? 2 : 1, lines.size()); index++) {
					graphics.drawString(font, lines.get(index), frameLeft + 28, statusY + 3 + index * 9, color, false);
				}
			}
			if (overStatus(mouseX, mouseY, message)) {
				graphics.renderTooltip(font, font.split(statusTooltip(message), Math.min(400, layoutWidth - 20)), mouseX, mouseY);
			}
		}
		if (popup != null) {
			popup.render(graphics, mouseX, mouseY);
		}
		DesignerCursor.update(minecraft.getWindow().getWindow(), popup == null && !autoScroll.active() ? WINDOW.edgeAt(mouseX / inventoryScale, mouseY / inventoryScale) : 0);
		if (inventory.isDragging()) {
			for (GhostTarget target : ghosts.targets) {
				Rect2i area = ghosts.visibleTargetArea(target);
				boolean accepted = target.accepts.test(inventory.dragged());
				DesignerTheme.dropTarget(graphics, area.getX(), area.getY(), area.getWidth(), area.getHeight(), accepted,
						target.replacing, area.contains(mouseX, mouseY));
				if (DesignerPreferences.enabled("context_hints") && area.contains(mouseX, mouseY)) {
					String hint = "drag_reject";
					if (accepted) {
						hint = target.replacing ? "drag_replace" : "drag_add";
					}
					graphics.renderTooltip(font, tr(hint), mouseX, mouseY);
				}
			}
		}
		outputs.renderDrag(graphics, mouseX, mouseY);
		if (!WINDOW.pinned()) {
			int right = frameLeft + frameWidth - 3;
			int bottom = frameTop + frameHeight - 3;
			for (int offset = 0; offset < 3; offset++) {
				graphics.fill(right - offset * 3 - 1, bottom - 1, right - offset * 3, bottom, MUTED);
				graphics.fill(right - 1, bottom - offset * 3 - 1, right, bottom - offset * 3, MUTED);
			}
		}
		boolean moveHint = !WINDOW.pinned() && DesignerPreferences.enabled("context_hints");
		if ((shortened || moveHint) && popup == null && mouseX >= titleX && mouseX < titleX + titleWidth
				&& mouseY >= frameTop + 4 && mouseY < frameTop + 25
				&& children().stream().noneMatch(child -> child.isMouseOver(mouseX, mouseY))) {
			Component hint = !shortened ? tr("window_move_help") : moveHint
					? title.copy().append("\n").append(tr("window_move_help")) : title;
			graphics.renderTooltip(font, font.split(hint, Math.min(300, layoutWidth - 30)), mouseX, mouseY);
		}
		feedback.render(graphics, left, editorBottom(), contentWidth, net.minecraft.Util.getMillis());
	}

	private boolean visibleControl(GuiEventListener control, double mouseY) {
		return !formLayout.scrollingControls.contains(control)
				|| mouseY >= contentTop && mouseY < contentTop + (editorBottom() - contentTop) * transition.reveal();
	}

	@Override
	public java.util.Optional<GuiEventListener> getChildAt(double x, double y) {
		return children().stream().filter(child -> child.isMouseOver(x, y) && visibleControl(child, y))
				.map(child -> (GuiEventListener) child).findFirst();
	}

	static Component statusMessage(String status) {
		String[] migration = status.split("\\|", 3);
		if (migration.length == 3 && migration[0].equals("designer.error.migration_invalid")) {
			Component reason = statusMessage(migration[2]);
			if (migration[2].startsWith("designer.error.operation_detail|")) {
				reason = Component.literal(migration[2].substring("designer.error.operation_detail|".length()));
			}
			return Component.translatable(migration[0], migration[1], reason);
		}
		if (status.startsWith("designer.error.operation_detail|")) {
			return Component.translatable("designer.error.operation_detail", status.substring("designer.error.operation_detail|".length()));
		}
		String[] parts = status.split("\\|", -1);
		if (parts.length == 4 && parts[0].equals("designer.error.field_range")) {
			return Component.translatable(parts[0], tr(parts[1]), parts[2], parts[3]);
		}
		if (parts.length == 2 && parts[0].startsWith("designer.error.field_")) {
			return Component.translatable(parts[0], tr(parts[1]));
		}
		if (parts.length == 3 && parts[0].equals("designer.error.field_type")) {
			return Component.translatable(parts[0], tr(parts[1]), parts[2]);
		}
		if (parts.length == 3 && parts[0].equals("designer.error.field_reference")) {
			return Component.translatable(parts[0], tr(parts[1]), parts[2]);
		}
		if (parts.length == 2 && parts[0].equals("designer.located")) {
			return Component.translatable(parts[0], parts[1]);
		}
		if (parts.length == 2 && parts[0].startsWith("designer.error.preview_")) {
			return Component.translatable(parts[0], parts[1]);
		}
		if (parts.length == 2 && parts[0].equals("designer.error.flower_entity_tag")) {
			return Component.translatable(parts[0], parts[1]);
		}
		if (parts.length == 2 && parts[0].equals("designer.error.browser_read")) {
			return Component.translatable(parts[0], parts[1]);
		}
		if (parts.length == 4 && parts[0].equals("designer.error.setting_range")) {
			return Component.translatable(parts[0], tr(parts[1]), parts[2], parts[3]);
		}
		if (parts.length == 3 && parts[0].equals("designer.error.json_line")) {
			return Component.translatable(parts[0], parts[1], parts[2]);
		}
		if (parts.length == 2 && parts[0].equals("designer.error.setting")) {
			return Component.translatable(parts[0], tr(parts[1]));
		}
		if (parts.length == 2 && parts[0].equals("designer.error.machine_migration_field")) {
			return Component.translatable(parts[0], parts[1]);
		}
        if (parts.length == 2 && parts[0].equals("designer.error.shared_recipe_conflict")) {
            return Component.translatable(parts[0], parts[1]);
        }
		if (parts.length == 2 && parts[0].startsWith("designer.error.theme_")) {
			String label = "designer.theme.color." + parts[1];
			if (!net.minecraft.locale.Language.getInstance().has(label)) {
				label = "designer.theme.field." + parts[1];
			}
			Component field = net.minecraft.locale.Language.getInstance().has(label) ? tr(label) : Component.literal(parts[1]);
			return Component.translatable(parts[0], field);
		}
		if (parts.length == 2 && parts[0].equals("designer.error.preference_field")) {
			String label = "designer.settings_" + parts[1];
			Component field = net.minecraft.locale.Language.getInstance().has(label) ? tr(label) : Component.literal(parts[1]);
			return Component.translatable(parts[0], field);
		}
		if (status.startsWith("Invalid setting: ")) {
			return Component.translatable("designer.error.setting", tr(status.substring("Invalid setting: ".length())));
		}
		if (parts[0].startsWith("designer.error.") && parts.length > 1) {
			return Component.translatable(parts[0], (Object[]) java.util.Arrays.copyOfRange(parts, 1, parts.length));
		}
		return status.startsWith("designer.") ? tr(status) : Component.literal(status);
	}

	private void markInvalidFields(boolean error) {
		if (!error || status.equals(markedStatus)) {
			return;
		}
		markedStatus = status;
		String[] parts = status.split("\\|", -1);
		if (parts.length < 2) {
			return;
		}
		Component field = tr(parts[0].startsWith("designer.error.theme_") ? "theme.color." + parts[1] : parts[1]);
		for (var child : children()) {
			if (child instanceof DesignerTheme.Input input && input.getMessage().equals(field)) {
				input.invalid(true);
			}
		}
	}

	@Override
	public void renderBackground(GuiGraphics graphics) {
		graphics.fill(0, 0, layoutWidth, layoutHeight, ((int) (DesignerPreferences.number("backdrop") * 255) << 24) | 0x080D15);
		DesignerTheme.panel(graphics, "panel", frameLeft, frameTop, frameWidth, frameHeight);
		DesignerTheme.panel(graphics, "card", frameLeft + 4, frameTop + 4, frameWidth - 8, 23);
		graphics.renderItem(new ItemStack(ModItems.BEE_DESIGNER.get()), frameLeft + (returnButton ? 32 : 8), frameTop + 8);
		graphics.fill(frameLeft + 6, footerY() - 5, frameLeft + frameWidth - 6, footerY() - 4, DesignerTheme.colors().border());

	}

	protected void note(String label, Component message) {
		int available = label.isBlank() ? contentWidth - 8 : Math.max(60, contentWidth * 60 / 100 - 8);
		int rowHeight = Math.max(20, font.split(message, Math.max(1, available)).size() * 10 + 6);
		rows.add(new Row(label, (x, y, w) -> formLayout.labels.add(new Label(message, x + 4, y + 4, w - 8, Math.max(1, rowHeight / 10))), rowHeight, true));
	}

	final void fixedNote(Component message, int x, int y, int width, int height) {
		formLayout.labels.add(new Label(message, x + 4, y + 4, width - 8, Math.max(1, (height - 6) / 10), formLayout.creatingRows));
	}

	protected void section(String key) {
		buildingGroup = key;
		anchor(key);
		int rowHeight = compactHeight() ? 16 : 20;
		formLayout.groupStarts.add(rows.size());
		rows.add(new Row("", (x, y, w) -> {
			formLayout.sections.add(new Rect2i(x, y, w, rowHeight - 2));
			formLayout.labels.add(new Label(option(key).copy().withStyle(style -> style.withBold(true)).withStyle(style -> style.withColor(FOREGROUND & 0xFFFFFF)),
					x + 6, y + 4, w - 12, 1, true));
		}, rowHeight));
	}

	protected final void group(String key, Runnable fields) {
		group(key, false, fields);
	}

	protected final void group(String key, boolean collapsed, Runnable fields) {
		if (!DesignerPreferences.enabled("collapse_sections")) {
			section(key);
			fields.run();
			return;
		}
		buildingGroup = key;
		anchor(key);
		String identity = locationScope + "/" + key;
		if (initializedGroups.add(identity) && collapsed) {
			collapsedGroups.add(identity);
		}
		int heading = rows.size();
		formLayout.groupStarts.add(heading);
		rows.add(new Row("", (x, y, w) -> {
			formLayout.sections.add(new Rect2i(x, y, w, 20));
			addRenderableWidget(new DesignerTheme.GroupHeader(x, y, w, option(key), !collapsedGroups.contains(identity), () -> {
				if (!collapsedGroups.remove(identity)) {
					collapsedGroups.add(identity);
				}
				rebuild();
			}));
		}, 22));
		fields.run();
		if (collapsedGroups.contains(identity)) {
			rows.subList(heading + 1, rows.size()).clear();
			formLayout.groupStarts.tailSet(heading + 1, true).clear();
			locationGroups.forEach((path, group) -> {
				if (group.equals(identity)) {
					locations.put(path, heading);
				}
			});
		}
	}

	void recipeHeading(Component title, String id, Runnable edit, Runnable remove) {
		anchor(id);
		formLayout.groupStarts.add(rows.size());
		rows.add(new Row("", (x, y, w) -> {
			formLayout.sections.add(new Rect2i(x, y, w, 24));
			formLayout.labels.add(new Label(title.copy().withStyle(style -> style.withColor(FOREGROUND & 0xFFFFFF)), x + 4, y + 6, Math.max(40, w - 110), 1, true));
			button(x + w - 100, y + 1, 68, tr("edit_entry"), edit).setTooltip(Tooltip.create(Component.literal(id)));
			Button delete = addRenderableWidget(new DesignerTheme.Icon(x + w - 26, y + 1, DesignerTheme.Symbol.DELETE, remove));
			delete.setTooltip(Tooltip.create(Component.translatable("designer.remove_named_recipe", title.getString()).append("\n" + id)));
			formLayout.recipeHeaders.add(new RecipeHeader(y, delete));
		}, 26));
	}

	void overviewHeading(Component title, Runnable edit) {
		formLayout.groupStarts.add(rows.size());
		rows.add(new Row("", (x, y, w) -> {
			formLayout.sections.add(new Rect2i(x, y, w, 22));
			formLayout.labels.add(new Label(title.copy().withStyle(style -> style.withColor(FOREGROUND & 0xFFFFFF)), x + 7, y + 6, Math.max(40, w - 84), 1, true));
			button(x + w - 72, y + 1, 68, tr("edit_entry"), edit);
		}, 24));
	}

	void outputHeading(Component title, JsonArray list, JsonObject output) {
		outputs.outputHeading(title, list, output);
	}

	void virtualOutputItem(int x, int y, int w, ItemStack stack, String fallback, Consumer<ItemStack> chosen, JsonArray list, JsonObject output) {
		outputs.virtualOutputItem(x, y, w, stack, fallback, chosen, list, output);
	}

	protected final void scope(String path) {
		locationScope = path;
	}

	protected final void anchor(String key) {
		String path = locationScope;
		if (!key.isEmpty()) {
			path = locationScope.isEmpty() ? key : locationScope + "/" + key;
		}
		locations.putIfAbsent(path, rows.size());
		if (!buildingGroup.isBlank()) {
			locationGroups.put(path, locationScope + "/" + buildingGroup);
		}
	}

	final boolean focusLocation(String key, boolean error) {
		String group = locationGroups.get(key);
		if (group != null && collapsedGroups.remove(group)) {
			rebuild();
		}
		Integer row = locations.get(key);
		if (row == null) {
			row = locations.get(key.substring(key.lastIndexOf('/') + 1));
		}
		if (row == null) {
			String path = key;
			while (row == null && path.contains("/")) {
				path = path.substring(0, path.lastIndexOf('/'));
				row = locations.get(path);
			}
		}
		if (row == null || formLayout.bands.isEmpty()) {
			return false;
		}
		transition.settle();
		int index = 0;
		while (index + 1 < formLayout.bands.size() && formLayout.bands.get(index + 1).source() <= row) {
			index++;
		}
		int available = Math.max(0, editorBottom() - contentTop - formLayout.bands.get(index).height());
		int margin = Math.min(12, available);
		formLayout.scroll.jump(Math.max(0, formLayout.bandOffsets[index] - margin));
		formLayout.realizeRows();
		if (formLayout.bands.get(index).height() > editorBottom() - contentTop) {
			var cell = formLayout.bands.get(index).cell(row);
			int cellLeft = left + (cell == null ? 0 : cell.x());
			int cellRight = cellLeft + (cell == null ? contentWidth : cell.width());
			for (PositionedWidget positioned : formLayout.rowViews.get(index).widgets()) {
				AbstractWidget widget = positioned.widget();
				if (!widget.visible || widget.getX() < cellLeft || (widget.getX() + widget.getWidth()) > cellRight
						|| widget.getHeight() > editorBottom() - contentTop) {
					continue;
				}
				int adjustment = 0;
				if ((widget.getY() + widget.getHeight()) > editorBottom()) {
					adjustment = (widget.getY() + widget.getHeight()) - editorBottom();
				} else if (widget.getY() < contentTop) {
					adjustment = widget.getY() - contentTop;
				}
				if (adjustment != 0) {
					formLayout.scroll.jump(formLayout.scroll.position() + adjustment);
					formLayout.realizeRows();
				}
				break;
			}
		}
		highlightedSource = row;
		highlightedError = error;
		highlightUntil = !error && DesignerTutorialScreen.current(this) != null ? 0 : net.minecraft.Util.getMillis() + 8000;
		if (error) {
			var band = formLayout.bands.get(index);
			var cell = band.cell(row);
			int columnWidth = cell == null ? contentWidth : cell.width();
			int columnX = left + (cell == null ? 0 : cell.x());
			for (PositionedWidget positioned : formLayout.rowViews.get(index).widgets()) {
				if (positioned.widget() instanceof DesignerTheme.Input input && input.getX() >= columnX && input.getX() < columnX + columnWidth) {
					input.invalid(true);
					setFocused(input);
				}
			}
		}
		return true;
	}

	final Rect2i locationBounds(String key) {
		Integer row = locations.get(key);
		if (row == null) {
			return null;
		}
		for (int index = 0; index < formLayout.bands.size(); index++) {
			var cell = formLayout.bands.get(index).cell(row);
			if (cell != null) {
				int top = Math.max(contentTop, contentTop + formLayout.bandOffsets[index] - (int) formLayout.scroll.position());
				int bottom = Math.min(editorBottom(), contentTop + formLayout.bandOffsets[index + 1] - (int) formLayout.scroll.position());
				return bottom > top ? new Rect2i(left + cell.x(), top, cell.width(), bottom - top) : null;
			}
		}
		return null;
	}

	final void expandGroup(String key) {
		initializedGroups.add("/" + key);
		if (collapsedGroups.remove("/" + key)) {
			rebuild();
		}
	}

	protected void virtualItem(int x, int y, int w, ItemStack stack, String fallback, Consumer<ItemStack> chosen) {
		virtualItem(x, y, w, stack, fallback, chosen, false);
	}

	protected void virtualItem(int x, int y, int w, ItemStack stack, String fallback, Consumer<ItemStack> chosen, boolean nestsFirst) {
		DesignerStackButton button = addRenderableWidget(new DesignerStackButton(x, y, w, stack, fallback,
				() -> minecraft.setScreen(new BeeDesignerItemPicker(this, chosen, nestsFirst))).fitted());
		ghost(x, y, button.getWidth(), 20, !stack.isEmpty(), value -> value instanceof ItemStack,
				value -> chosen.accept(((ItemStack) value).copyWithCount(1)));
	}

	void resourceView(JsonObject output, boolean fluid) {
		rows.add(new Row("preview", (x, y, w) -> addRenderableWidget(new DesignerResourceButton(x, y, w, output, fluid, () -> {}))));
	}

	protected void ghost(int x, int y, int w, Predicate<Object> accepts, Consumer<Object> chosen) {
		ghost(x, y, w, 20, accepts, chosen);
	}

	protected void ghost(int x, int y, int w, int h, Predicate<Object> accepts, Consumer<Object> chosen) {
		ghost(x, y, w, h, true, accepts, chosen);
	}

	protected void ghost(int x, int y, int w, int h, boolean replacing, Predicate<Object> accepts, Consumer<Object> chosen) {
		ghosts.add(x, y, w, h, replacing, accepts, chosen);
	}

	public List<GhostTarget> ghostTargets() {
		return ghosts.ghostTargets();
	}

	final Rect2i ghostTargetBounds(Rect2i near) {
		return ghosts.ghostTargetBounds(near);
	}

	public record GhostTarget(Rect2i area, Predicate<Object> accepts, Consumer<Object> chosen, boolean replacing) {
		public GhostTarget(Rect2i area, Predicate<Object> accepts, Consumer<Object> chosen) {
			this(area, accepts, chosen, true);
		}
	}

	protected final boolean hasDropdown() {
		return popup != null;
	}

	protected final void renderDropdown(GuiGraphics graphics, int mouseX, int mouseY) {
		if (popup != null) {
			popup.render(graphics, mouseX, mouseY);
		}
	}

	public Rect2i editorBounds() {
		return screenArea(new Rect2i(frameLeft, frameTop, frameWidth, frameHeight));
	}

	public Rect2i popupBounds() {
		return popup == null ? new Rect2i(0, 0, 0, 0) : screenArea(popup.bounds());
	}

	public void jeiDragging(boolean dragging) {
		jeiDragging = dragging;
		if (dragging) {
			autoScroll.stop();
		}
	}

	public boolean isJeiDragging() {
		return jeiDragging;
	}

	final Rect2i controlBounds(AbstractWidget control) {
		if (control == null || !control.visible || !children().contains(control)) {
			return null;
		}
		int top = control.getY();
		int bottom = (control.getY() + control.getHeight());
		if (formLayout.scrollingControls.contains(control)) {
			top = Math.max(contentTop, top);
			bottom = Math.min(editorBottom(), bottom);
		}
		return bottom > top ? new Rect2i(control.getX(), top, control.getWidth(), bottom - top) : null;
	}

	public Rect2i inventoryBounds() {
		return inventoryVisible() ? viewport.geometryArea(inventory.bounds()) : new Rect2i(0, 0, 0, 0);
	}

	public Rect2i inventorySlotBounds(int index) {
		return inventoryVisible() ? viewport.geometryArea(inventory.slotBounds(index)) : new Rect2i(0, 0, 0, 0);
	}

	final Rect2i screenArea(Rect2i area) {
		return viewport.screenArea(area);
	}

	protected final boolean isInventoryDragging() {
		return inventory.isDragging();
	}

	protected final boolean isWindowDragging() {
		return WINDOW.dragging();
	}

	static JsonObject selection(Object ingredient) {
		return BeeDesignerSelections.selection(ingredient, Minecraft.getInstance().level.registryAccess());
	}

	@Override
	public final boolean mouseClicked(double x, double y, int button) {
		if (autoScroll.stop()) {
			autoScrollStoppedButton = button;
			return true;
		}
		DesignerTutorialScreen guide = DesignerTutorialScreen.current(this);
		if (guide != null && !jeiDragging && guide.click(this, x / viewport.uiScale(), y / viewport.uiScale(), button)) {
			return true;
		}
		if (transition.leaving()) {
			return true;
		}
		double localY = y / viewport.uiScale();
		transition.settle();
		formLayout.scroll.stop();
		double localX = contentX(x / viewport.uiScale(), localY);
		if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && popup == null && !isDragging()
				&& !inventory.isDragging() && !WINDOW.dragging() && outputs.outputTransfer == null
				&& autoScroll.start(autoScrollAt(localX, localY), localX, localY)) {
			return true;
		}
		return clickContent(localX, localY, button);
	}

	protected boolean clickContent(double x, double y, int button) {
		if (popup != null) {
			DesignerDropdown current = popup;
			current.click(x, y, button);
			if (current.closed()) {
				popup = null;
			}
			return true;
		}
		if (button == 0 && !inventory.isDragging()) {
			Component message = status.isBlank() ? idleStatus() : statusMessage(status);
			if (overStatus(x, y, message) && statusClicked()) {
				return true;
			}
			float factor = viewport.geometryScale() / viewport.uiScale();
			int edge = WINDOW.edgeAt(x / factor, y / factor);
			if (edge != 0 && WINDOW.press(edge, x / factor, y / factor)) {
				return true;
			}
			boolean control = children().stream().anyMatch(child -> child.isMouseOver(x, y));
			if (!control && x >= frameLeft + 4 && x < frameLeft + frameWidth - 4
					&& y >= frameTop + 4 && y < frameTop + 27 && WINDOW.press(DesignerWindowLayout.MOVE, x / factor, y / factor)) {
				return true;
			}
		}
		if (button == 0 && usesRowScrollbar() && maxScrollRow() > 0 && x >= left + contentWidth && x < left + contentWidth + 9
				&& y >= contentTop && y < editorBottom()) {
			scrollbarDragging = true;
			Rect2i thumb = scrollThumb();
			scrollbarOffset = thumb.contains((int) x, (int) y) ? y - thumb.getY() : thumb.getHeight() / 2.0;
			scrollTo(y);
			return true;
		}
		if (inventoryVisible() && inventory.press(x * viewport.uiScale() / viewport.geometryScale(), y * viewport.uiScale() / viewport.geometryScale(), button)) {
			return true;
		}
		var control = getChildAt(x, y);
		if (control.isPresent() && control.get().mouseClicked(x, y, button)) {
			if (minecraft.screen != this || !children().contains(control.get())) {
				return true;
			}
			setFocused(control.get());
			if (button == 0) {
				setDragging(true);
			}
			return true;
		}
		return false;
	}

	@Override
	public final boolean mouseReleased(double x, double y, int button) {
		if (autoScrollStoppedButton == button) {
			autoScrollStoppedButton = -1;
			return true;
		}
		if (autoScroll.active() && button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
			return true;
		}
		return releaseContent(contentX(x / viewport.uiScale(), y / viewport.uiScale()), y / viewport.uiScale(), button);
	}

	protected boolean releaseContent(double x, double y, int button) {
		if (button == 0 && outputs.outputTransfer != null) {
			DesignerOutputList.Transfer transfer = outputs.outputTransfer;
			outputs.outputTransfer = null;
			setDragging(false);
			if (ghosts.drop(x, y, transfer)) {
				return true;
			}
			status = "designer.status.output_no_target";
			return true;
		}
		if (button == 0 && getFocused() instanceof DesignerStackButton stack && stack.outputPressed()) {
			setDragging(false);
			return stack.mouseReleased(x, y, button);
		}
		if (button == 0 && WINDOW.dragging()) {
			WINDOW.release();
			return true;
		}
		scrollbarDragging = false;
		if (button == 0 && inventory.isDragging()) {
			ItemStack copy = inventory.release();
			if (ghosts.drop(x, y, copy)) {
				return true;
			}
			status = "designer.status.drag_no_target";
			return true;
		}
		return super.mouseReleased(x, y, button);
	}

	@Override
	public final boolean mouseScrolled(double x, double y, double vertical) {
		autoScroll.stop();
		if (transition.leaving()) {
			return true;
		}
		double localY = y / viewport.uiScale();
		transition.settle();
		return scrollContent(contentX(x / viewport.uiScale(), localY), localY, 0, vertical);
	}

	protected boolean scrollContent(double x, double y, double horizontal, double vertical) {
		if (popup != null) {
			popup.scroll(vertical);
			return true;
		}
		for (var child : children()) {
			if (child instanceof net.minecraft.client.gui.components.AbstractScrollWidget widget && widget.isMouseOver(x, y)) {
				return widget.mouseScrolled(x, y, vertical);
			}
		}
		if (x >= left && x < left + contentWidth + 10 && y >= contentTop && y < editorBottom() && vertical != 0) {
			if (formLayout.scroll.by(-vertical * (20 + DesignerPreferences.rowGap()))) {
				return true;
			}
		}
		return super.mouseScrolled(x, y, vertical);
	}

	protected boolean scrollRows(int delta) {
		return formLayout.scroll.by(delta * (20 + DesignerPreferences.rowGap()));
	}

	protected final void scrollViewport(int direction) {
		formLayout.scroll.by(direction * Math.max(1, editorBottom() - contentTop));
	}

	private Rect2i scrollThumb() {
		int track = Math.max(1, editorBottom() - contentTop);
		int total = formLayout.bandOffsets[formLayout.bandOffsets.length - 1];
		int thumb = Math.min(track, Math.max(18, track * track / Math.max(track, total)));
		int y = contentTop + (int) Math.round((track - thumb) * formLayout.scroll.position() / Math.max(1, formLayout.scroll.maximum()));
		return new Rect2i(left + contentWidth + 2, y, 7, thumb);
	}

	@Override
	public final void mouseMoved(double x, double y) {
		super.mouseMoved(contentX(x / viewport.uiScale(), y / viewport.uiScale()), y / viewport.uiScale());
	}

	private void scrollTo(double y) {
		int travel = editorBottom() - contentTop - scrollThumb().getHeight();
		formLayout.scroll.jump(Math.max(0, Math.min(1, (y - contentTop - scrollbarOffset) / Math.max(1, travel))) * formLayout.scroll.maximum());
		formLayout.realizeRows();
	}

	@Override
	public final boolean mouseDragged(double x, double y, int button, double dx, double dy) {
		if (autoScroll.active() || autoScrollStoppedButton == button || transition.leaving()) {
			return true;
		}
		return dragContent(contentX(x / viewport.uiScale(), y / viewport.uiScale()), y / viewport.uiScale(), button, dx / viewport.uiScale(), dy / viewport.uiScale());
	}

	private double contentX(double x, double y) {
		return viewport.contentX(x, y, new Rect2i(left, contentTop, contentWidth, editorBottom() - contentTop),
				transition.contentOffsetX(), popup != null);
	}

	protected boolean dragContent(double x, double y, int button, double dx, double dy) {
		if (button == 0 && outputs.outputTransfer != null) {
			return true;
		}
		if (button == 0 && WINDOW.dragging()) {
			if (WINDOW.drag(x * viewport.uiScale() / viewport.geometryScale(), y * viewport.uiScale() / viewport.geometryScale())) {
				rebuild();
			}
			return true;
		}
		if (scrollbarDragging && button == 0) {
			scrollTo(y);
			return true;
		}
		return popup != null || super.mouseDragged(x, y, button, dx, dy);
	}

	@Override
	public final boolean keyPressed(int key, int scan, int modifiers) {
		if (autoScroll.stop() && key == GLFW.GLFW_KEY_ESCAPE) {
			return true;
		}
		return keyContent(key, scan, modifiers);
	}

	protected boolean keyContent(int key, int scan, int modifiers) {
		if (outputs.outputTransfer != null && key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
			outputs.outputTransfer = null;
			setDragging(false);
			status = "designer.status.output_no_target";
			return true;
		}
		if (transition.leaving()) {
			return true;
		}
		transition.settle();
		DesignerTutorialScreen guide = DesignerTutorialScreen.current(this);
		if (guide != null && popup == null && guide.key(this, key, modifiers)) {
			return true;
		}
		if (hasControlDown() && key == org.lwjgl.glfw.GLFW.GLFW_KEY_COMMA) {
			leaveTo(() -> minecraft.setScreen(new DesignerSettingsScreen(this)));
			return true;
		}
		if (popup == null && key == org.lwjgl.glfw.GLFW.GLFW_KEY_F2) {
			DesignerTheme.toggle();
			rebuild();
			return true;
		}
		if (popup == null && hasControlDown() && key == org.lwjgl.glfw.GLFW.GLFW_KEY_0) {
			WINDOW.reset();
			rebuild();
			return true;
		}
		if (popup == null && hasControlDown() && key == org.lwjgl.glfw.GLFW.GLFW_KEY_F) {
			for (var child : children()) {
				if (child instanceof EditBox input && input.getMessage().equals(tr("search"))) {
					setFocused(input);
					input.moveCursorToEnd();
					input.setHighlightPos(0);
					return true;
				}
			}
		}
		if (popup != null) {
			DesignerDropdown current = popup;
			boolean handled = current.key(key);
			if (current.closed()) {
				popup = null;
			}
			return handled || super.keyPressed(key, scan, modifiers);
		}
		if (!(getFocused() instanceof EditBox)) {
			if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_DOWN || key == org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_UP) {
				return scrollRows(key == org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_DOWN ? visibleRowCount() : -visibleRowCount());
			}
		}
		return super.keyPressed(key, scan, modifiers);
	}

	@Override
	public boolean charTyped(char character, int modifiers) {
		autoScroll.stop();
		if (transition.leaving()) {
			return true;
		}
		if (popup != null) {
			popup.type(character);
			return true;
		}
		return super.charTyped(character, modifiers);
	}

	protected final int visibleRowCount() {
		return Math.max(1, (editorBottom() - contentTop) / 20);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void added() {
		transition.enter();
		lastScrollFrame = 0;
	}

	@Override
	public void removed() {
		jeiDragging = false;
		autoScroll.stop();
		autoScrollStoppedButton = -1;
		transition.cancel();
		formLayout.scroll.stop();
		WINDOW.release();
		inventory.release();
		DesignerCursor.clear(minecraft.getWindow().getWindow());
	}

	protected record Row(String label, WidgetFactory widget, int height, boolean wide, int minimumControlWidth, int flowWidth, boolean joinsPrevious) {
		protected Row(String label, WidgetFactory widget, int height, boolean wide, int minimumControlWidth) {
			this(label, widget, height, wide, minimumControlWidth, 0, false);
		}

		protected Row(String label, WidgetFactory widget, int height, boolean wide) {
			this(label, widget, height, wide, 108);
		}

		protected Row(String label, WidgetFactory widget) {
			this(label, widget, 20, false, 108);
		}

		protected Row(String label, WidgetFactory widget, int height) {
			this(label, widget, height, true, 108);
		}

		Row flow(int width) {
			return new Row(label, widget, height, wide, minimumControlWidth, width, joinsPrevious);
		}

		Row joined() {
			return new Row(label, widget, height, wide, minimumControlWidth, flowWidth, true);
		}
	}

	@FunctionalInterface
	protected interface WidgetFactory {
		void create(int x, int y, int width);
	}
}
