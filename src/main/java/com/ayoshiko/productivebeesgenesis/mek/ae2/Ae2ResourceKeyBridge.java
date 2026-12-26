package com.ayoshiko.productivebeesgenesis.mek.ae2;

import appeng.api.stacks.AEKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceLocation;

/** 将已验证资源身份投影为对应桥的 ME 键，不持有可变资源栈或复制账户余额。 */
public final class Ae2ResourceKeyBridge {
	private static final ResourceLocation CHEMICAL = new ResourceLocation("productivebeesgenesis:chemical");
	private static final ResourceLocation APPMEK = new ResourceLocation("appmek:chemical");

	private Ae2ResourceKeyBridge() {}

	/** 按资源自身种类选择已安装桥；无桥时保留账户中的原始身份与数量。 */
	public static AEKey resolve(HolderLookup.Provider registries, ResourceKey resource) {
		// Forge 1.20.1 没有对应的经验与灵魂 ME 键。保持账本身份，灵魂可经原生网络输出。
		if (ResourceTypes.EXPERIENCE.equals(resource) || ResourceTypes.SOUL.equals(resource)) return null;
		var tier = ResourceTypes.lightningTier(resource);
		if (tier != null) {
			if (!ResourceTypes.available(resource)) return null;
			// LightningKey 的 primary key 是 Tier 枚举，不是 AEKey 自身。先严格使用原生类型，
			// 再核对 ID、primary key 和完整 NBT，避免把错误键投影到闪电账户。
			var type = appeng.api.stacks.AEKeyTypes.get(new ResourceLocation("ae2lt:lightning"));
			if (type == null || !type.getId().equals(new ResourceLocation("ae2lt:lightning"))) return null;
			var key = type.loadKeyFromTag(resource.payload());
			var expected = "high_voltage".equals(tier)
					? com.moakiee.ae2lt.me.key.LightningKey.Tier.HIGH_VOLTAGE
					: com.moakiee.ae2lt.me.key.LightningKey.Tier.EXTREME_HIGH_VOLTAGE;
			return key != null && key.getType() == type
					&& key.getId().equals(new ResourceLocation("ae2lt:" + tier + "_lightning"))
					&& key.getPrimaryKey() == expected
					&& key.toTag() != null && key.toTag().equals(resource.payload()) ? key : null;
		}
		if (com.ayoshiko.productivebeesgenesis.resource.ResourceTypes.aeKeyType(resource) != null) {
			return Ae2GenericResourceBridge.resolve(registries, resource);
		}
		if (com.ayoshiko.productivebeesgenesis.resource.ResourceTypes.AIR.equals(resource)) {
			if (!com.ayoshiko.productivebeesgenesis.resource.ResourceTypes.available(resource)) return null;

			var type = appeng.api.stacks.AEKeyTypes.get(new ResourceLocation("appliedpneumatics:air_type"));
			if (type == null) return null;
			var key = type.loadKeyFromTag( resource.payload());
			return key != null && key.getType() == type
					&& key.getId().equals(new ResourceLocation("appliedpneumatics:air_key"))
					&& key.getPrimaryKey() == key ? key : null;
		}
		if (com.ayoshiko.productivebeesgenesis.resource.ResourceTypes.FE.equals(resource)) {
			return AppliedFluxIntegrationLoader.isAppliedFluxLoaded() ? Ae2ResourceEnergyBridge.fe() : null;
		}
		if (com.ayoshiko.productivebeesgenesis.resource.ResourceTypes.SOURCE.equals(resource)) {
			if (!net.minecraftforge.fml.ModList.get().isLoaded("ars_nouveau")
					|| !net.minecraftforge.fml.ModList.get().isLoaded("arseng")) return null;

			var type = appeng.api.stacks.AEKeyTypes.get(new ResourceLocation("arseng:source"));
			if (type == null) return null;
			var key = type.loadKeyFromTag( resource.payload());
			return key != null && key.getType() == type
					&& key.getId().equals(new ResourceLocation("ars_nouveau:source"))
					&& key.getPrimaryKey() == key ? key : null;
		}
		return net.minecraftforge.fml.ModList.get().isLoaded("appmek") ? chemical(registries, resource) : null;
	}

	public static AEKey chemical(HolderLookup.Provider registries, ResourceKey resource) {
		if (!resource.kind().equals(CHEMICAL) || resource.version() != 1) return null;
		var payload = resource.payload();
		if (!payload.getAllKeys().equals(java.util.Set.of("id"))) return null;
		var id = ResourceLocation.tryParse(payload.getString("id"));
		if (id == null || id.toString().equals("mekanism:empty") || !com.ayoshiko.productivebeesgenesis.port.ForgeChemicals.REGISTRY.containsKey(id)) return null;

		var type = appeng.api.stacks.AEKeyTypes.get(APPMEK);
		if (type == null) return null;
		// 直接使用该类型的 codec；禁止通用 AEKey codec 的 Missing Content 物品回退。
		var nativePayload=com.ayoshiko.productivebeesgenesis.port.ForgeChemicals.stack(com.ayoshiko.productivebeesgenesis.port.ForgeChemicals.REGISTRY.get(id),1).write(new net.minecraft.nbt.CompoundTag());
        nativePayload.putByte("t",(byte)com.ayoshiko.productivebeesgenesis.port.ForgeChemicals.kind(com.ayoshiko.productivebeesgenesis.port.ForgeChemicals.REGISTRY.get(id)));
        var key = type.loadKeyFromTag(nativePayload);
		return key != null && key.getType() == type && key.getId().equals(id)
				&& key.getPrimaryKey() == com.ayoshiko.productivebeesgenesis.port.ForgeChemicals.REGISTRY.get(id) ? key : null;
	}
}
