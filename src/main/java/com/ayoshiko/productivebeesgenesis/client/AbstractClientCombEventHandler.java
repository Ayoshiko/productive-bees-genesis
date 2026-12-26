package com.ayoshiko.productivebeesgenesis.client;

import com.ayoshiko.productivebeesgenesis.MyriadCreationsEventHandler;
import com.ayoshiko.productivebeesgenesis.authoring.BeeDesignerIdentity;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.mojang.blaze3d.vertex.PoseStack;
import cy.jdkdigital.productivebees.common.entity.bee.ConfigurableBee;
import cy.jdkdigital.productivebees.common.entity.bee.ProductiveBee;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent.LevelTickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import org.joml.Vector3f;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
	 * 客户端创世蜜蜂事件处理器抽象基类
	 * <br/>
	 * 使用模板方法模式封装 万象创世 与 无尽·创世 两个客户端处理器的公共流程：
	 * <ol>
	 *   <li>{@link #handleClientTick} — 跳帧粒子生成框架</li>
	 *   <li>{@link #renderGlow} — 身体层内的发光轮廓</li>
	 *   <li>{@link #handleEntityJoinLevel} — 实体加入世界粒子爆发框架</li>
	 *   <li>{@link #hsvToRgb} — HSV→RGB 公共转换</li>
	 * </ol>
	 * <p>
	 * 差异化参数与颜色逻辑由子类通过抽象方法提供，确保两者视觉效果完全独立：
	 * <ul>
	 *   <li>万象创世：8秒彩虹循环、轻柔不饱和</li>
	 *   <li>无尽·创世：10秒宇宙色循环、星尘调色板</li>
	 * </ul>
	 * <p>
	 * <b>线程安全</b>：{@link #handleClientTick} 与 {@link #handleEntityJoinLevel} 订阅的是双端事件，
 * 集成服务器中也会被 Server thread 调用 — 二者首行 isClientSide 守卫保证服务端调用
 * 不触碰任何状态/配置；守卫之后的实际逻辑仅在客户端线程执行，单线程访问，无需同步。
 * 跳帧计数器为实例字段，由各子类单例独享，互不干扰。
	 * <p>
	 * <b>使用方式</b>：子类声明单例 {@code INSTANCE}，静态 {@code @SubscribeEvent} 方法委托给
	 * {@code INSTANCE.handleXxx(event)}，以兼容 {@code @EventBusSubscriber} 的静态注册要求，
	 * 同时保留各自被 Mixin 静态引用的颜色方法。
	 */
public abstract class AbstractClientCombEventHandler {

	/** 主粒子（tick/加入世界）Dust 粒子缩放 */
	protected static final float TICK_PARTICLE_SCALE = 0.8F;
	/** 发光大颗粒 Dust 粒子缩放 */
	protected static final float GLOW_PARTICLE_SCALE = 1.2F;
	/** 发光粒子触发概率倒数（1/12 ≈ 8%） */
	protected static final int GLOW_PARTICLE_CHANCE = 12;
	/** 实体加入世界时的粒子爆发数量 */
	protected static final int JOIN_LEVEL_PARTICLE_COUNT = 20;

	/** 跳帧计数器（仅客户端线程访问，无需同步） */
	private int particleTickCounter = 0;
	/** 同一个处理器共用回调，等待身份时无需分配闭包或将蜜蜂放进全局队列。 */
	private final Consumer<ConfigurableBee> joinParticles = this::spawnJoinParticles;

	/**
	 * PB12 可能先加入客户端世界，再从实体数据包取得蜂种。每只蜂只处理首次非空身份。
	 * 例如，加入时蜂种为空的铁蜂在首次同步后便结束等待，之后改为万象也不会补发粒子。
	 */
	public interface ClientBeeJoin {
		/** 由客户端加入事件登记一次，蜂种已经就绪时立即回调。 */
		void productivebeesgenesis$onClientJoin(Consumer<ConfigurableBee> onFirstType);
	}

	// ========== 公共辅助方法 ==========

	/**
	 * HSV → RGB 转换（复用数组版本，降低 GC 压力）
	 *
	 * @param h 色相 0-360
	 * @param s 饱和度 0-1
	 * @param v 明度 0-1
	 * @param out 复用的输出数组，长度至少 3
	 * @return 传入的 out 数组本身（{r, g, b}，取值 0-1）
	 */
	protected static float[] hsvToRgb(float h, float s, float v, float[] out) {
		float c = v * s;
		float x = c * (1 - Math.abs(((h / 60) % 2) - 1));
		float m = v - c;

		float r, g, b;
		if (h < 60)       { r = c; g = x; b = 0; }
		else if (h < 120) { r = x; g = c; b = 0; }
		else if (h < 180) { r = 0; g = c; b = x; }
		else if (h < 240) { r = 0; g = x; b = c; }
		else if (h < 300) { r = x; g = 0; b = c; }
		else              { r = c; g = 0; b = x; }

		out[0] = r + m;
		out[1] = g + m;
		out[2] = b + m;
		return out;
	}

	// ========== 模板方法：事件处理框架 ==========

	/**
	 * 客户端 LevelTick 模板 — 跳帧粒子生成
	 * <p>
	 * 流程：客户端世界过滤（首行守卫）→ 配置开关 → 跳帧 → 遍历实体 → 按子类颜色/速度生成粒子。
	 * 计数器放在 ClientLevel 检查之后，避免被服务端维度事件干扰。
	 * <p>
	 * 随机数调用顺序与原实现一致，保证粒子序列与视觉效果完全不变。
	 *
	 * @param event LevelTick.Post 事件
	 */
	protected void handleClientTick(LevelTickEvent event) {
        if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) return;
		// 前置客户端守卫：集成服务器中本事件也在 Server thread 触发（每维度每 tick），
		// 任何配置读取（尤其 CLIENT 配置的跨线程访问）必须位于 isClientSide 判定之后
		Level level = event.level;
		if (!level.isClientSide()) return;
		// 服务端配置禁用万象创世时，客户端不渲染特效
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled()) return;
		if (!ModConfig.CLIENT.particleEffectEnabled.get()) return;

		particleTickCounter++;
		if (particleTickCounter % getParticleInterval() != 0) return;

		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null) return;

		long time = System.currentTimeMillis();
		int count = ModConfig.CLIENT.particleCount.get();
		float horizontalScale = getParticleHorizontalScale();
		float verticalRange = getParticleVerticalRange();
		float verticalMin = getParticleVerticalMin();
		float glowVy = getGlowParticleVerticalVelocity();
		ThreadLocalRandom rng = ThreadLocalRandom.current();

		for (Entity entity : mc.level.entitiesForRendering()) {
			if (!(entity instanceof ConfigurableBee bee)) continue;
			if (!productivebeesgenesis$isTargetBee(bee)) continue;

			Vec3 pos = entity.position();
			for (int i = 0; i < count; i++) {
				double offsetX = (rng.nextDouble() - 0.5) * 1.5;
				double offsetY = rng.nextDouble() * 1.2 + 0.2;
				double offsetZ = (rng.nextDouble() - 0.5) * 1.5;

				float[] color = getTickParticleColor(time, rng);
				mc.level.addParticle(
						new DustParticleOptions(new Vector3f(color[0], color[1], color[2]), TICK_PARTICLE_SCALE),
						pos.x + offsetX, pos.y + offsetY, pos.z + offsetZ,
						(rng.nextDouble() - 0.5) * horizontalScale,
						rng.nextDouble() * verticalRange + verticalMin,
						(rng.nextDouble() - 0.5) * horizontalScale
				);

				// 8% 概率生成发光大颗粒
				if (rng.nextInt(GLOW_PARTICLE_CHANCE) == 0) {
					float[] glowColor = getGlowParticleColor(rng);
					mc.level.addParticle(
							new DustParticleOptions(new Vector3f(glowColor[0], glowColor[1], glowColor[2]), GLOW_PARTICLE_SCALE),
							pos.x + offsetX, pos.y + offsetY + 0.3, pos.z + offsetZ,
							0, glowVy, 0
					);
				}
			}
		}
	}

	/** PB 身体层已经准备好实际模型和姿态；光晕只增加比例与每个顶点的颜色。 */
	protected void renderGlow(ProductiveBee bee, EntityModel<ProductiveBee> model, PoseStack poseStack,
			MultiBufferSource buffers, int packedLight, ResourceLocation texture) {
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled() || !ModConfig.CLIENT.glowEnabled.get()
				|| !(bee instanceof ConfigurableBee configurable) || !productivebeesgenesis$isTargetBee(configurable)) {
			return;
		}
		float[] color = getColor(System.currentTimeMillis());
		int argb = Math.round(getGlowAlpha() * 255) << 24
				| Math.round(color[0] * 255) << 16
				| Math.round(color[1] * 255) << 8
				| Math.round(color[2] * 255);
		poseStack.pushPose();
		try {
			float scale = getScaleMultiplier();
			poseStack.scale(scale, scale, scale);
			model.renderToBuffer(poseStack, buffers.getBuffer(RenderType.entityTranslucent(texture)),
					packedLight, OverlayTexture.NO_OVERLAY, color[0], color[1], color[2], getGlowAlpha());
		} finally {
			poseStack.popPose();
		}
	}


	/**
	 * 实体加入世界模板 — 粒子爆发
	 * <p>
	 * 仅客户端执行，按子类颜色生成 {@value #JOIN_LEVEL_PARTICLE_COUNT} 个环形扩散粒子。
	 *
	 * @param event EntityJoinLevelEvent 事件
	 */
	protected void handleEntityJoinLevel(EntityJoinLevelEvent event) {
		// 前置客户端守卫（与 handleClientTick 同理）：服务端实体加入事件先于配置读取拒绝
		if (!event.getLevel().isClientSide()) return;
		// 服务端配置禁用万象创世时，客户端不渲染特效
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled()) return;

		if (event.getEntity() instanceof ConfigurableBee bee && bee instanceof ClientBeeJoin join) {
			join.productivebeesgenesis$onClientJoin(joinParticles);
		}
	}

	/** 同步期间可能已经切换世界、移除蜜蜂或关闭万象特效。 */
	private void spawnJoinParticles(ConfigurableBee bee) {
		Level level = bee.level();
		if (!level.isClientSide() || bee.isRemoved() || level != Minecraft.getInstance().level) return;
		if (!MyriadCreationsEventHandler.isMyriadCreationsEnabled() || !productivebeesgenesis$isTargetBee(bee)) return;

		Vec3 pos = bee.position();
		ThreadLocalRandom rng = ThreadLocalRandom.current();
		for (int i = 0; i < JOIN_LEVEL_PARTICLE_COUNT; i++) {
			float[] color = getJoinLevelParticleColor(i, JOIN_LEVEL_PARTICLE_COUNT);
			double speed = rng.nextDouble() * 0.5;
			double angle = rng.nextDouble() * Math.PI * 2;

			level.addParticle(
					new DustParticleOptions(new Vector3f(color[0], color[1], color[2]), TICK_PARTICLE_SCALE),
					pos.x, pos.y + 0.5, pos.z,
					Math.cos(angle) * speed,
					rng.nextDouble() * 0.5 + 0.2,
					Math.sin(angle) * speed
			);
		}
	}

	/**
	 * Productive Bees 12 exposes the bee identity as a String, while the Genesis
	 * handler stores its target as a ResourceLocation. Resolve both through the
	 * designer migration table so renamed bees keep their client effects.
	 */
	private boolean productivebeesgenesis$isTargetBee(ConfigurableBee bee) {
		String actual = BeeDesignerIdentity.migrate(bee.getBeeType());
		return getBeeType().toString().equals(actual);
	}

	// ========== 抽象方法：子类提供差异化参数与逻辑 ==========

	/** 处理器对应的蜜蜂类型 ID */
	protected abstract ResourceLocation getBeeType();

	/** 当前时间对应的主色（用于发光轮廓与 Mixin 颜色注入） */
	protected abstract float[] getColor(long time);

	/** 粒子生成跳帧间隔（tick） */
	protected abstract int getParticleInterval();

	/** 发光轮廓放大倍数 */
	protected abstract float getScaleMultiplier();

	/** 发光轮廓透明度 */
	protected abstract float getGlowAlpha();

	/** tick 粒子颜色（由子类按时间和随机源决定） */
	protected abstract float[] getTickParticleColor(long time, ThreadLocalRandom rng);

	/** 发光大颗粒颜色 */
	protected abstract float[] getGlowParticleColor(ThreadLocalRandom rng);

	/** 实体加入世界时第 index 个粒子颜色（共 total 个） */
	protected abstract float[] getJoinLevelParticleColor(int index, int total);

	/** tick 粒子水平速度缩放（速度 = (random-0.5) * scale） */
	protected abstract float getParticleHorizontalScale();

	/** tick 粒子垂直速度区间长度（速度 = random * range + min） */
	protected abstract float getParticleVerticalRange();

	/** tick 粒子垂直速度下限 */
	protected abstract float getParticleVerticalMin();

	/** 发光大颗粒垂直速度 */
	protected abstract float getGlowParticleVerticalVelocity();
}
