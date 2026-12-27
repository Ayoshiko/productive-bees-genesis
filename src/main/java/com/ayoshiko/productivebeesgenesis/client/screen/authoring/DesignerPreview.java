package com.ayoshiko.productivebeesgenesis.client.screen.authoring;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesisClient;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerDocument;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerNativeBees;
import com.ayoshiko.productivebeesgenesis.client.render.RenderStateSnapshot;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.google.gson.JsonObject;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.init.ModEntities;
import cy.jdkdigital.productivebees.util.BeeCreator;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.animal.Bee;
import org.joml.Quaternionf;

/** 预览覆盖仅属于未加入世界的实体实例；不临时替换 PB 全局蜂种表。 */
final class DesignerPreview {
	private Bee bee;
	private ClientLevel level;
	private long resources = -1;
	private boolean nativePreview;
	private JsonObject definition;
	private String beeId = "";
	private String problem = "";
	private float rotation = 140;
	private float pitch = 18;
	private DesignerSlider yawSlider;
	private DesignerSlider pitchSlider;
	private double sensitivity = DesignerPreferences.number("preview_sensitivity");

	void update(JsonObject document) {
		Minecraft mc = Minecraft.getInstance();
		if (document == null || mc.level == null) {
			clear();
			return;
		}
		if (mc.getOverlay() != null) {
			return;
		}
		JsonObject source = document.getAsJsonObject("definition");
		String id = document.get("id").getAsString();
		boolean nativeBee = BeeDesignerNativeBees.recipesOnly(document);
		long generation = ProductiveBeesGenesisClient.resourceGeneration();
		if (level == mc.level && resources == generation && id.equals(beeId)
				&& nativePreview == nativeBee && source.equals(definition)) {
			return;
		}
		level = mc.level;
		resources = generation;
		nativePreview = nativeBee;
		definition = source.deepCopy();
		beeId = id;
		try {
			ResourceLocation beeType = new ResourceLocation(id);
			if (nativeBee) {
				var entity = BuiltInRegistries.ENTITY_TYPE.get(beeType).create(level);
				if (!(entity instanceof Bee preview)) {
					throw new IllegalArgumentException("designer.error.preview_resource|" + beeType);
				}
				bee = preview;
			} else {
				ConfigurableBee preview = bee instanceof ConfigurableBee existing && existing.level() == level
						? existing : ModEntities.CONFIGURABLE_BEE.get().create(level);
				if (preview == null) {
					throw new IllegalArgumentException("designer.error.preview_resource|" + beeType);
				}
				CompoundTag parsed = BeeCreator.create(beeType, source.deepCopy());
				((DesignerPreviewData) preview).productivebeesgenesis$setPreviewData(parsed);
				preview.setBeeType(id);
				preview.refreshDimensions();
				validateResources(mc, preview, parsed);
				bee = preview;
			}
			bee.setNoAi(true);
			bee.setNoGravity(true);
			problem = "";
		} catch (RuntimeException exception) {
			bee = null;
			problem = exception.getMessage() == null ? "designer.error.preview_resource|" + id : exception.getMessage();
		}
	}

	private static void validateResources(Minecraft mc, ConfigurableBee bee, CompoundTag parsed) {
		String renderer = bee.getRenderer().isEmpty() ? "default" : bee.getRenderer();
		if (DesignerBeeModels.supportsGeckoModels()) {
			ResourceLocation model = parsed.contains("model") ? new ResourceLocation(parsed.getString("model"))
					: new ResourceLocation("productivebees", "geo/entity/" + renderer + ".geo.json");
			ResourceLocation animation = parsed.contains("animation") ? new ResourceLocation(parsed.getString("animation"))
					: new ResourceLocation("productivebees", "animations/entity/bee.animation.json");
			requireResource(mc, model);
			requireResource(mc, animation);
		} else if (bee.isColored()) {
			for (var layer : DesignerBeeModels.coloredLayers(renderer)) {
				requireResource(mc, layer);
			}
		}
		String texture = bee.hasBeeTexture() ? bee.getBeeTexture() : "productivebees:textures/entity/bee/base/" + renderer + "/bee";
		requireResource(mc, new ResourceLocation(texture + ".png"));
	}

