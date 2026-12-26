package com.ayoshiko.productivebeesgenesis;

import com.ayoshiko.productivebeesgenesis.apiary.MekApiaryContainer;
import com.ayoshiko.productivebeesgenesis.apiary.client.BeeEntityCache;
import com.ayoshiko.productivebeesgenesis.apiary.client.GuiMekApiary;
import com.ayoshiko.productivebeesgenesis.apiary.client.GuiMekApiaryFactory;
import com.ayoshiko.productivebeesgenesis.client.ClientDevModeState;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.AbstractBakedModelCosmic;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.BakedModelHalo;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.CosmicRenderQueue;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.CosmicShaders;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.GeometryLoaderCosmic;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.GeometryLoaderHalo;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.GeometryLoaderHell;
import com.ayoshiko.productivebeesgenesis.client.render.cosmic.IrisCompat;
import com.ayoshiko.productivebeesgenesis.client.screen.CustomConfigScreenFactory;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiExtraMekCentrifugeFactory;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.client.screen.GuiMekCentrifugeFactory;
import com.ayoshiko.productivebeesgenesis.client.screen.authoring.BeeDesignerClient;
import com.ayoshiko.productivebeesgenesis.compat.emextras.EMEMenuTypeRegistration;
import com.ayoshiko.productivebeesgenesis.compat.emextras.client.gui.GuiEMExtraMekCentrifugeFactory;
import com.ayoshiko.productivebeesgenesis.compat.mekanism_extras.MEMenuTypeRegistration;
import com.ayoshiko.productivebeesgenesis.config.ClientConfigMigrationService;
import com.ayoshiko.productivebeesgenesis.config.ModConfig;
import com.ayoshiko.productivebeesgenesis.config.ServerConfigRuntime;
import com.ayoshiko.productivebeesgenesis.init.ModMenuTypes;
import com.ayoshiko.productivebeesgenesis.mek.MekCompatHooks;
import com.ayoshiko.productivebeesgenesis.util.CentrifugeRecipeIndex;
import com.ayoshiko.productivebeesgenesis.util.SharedPbRecipeCache;
import mekanism.common.inventory.container.tile.MekanismTileContainer;
import mekanism.common.tile.factory.TileEntityFactory;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RecipesUpdatedEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLConstructModEvent;
import net.minecraftforge.fml.config.ConfigTracker;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.event.TextureStitchEvent;


/**
	 * 资源蜜蜂：创世模组客户端专用初始化
	 * <br/>
	 * 注册配置屏幕工厂和MEK离心机Screen映射。
	 * Screen注册使用RegisterMenuScreensEvent，与Mekanism的注册方式一致。
	 */
