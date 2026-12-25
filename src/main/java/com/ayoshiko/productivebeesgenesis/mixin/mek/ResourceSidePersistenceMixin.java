package com.ayoshiko.productivebeesgenesis.mixin.mek;

import com.ayoshiko.productivebeesgenesis.logistics.GenesisTileComponentEjector;
import com.ayoshiko.productivebeesgenesis.resource.ResourceSidePersistence;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.api.SerializationConstants;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** MEK 存档、机器物品及配置卡的共同持续数据入口；只处理 Genesis 宿主。 */
@Mixin(value = TileEntityMekanism.class, remap = false)
public abstract class ResourceSidePersistenceMixin {
    // MEK 的弹出器物品附件只保留颜色和输入设置。交接凭据留在原来的方块实体字段中。
    @WrapMethod(method = "removeComponentsFromTag", require = 1)
    private void productivebeesgenesis$keepOutputCustody(CompoundTag data, Operation<Void> original) {
        Tag custody = ResourceSidePersistence.machine((TileEntityMekanism) (Object) this)
                ? GenesisTileComponentEjector.savedCustody(data) : null;
        original.call(data);
        if (custody == null) return;
        CompoundTag ejector = data.getCompound(SerializationConstants.COMPONENT_EJECTOR);
        if (!ejector.contains(GenesisTileComponentEjector.OUTPUT_CUSTODY)) {
            ejector.put(GenesisTileComponentEjector.OUTPUT_CUSTODY, custody);
            data.put(SerializationConstants.COMPONENT_EJECTOR, ejector);
        }
    }

    @Inject(method = "writeSustainedData", at = @At("TAIL"))
    private void productivebeesgenesis$writeNativeSides(HolderLookup.Provider provider, CompoundTag data, CallbackInfo result) {
        ResourceSidePersistence.write((TileEntityMekanism) (Object) this, data);
    }
    @Inject(method = "readSustainedData", at = @At("TAIL"))
    private void productivebeesgenesis$readNativeSides(HolderLookup.Provider provider, CompoundTag data, CallbackInfo result) {
        ResourceSidePersistence.read((TileEntityMekanism) (Object) this, data);
    }
}
