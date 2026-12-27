package com.ayoshiko.productivebeesgenesis.resource;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import com.ayoshiko.productivebeesgenesis.api.resource.RegisterResourceHostsEvent;
import com.ayoshiko.productivebeesgenesis.api.resource.ResourceHostAdapter;
import com.ayoshiko.productivebeesgenesis.port.ForgeJdteAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;

/** 常驻注册入口不链接 JDTE／JDT 类；实际生产桥只由已核对版本的 Mixin 实现。 */
@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID)
public final class JdteResourceIntegration {
	private JdteResourceIntegration() {}

	public interface Host {
		boolean productivebeesgenesis$hasLiveResourceWork();
		boolean productivebeesgenesis$canAccessResources(ServerPlayer player);
	}

	@SubscribeEvent
	public static void register(RegisterResourceHostsEvent event) {
		if (ModList.get().isLoaded("jdte") && JdteResourceMixinContract.publicApiSupported()) {
			JdtePublicResourceBridge.register(event);
			return;
		}
		var jdte = ModList.get().getModContainerById("jdte");
		if (jdte.isEmpty() || !JdteResourceMixinContract.supported(jdte.get().getModInfo().getVersion().toString())) return;
		var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.get(new ResourceLocation("jdte:bio_factory"));
		if (type == null) return;
		// 此处已进入服务器注册期。只有变换后的真实宿主和所有延迟访问入口均可用时才接受绑定。
		try {
			var factory = Class.forName(JdteResourceMixinContract.TARGET.replace('/', '.'), false,
					JdteResourceIntegration.class.getClassLoader());
			if (!Host.class.isAssignableFrom(factory)) {
				ProductiveBeesGenesis.LOGGER.error("JDTE bio factory resource Mixin missing, refusing host registration");
				return;
			}
			ForgeJdteAccess.forFactory(factory);
		} catch (ClassNotFoundException | RuntimeException | LinkageError failure) {
			ProductiveBeesGenesis.LOGGER.error("JDTE bio factory access unavailable, refusing host registration", failure);
			return;
		}
		event.register(type, new ResourceHostAdapter() {
			@Override public boolean ready(BlockEntity host) { return host instanceof Host; }
			@Override public boolean canAccess(ServerPlayer player, BlockEntity host) {
				return host instanceof Host bridge && bridge.productivebeesgenesis$canAccessResources(player);
			}
			@Override public boolean hasLiveWork(BlockEntity host) {
				return !(host instanceof Host bridge) || bridge.productivebeesgenesis$hasLiveResourceWork();
			}
		});
	}

	@SubscribeEvent
	public static void serverStarting(net.minecraftforge.event.server.ServerAboutToStartEvent event) {
		if (ModList.get().isLoaded("jdte") && JdteResourceMixinContract.publicApiSupported()) JdtePublicResourceBridge.install();
	}
}