	private static void requireResource(Minecraft mc, ResourceLocation location) {
		if (mc.getResourceManager().getResource(location).isEmpty()) {
			throw new IllegalArgumentException("designer.error.preview_resource|" + location);
		}
	}

	void render(GuiGraphics graphics, JsonObject document, int x, int y, int width, int height, int mouseX, int mouseY) {
		Minecraft mc = Minecraft.getInstance();
		DesignerTheme.panel(graphics, "card", x, y, width, height);
		boolean compact = height < 145;
		if (!compact) {
			graphics.drawString(DesignerFonts.body(), DesignerFormScreen.tr("preview"), x + 10, y + 10, DesignerFormScreen.ACCENT, false);
		}
		if (bee == null || !problem.isBlank()) {
			if (!problem.isBlank()) {
				Component message = DesignerFormScreen.statusMessage(problem);
				int top = y + (compact ? 6 : 25);
				DesignerTheme.scissor(graphics, x + 8, top, x + width - 8, y + height - 4);
				try {
					graphics.drawWordWrap(DesignerFonts.body(), message, x + 8, top, width - 16, DesignerTheme.colors().error());
				} finally {
					graphics.disableScissor();
				}
				if (mouseX >= x && mouseX < x + width && mouseY >= top && mouseY < y + height
						&& DesignerFonts.body().wordWrapHeight(message, width - 16) > y + height - 4 - top) {
					graphics.renderTooltip(DesignerFonts.body(), message, mouseX, mouseY);
				}
			}
			return;
		}
		int displayHeight = compact ? height - 4 : Math.min(116, height - 75);
		int displayTop = y + (compact ? 2 : 25);
		if (displayHeight >= 16) {
			DesignerTheme.scissor(graphics, x + 5, displayTop, x + width - 5, displayTop + displayHeight);
			float size = bee instanceof ConfigurableBee configurable ? Math.max(0.01F, configurable.getSizeModifier()) : 1F;
			// PB12 的翅膀和节日帽会超出实体碰撞箱，紧凑预览同样需要保留顶部空间。
			float scale = Math.min(width - (compact ? 12 : 24), displayHeight - (compact ? 4 : 12)) * 0.70F / size;
			float centerY = displayTop + displayHeight * (bee instanceof ConfigurableBee ? 0.59F : 0.54F);
			float body = bee.yBodyRot;
			float yaw = bee.getYRot();
			float oldPitch = bee.getXRot();
			float head = bee.yHeadRot;
			float oldHead = bee.yHeadRotO;
			try {
				bee.yBodyRot = rotation;
				bee.setYRot(rotation);
				bee.setXRot(-pitch);
				bee.yHeadRot = rotation;
				bee.yHeadRotO = rotation;
				Quaternionf camera = new Quaternionf().rotateX(pitch * (float) Math.PI / 180);
				Quaternionf orientation = new Quaternionf().rotateZ((float) Math.PI).mul(camera);
				renderEntity(graphics, x + width / 2F, centerY, scale, orientation, camera);
			} catch (RuntimeException failure) {
				problem = "designer.error.preview_resource|" + beeId;
				ProductiveBeesGenesis.LOGGER.warn("Bee preview {} failed in resource generation {}", beeId, resources, failure);
			} finally {
				bee.yBodyRot = body;
				bee.setYRot(yaw);
				bee.setXRot(oldPitch);
				bee.yHeadRot = head;
				bee.yHeadRotO = oldHead;
				graphics.disableScissor();
			}
		}
		if (compact) {
			return;
		}
		int textY = y + 30 + displayHeight;
		if (!problem.isBlank()) {
			graphics.drawString(DesignerFonts.body(), DesignerFonts.body().plainSubstrByWidth(problem, width - 16), x + 8, textY, 0xFFFF8B83, false);
			return;
		}
		JsonObject names = document.getAsJsonObject("names");
		String locale = mc.options.languageCode;
		String name = BeeDesignerDocument.text(names, locale, BeeDesignerDocument.text(names, "en_us", ""));
		if (name.isBlank()) name = BeeDesignerClient.beeName(beeId).getString();
		graphics.drawString(DesignerFonts.body(), DesignerFonts.body().plainSubstrByWidth(name, width - 16), x + 8, textY, DesignerFormScreen.FOREGROUND, false);
		graphics.drawString(DesignerFonts.body(), DesignerFonts.body().plainSubstrByWidth(document.get("id").getAsString(), width - 16), x + 8, textY + 14, DesignerFormScreen.MUTED, false);
		if (textY + 47 < y + height) {
			Component help = DesignerFormScreen.tr("preview_drag");
			graphics.drawString(DesignerFonts.body(), DesignerFonts.body().plainSubstrByWidth(help.getString(), width - 16), x + 8, textY + 32,
					DesignerFormScreen.MUTED, false);
			if (mouseX >= x + 8 && mouseX < x + width - 8 && mouseY >= textY + 30 && mouseY < textY + 44) {
				graphics.renderTooltip(DesignerFonts.body(), help, mouseX, mouseY);
			}
		}
	}

