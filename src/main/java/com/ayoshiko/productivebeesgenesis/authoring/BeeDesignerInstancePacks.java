package com.ayoshiko.productivebeesgenesis.authoring;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraftforge.event.AddPackFindersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** 同一实例安装目录同时提供服务端蜂种数据与客户端名称；每次资源仓库刷新重新发现。 */
@EventBusSubscriber(modid = ProductiveBeesGenesis.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
public final class BeeDesignerInstancePacks {
	private BeeDesignerInstancePacks() {
	}

	@SubscribeEvent
	public static void addPacks(AddPackFindersEvent event) {
		Path directory = FMLPaths.GAMEDIR.get().toAbsolutePath().normalize().resolve("datapacks/bee-designer");
		event.addRepositorySource(consumer -> {
			if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
				return;
			}
			try {
				if (!directory.toRealPath().equals(directory)) {
					throw new IOException("Linked bee installation directory: " + directory);
				}
				Pack pack = Pack.readMetaAndCreate("bee-designer/installed", Component.literal("Bee Designer"), true,
						id -> new PathPackResources(id, directory, true), event.getPackType(), Pack.Position.TOP, PackSource.BUILT_IN);
				if (pack == null) {
					throw new IOException("Invalid installed bee pack: " + directory);
				}
				consumer.accept(pack);
			} catch (IOException failure) {
				ProductiveBeesGenesis.LOGGER.error("Cannot load instance bee packs from {}", directory, failure);
			}
		});
	}
}
