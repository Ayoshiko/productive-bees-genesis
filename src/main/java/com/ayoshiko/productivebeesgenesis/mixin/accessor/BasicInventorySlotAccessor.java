package com.ayoshiko.productivebeesgenesis.mixin.accessor;

import mekanism.common.inventory.slot.BasicInventorySlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 访问 Mekanism 10.7.19.85 的真实槽容量与库存字段。
 * 容量用于本模组堆叠倍率，current 用于失败后的实际库存核验。
 */
@Mixin(value = BasicInventorySlot.class, remap = false)
public interface BasicInventorySlotAccessor {
    @org.spongepowered.asm.mixin.gen.Accessor("limit") int productivebeesgenesis$getLimit();
    @org.spongepowered.asm.mixin.gen.Accessor("obeyStackLimit") boolean productivebeesgenesis$getObeyStackLimit();
    @org.spongepowered.asm.mixin.gen.Accessor("obeyStackLimit") void productivebeesgenesis$setObeyStackLimit(boolean value);
    @Invoker("setStackUnchecked") void productivebeesgenesis$setStackUnchecked(ItemStack stack);

    /** 本地执行抛错后核对真实库存，绕过可能失败的公开读取回调。 */
    @Accessor("current")
    ItemStack productivebeesgenesis$getCurrent();
}
