package com.ayoshiko.productivebeesgenesis.mixin;

import com.ayoshiko.productivebeesgenesis.config.ServerConfigMigrationService;
import com.ayoshiko.productivebeesgenesis.config.ServerConfigRuntime;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.spongepowered.asm.mixin.Mixin;

/** Forge 在派发 AboutToStart 事件前加载并自动保存 SERVER 文件，迁移必须在此之前完成。 */
@Mixin(value = ServerLifecycleHooks.class, remap = false)
public abstract class ServerConfigLifecycleMixin {
	@WrapMethod(method = "handleServerAboutToStart", require = 1)
	private static boolean productivebeesgenesis$prepareConfigs(MinecraftServer server, Operation<Boolean> original) {
		try {
			ServerConfigRuntime.beginServer(server);
			ServerConfigMigrationService.prepareForServer(server);
			boolean accepted = original.call(server);
			if (accepted) ServerConfigRuntime.finishServerStart(server);
			else ServerConfigRuntime.endServer(server);
			return accepted;
		} catch (RuntimeException | Error failure) {
			try {
				ServerConfigRuntime.endServer(server);
			} catch (RuntimeException | Error cleanupFailure) {
				failure.addSuppressed(cleanupFailure);
			}
			throw failure;
		}
	}
}