@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class ProductiveBeesGenesisClient {
	private static long resourceGeneration;

	@SubscribeEvent
	public static void onConstruct(FMLConstructModEvent event) {
		// Forge corrects unknown keys before it fires ModConfigEvent.Loading.
		ConfigTracker.INSTANCE.fileMap().values().stream()
				.filter(config -> config.getSpec() == ModConfig.CLIENT_SPEC)
				.findFirst().ifPresent(config -> ClientConfigMigrationService.captureBeforeCorrection(
						FMLPaths.CONFIGDIR.get().resolve(config.getFileName())));
	}

	@SubscribeEvent
	public static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(BeeDesignerClient::initialize);
		ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
				() -> new ConfigScreenHandler.ConfigScreenFactory((minecraft, parent) ->
						new CustomConfigScreenFactory().createScreen(null, parent)));
		event.enqueueWork(ScreenRegistry::registerScreens);
	}

	@SubscribeEvent
	public static void onReloadListeners(RegisterClientReloadListenersEvent event) {
		event.registerReloadListener((ResourceManagerReloadListener) manager -> {
			BeeEntityCache.clearCache();
			CosmicRenderQueue.clear();
			IrisCompat.reset();
			resourceGeneration++;
		});
	}

	public static long resourceGeneration() {
		return resourceGeneration;
	}

	@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID, value = Dist.CLIENT)
	public static final class WorldCacheLifecycle {
		private static Connection activeConnection;

		@SubscribeEvent
		public static void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
			Connection connection = event.getConnection();
			if (connection == null) return;
			if (activeConnection != connection) {
				activeConnection = connection;
				ClientDevModeState.update(false, java.util.Map.of());
			}
			if (ServerConfigRuntime.beginConnection(connection, Minecraft.getInstance())) {
				clearRemoteCaches();
			}
		}

		@SubscribeEvent
		public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
			if (event.getConnection() != activeConnection) return;
			activeConnection = null;
			ClientDevModeState.update(false, java.util.Map.of());
			BeeEntityCache.clearCache();
			CosmicRenderQueue.clear();
			if (ServerConfigRuntime.endConnection(event.getConnection())) {
				clearRemoteCaches();
			}
		}

		private static void clearRemoteCaches() {
			BeeEntityCache.clearCache();
			CentrifugeRecipeIndex.clear();
			SharedPbRecipeCache.invalidate();
		}

		@SubscribeEvent
		public static void onRecipesUpdated(RecipesUpdatedEvent event) {
			var client = Minecraft.getInstance().getConnection();
			if (client != null && client.getRecipeManager() == event.getRecipeManager()) {
				rebuildCentrifugeIndex();
			}
		}

		@SubscribeEvent
		public static void onLevelUnload(LevelEvent.Unload event) {
			if (event.getLevel().isClientSide()) {
				BeeEntityCache.clearCache();
				CosmicRenderQueue.clear();
			}
		}
	}

	/**
	 * Screen注册事件处理器
	 * <br/>
	 * 使用@EventBusSubscriber注册到MOD事件总线，仅在客户端执行。
	 */
	@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID, value = Dist.CLIENT)
	public static final class ScreenRegistry {
		@SuppressWarnings({"rawtypes", "unchecked"})
		public static void registerScreens() {
			// 基础MEK离心机Screen
			MenuScreens.register(ModMenuTypes.MEK_CENTRIFUGE.get(), GuiMekCentrifuge::new);

			// MEK通用机械蜂箱Screen
			// 使用 lambda 而非方法引用：GuiMekApiary 已泛型化，方法引用无法推断类型参数
			MenuScreens.register(ModMenuTypes.MEK_APIARY.get(),
					(MekApiaryContainer menu, Inventory inv, Component title) -> new GuiMekApiary<>(menu, inv, title));

			// 工厂版MEK通用机械蜂箱Screen（4个等级共用，运行时根据 tile.getTier() 区分）
			MenuScreens.register(ModMenuTypes.MEK_APIARY_FACTORY.get(), GuiMekApiaryFactory::new);

			// 工厂版MEK离心机Screen  需要类型转换
			MenuScreens.register((MenuType) ModMenuTypes.MEK_CENTRIFUGE_FACTORY.get(),
					(MenuScreens.ScreenConstructor) (menu, inv, title) ->
							new GuiMekCentrifugeFactory(
									(MekanismTileContainer<TileEntityFactory<?>>) (MekanismTileContainer<?>) menu,
									inv, title));

			// ME扩展版离心机工厂Screen — 仅当 MekanismExtras 加载时注册
			if (MekCompatHooks.isMekanismExtrasLoaded()) {
				MenuScreens.register(MEMenuTypeRegistration.ME_CENTRIFUGE_FACTORY.get(), GuiExtraMekCentrifugeFactory::new);
			}

			// EME扩展版离心机工厂Screen — 仅当 EvolvedMekanismExtras 加载时注册
			if (MekCompatHooks.isEvolvedMekanismExtrasLoaded()) {
				MenuScreens.register(EMEMenuTypeRegistration.EME_CENTRIFUGE_FACTORY.get(), GuiEMExtraMekCentrifugeFactory::new);
			}
		}
	}

	/**
	 * Cosmic 渲染系统注册
	 * <br/>
	 * 使用@EventBusSubscriber注册到MOD事件总线，仅在客户端执行。
	 * 负责注册：
	 * <ol>
	 *   <li>cosmic 几何加载器（ModelEvent.RegisterGeometryLoaders）</li>
	 *   <li>cosmic 着色器（RegisterShadersEvent）</li>
	 *   <li>cosmic 纹理 UV 采集（TextureStitchEvent.Post）</li>
	 * </ol>
	 */
	@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
	public static final class CosmicRenderRegistry {
		@SubscribeEvent
		public static void onRegisterGeometryLoaders(ModelEvent.RegisterGeometryLoaders event) {
			event.register("cosmic",
				new GeometryLoaderCosmic());
			event.register("halo",
				new GeometryLoaderHalo());
			event.register("hell",
				new GeometryLoaderHell());
		}

		@SubscribeEvent
		public static void onRegisterShaders(RegisterShadersEvent event) {
			CosmicShaders.onRegisterShaders(event);
		}

		@SubscribeEvent
		public static void onTextureAtlasStitched(TextureStitchEvent.Post event) {
			if (!event.getAtlas().location().equals(InventoryMenu.BLOCK_ATLAS)) return;
			CosmicShaders.onTextureAtlasStitched(event);
			// 失效 halo 四边形缓存：图集重建后 UV 可能变化，旧缓存会导致 halo 渲染错位或采样错误纹理
			BakedModelHalo.invalidateCache();
			// 失效 cosmic 烘焙四边形缓存：图集重建后 atlasSprites 的 UV 变化，旧 bakedQuads 会采样错误纹理
			AbstractBakedModelCosmic.invalidateCache();
		}

	}

	@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID, value = Dist.CLIENT)
	public static final class CosmicRenderEvents {
		@SubscribeEvent
		public static void onRenderTick(TickEvent.RenderTickEvent event) {
			CosmicShaders.cosmicInventoryRender = false;
			if (event.phase == TickEvent.Phase.START) {
				CosmicRenderQueue.beginFrame();
			} else {
				CosmicRenderQueue.clear();
			}
		}

		@SubscribeEvent
		public static void onRenderLevelAfterLevel(RenderLevelStageEvent event) {
			if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
				// 强制重置 GUI 渲染标志：防止 ScreenEvent.Render.Pre 设为 true 后 Post 未触发（异常情况）导致标志位卡在 true。
				// AFTER_LEVEL 阶段一定处于世界渲染，不应使用 GUI 模式的固定视角参数。
				CosmicShaders.cosmicInventoryRender = false;
				CosmicRenderQueue.renderAll();
			}
		}

		/**
		 * GUI 屏幕渲染前事件
		 * <br/>
		 * 设置 cosmicInventoryRender 标志为 true，使 cosmic 渲染使用固定视角参数（scale=100）。
		 * 这确保 GUI 中物品的星空效果呈现静态星空而非动态视角流动。
		 */
		@SubscribeEvent
		public static void onScreenRenderPre(ScreenEvent.Render.Pre event) {
			CosmicShaders.cosmicInventoryRender = true;
		}

		/**
		 * GUI 屏幕渲染后事件
		 * <br/>
		 * 重置 cosmicInventoryRender 标志为 false，恢复世界模式的动态视角参数。
		 */
		@SubscribeEvent
		public static void onScreenRenderPost(ScreenEvent.Render.Post event) {
			CosmicShaders.cosmicInventoryRender = false;
		}
	}

	/** 标签与配方分批到达时只发布当前远端连接的索引。集成服共享索引由服务器发布。 */
	public static void rebuildCentrifugeIndex() {
		var client = Minecraft.getInstance().getConnection();
		if (client != null && !client.getConnection().isMemoryConnection()) {
			ProductiveBeesGenesis.acceptRecipeManager(client.getRecipeManager(), true);
		}
	}
}