	private void renderEntity(GuiGraphics graphics, float x, float y, float scale,
			Quaternionf orientation, Quaternionf camera) {
		Minecraft client = Minecraft.getInstance();
		var dispatcher = client.getEntityRenderDispatcher();
		Quaternionf previousCamera = new Quaternionf(dispatcher.cameraOrientation());
		GraphicsStatus previousGraphics = client.options.graphicsMode().get();
		graphics.flush();
		BufferBuilder buffer = new BufferBuilder(RenderType.SMALL_BUFFER_SIZE);
		try (RenderStateSnapshot state = new RenderStateSnapshot()) {
			PoseStack pose = new PoseStack();
			pose.last().pose().set(graphics.pose().last().pose());
			pose.last().normal().set(graphics.pose().last().normal());
			pose.translate(x, y, 50);
			pose.scale(scale, scale, -scale);
			pose.translate(0, bee.getBbHeight() / 2, 0);
			pose.mulPose(orientation);
			Lighting.setupForEntityInInventory();
			dispatcher.overrideCameraOrientation(camera.conjugate(new Quaternionf()).rotateY((float) Math.PI));
			client.options.graphicsMode().set(GraphicsStatus.FANCY);
			MultiBufferSource.BufferSource source = MultiBufferSource.immediate(buffer);
			try {
				dispatcher.getRenderer(bee).render(bee, 0, 1, pose, source, 15728880);
				source.endBatch();
			} finally {
				buffer.discard();
			}
		} finally {
			dispatcher.overrideCameraOrientation(previousCamera);
			client.options.graphicsMode().set(previousGraphics);
			Lighting.setupFor3DItems();
		}
	}

	void rotate(double dx, double dy) {
		rotation = net.minecraft.util.Mth.positiveModulo(rotation - (float) (dx * sensitivity), 360F);
		pitch = Math.max(-65, Math.min(65, pitch - (float) (dy * sensitivity)));
		if (yawSlider != null) yawSlider.syncValue(rotation / 360.0);
		if (pitchSlider != null) pitchSlider.syncValue((pitch + 65) / 130.0);
	}

	void controls(DesignerFormScreen screen, int x, int y, int width, boolean horizontal) {
		int cell = horizontal ? (width - 8) / 3 : width;
		int stepX = horizontal ? cell + 4 : 0;
		int stepY = horizontal ? 0 : 22;
		yawSlider = screen.slider(x, y, cell, rotation / 360.0,
				value -> Component.translatable("designer.preview_yaw", Math.round(value * 360)), value -> rotation = (float) (value * 360));
		pitchSlider = screen.slider(x + stepX, y + stepY, cell, (pitch + 65) / 130.0,
				value -> Component.translatable("designer.preview_pitch", Math.round(value * 130 - 65)), value -> pitch = (float) (value * 130 - 65));
		screen.slider(x + stepX * 2, y + stepY * 2, horizontal ? width - (cell + 4) * 2 : width, (sensitivity - 0.15) / 1.35,
				value -> Component.translatable("designer.preview_sensitivity", Math.round((0.15 + value * 1.35) * 100)),
				value -> sensitivity = 0.15 + value * 1.35);
	}

	void clear() {
		yawSlider = null;
		pitchSlider = null;
		bee = null;
		level = null;
		resources = -1;
		definition = null;
		beeId = "";
		problem = "";
	}
}
