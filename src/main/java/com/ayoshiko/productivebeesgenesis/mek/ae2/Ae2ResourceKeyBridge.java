package com.ayoshiko.productivebeesgenesis.mek.ae2;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.AEKeyTypes;
import com.ayoshiko.productivebeesgenesis.port.ForgeChemicals;
import com.ayoshiko.productivebeesgenesis.resource.ResourceKey;
import com.ayoshiko.productivebeesgenesis.resource.ResourceTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;
import org.jetbrains.annotations.Nullable;

/** 将已验证资源身份投影为对应桥的 ME 键，不持有可变资源栈或复制账户余额。 */
public final class Ae2ResourceKeyBridge {
	private static final ResourceLocation APPMEK = ResourceLocation.parse("appmek:chemical");
	private static final ResourceLocation LIGHTNING = ResourceLocation.parse("ae2lt:lightning");
	private static final ResourceLocation AIR_TYPE = ResourceLocation.parse("appliedpneumatics:air_type");
	private static final ResourceLocation AIR_KEY = ResourceLocation.parse("appliedpneumatics:air_key");
	private static final ResourceLocation SOURCE_TYPE = ResourceLocation.parse("arseng:source");
	private static final ResourceLocation SOURCE_KEY = ResourceLocation.parse("ars_nouveau:source");

	private Ae2ResourceKeyBridge() {}

	/** AE2 15 的 get 在类型未注册时抛异常。枚举当前注册表，避免缓存尚未注册的桥或掩盖 codec 错误。 */
	@Nullable
	static AEKeyType registeredType(ResourceLocation id) {
		for (var type : AEKeyTypes.getAll()) {
			if (id.equals(type.getId())) return type;
		}
		return null;
	}

	/** 按资源自身种类选择已安装桥；无桥时保留账户中的原始身份与数量。 */
	@Nullable
	public static AEKey resolve(HolderLookup.Provider registries, ResourceKey resource) {
		if (ResourceTypes.EXPERIENCE.equals(resource) || ResourceTypes.SOUL.equals(resource)) return null;
		var tier = ResourceTypes.lightningTier(resource);
		if (tier != null) {
			if (!ResourceTypes.available(resource)) return null;
			var type = registeredType(LIGHTNING);
			if (type == null) return null;
			// LightningKey 的主键是电压枚举。必须同时核对 ID、枚举和完整 NBT。
			var key = type.loadKeyFromTag(resource.payload());
			var expected = "high_voltage".equals(tier)
					? com.moakiee.ae2lt.me.key.LightningKey.Tier.HIGH_VOLTAGE
					: com.moakiee.ae2lt.me.key.LightningKey.Tier.EXTREME_HIGH_VOLTAGE;
			return key != null && key.getType() == type && type.contains(key)
					&& key.getId().equals(ResourceLocation.parse("ae2lt:" + tier + "_lightning"))
					&& key.getPrimaryKey() == expected && resource.payload().equals(key.toTag()) ? key : null;
		}
		if (ResourceTypes.aeKeyType(resource) != null) {
			return Ae2GenericResourceBridge.resolve(registries, resource);
		}
		if (ResourceTypes.AIR.equals(resource)) {
			return ResourceTypes.available(resource) ? singleton(resource, AIR_TYPE, AIR_KEY) : null;
		}
		if (ResourceTypes.FE.equals(resource)) {
			return AppliedFluxIntegrationLoader.isAppliedFluxLoaded() ? Ae2ResourceEnergyBridge.fe() : null;
		}
		if (ResourceTypes.SOURCE.equals(resource)) {
			return ResourceTypes.available(resource) ? singleton(resource, SOURCE_TYPE, SOURCE_KEY) : null;
		}
		return ModList.get().isLoaded("appmek") ? chemical(registries, resource) : null;
	}

	@Nullable
	private static AEKey singleton(ResourceKey resource, ResourceLocation typeId, ResourceLocation keyId) {
		var type = registeredType(typeId);
		if (type == null) return null;
		var key = type.loadKeyFromTag(resource.payload());
		return key != null && key.getType() == type && type.contains(key) && keyId.equals(key.getId())
				&& key.getPrimaryKey() == key && resource.payload().equals(key.toTag()) ? key : null;
	}

	@Nullable
	public static AEKey chemical(HolderLookup.Provider registries, ResourceKey resource) {
		var id = ResourceTypes.chemicalId(resource);
		if (id == null || !ForgeChemicals.REGISTRY.containsKey(id)) return null;
		var type = registeredType(APPMEK);
		if (type == null) return null;
		// AppMek 1.20.1 在栈 NBT 中额外存放化学品种类，四个注册表不能混用。
		var chemical = ForgeChemicals.REGISTRY.get(id);
		var nativePayload = ForgeChemicals.stack(chemical, 1).write(new CompoundTag());
		nativePayload.putByte("t", (byte) ForgeChemicals.kind(chemical));
		var key = type.loadKeyFromTag(nativePayload);
		return key != null && key.getType() == type && type.contains(key) && id.equals(key.getId())
				&& key.getPrimaryKey() == chemical ? key : null;
	}
}
