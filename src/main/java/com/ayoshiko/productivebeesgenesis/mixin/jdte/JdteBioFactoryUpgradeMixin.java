package com.ayoshiko.productivebeesgenesis.mixin.jdte;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** PB12 在 productivebees 注册四级升级。纠正同一张表，保留 JDTE 的槽位上限、等级计数和 GUI 枚举。 */
@Pseudo
@Mixin(targets = "com.jdte.common.upgrades.BioFactoryUpgradeItemStackHandler", remap = false)
public abstract class JdteBioFactoryUpgradeMixin {
    @ModifyConstant(method = "<clinit>()V", constant = @Constant(stringValue = "productivelib"),
            require = 4, expect = 4, allow = 4)
    private static String productivebeesgenesis$upgradeNamespace(String namespace) {
        return "productivebees";
    }
}
