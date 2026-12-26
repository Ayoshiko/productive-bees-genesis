package com.ayoshiko.productivebeesgenesis.inventory;

import com.ayoshiko.productivebeesgenesis.ProductiveBeesGenesis;
import mekanism.api.Action;
import mekanism.api.AutomationType;
import mekanism.api.IContentsListener;
import mekanism.common.capabilities.fluid.BasicFluidTank;
import net.minecraft.nbt.CompoundTag;
import net.minecraftforge.fluids.FluidStack;

import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** 自有输出罐在外部扣量提交后保留原生回执；通知错误不丢失已抽出的流体。 */
public final class OutputFluidTank extends BasicFluidTank {
    private boolean externalExtraction;
    private boolean notificationFailed;

    public OutputFluidTank(int capacity, BiPredicate<FluidStack, AutomationType> canExtract,
            BiPredicate<FluidStack, AutomationType> canInsert, Predicate<FluidStack> validator,
            IContentsListener listener) {
        super(capacity, canExtract, canInsert, validator, listener);
    }

    @Override
    public CompoundTag serializeNBT() {
        // Mekanism 10.4 直接写入 Forge 流体栈的可变 Tag，快照必须与活动库存隔离。
        CompoundTag snapshot = super.serializeNBT();
        return stored.getTag() == null ? snapshot : snapshot.copy();
    }

    @Override
    public FluidStack extract(int amount, Action action, AutomationType automationType) {
        externalExtraction = action.execute() && automationType == AutomationType.EXTERNAL;
        try {
            return super.extract(amount, action, automationType);
        } finally {
            externalExtraction = false;
        }
    }

    /** ME 汇总和模拟提取也须遵守当前罐的保管条件。 */
    public boolean canExtractExternally() {
        return canExtract.test(stored, AutomationType.EXTERNAL);
    }

    /** 仅在本机允许写入时使用罐内存量核对回执并回填余量。 */
    public boolean canRecoverLocally() {
        return canInsert.test(stored, AutomationType.INTERNAL);
    }

    /** ME 存储桥已核对身份与可提取位置；保留原来的无分配精确扣量。 */
    public int extractAmount(int amount) {
        externalExtraction = true;
        try {
            return shrinkStack(amount, Action.EXECUTE);
        } finally {
            externalExtraction = false;
        }
    }

    @Override
    public void onContentsChanged() {
        if (!externalExtraction) {
            super.onContentsChanged();
            return;
        }
        try {
            super.onContentsChanged();
            if (notificationFailed) {
                notificationFailed = false;
                ProductiveBeesGenesis.LOGGER.info("流体外部扣量通知已恢复，tank={}", this);
            }
        } catch (RuntimeException | LinkageError failure) {
            if (!notificationFailed) {
                notificationFailed = true;
                ProductiveBeesGenesis.LOGGER.error("流体外部扣量已提交，保留实际抽取回执；通知待恢复，tank={} remaining={}",
                        this, stored.getAmount(), failure);
            }
        }
    }
}
