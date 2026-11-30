package com.ayoshiko.productivebeesgenesis.resource;

import mekanism.api.Action;
import mekanism.api.energy.IEnergyConversionHelper;
import mekanism.api.energy.IStrictEnergyHandler;
import mekanism.api.math.FloatingLong;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Mekanism 线缆读取配置输出面的 FE 产物；不访问宿主工作电池。 */
final class ResourceStrictEnergyOutput implements IStrictEnergyHandler {
    private static final BigDecimal MAX_JOULES = new BigDecimal(FloatingLong.MAX_VALUE.toString());

    private ResourceOutputAccess port;

    ResourceStrictEnergyOutput(ResourceOutputAccess port) {
        this.port = port;
    }

    void invalidate() {
        port = null;
    }

    private ResourceAccount account(int container) {
        if (container != 0 || port == null || !port.outputAllowed(ResourceNativeType.ENERGY)) {
            return null;
        }
        ResourceAccount account = port.account();
        return account != null && account.canExtract(port.reference(), ResourceTypes.FE)
                && ResourceTypes.available(ResourceTypes.FE) ? account : null;
    }

    @Override
    public int getEnergyContainerCount() {
        return 1;
    }

    @Override
    public FloatingLong getEnergy(int container) {
        ResourceAccount account = account(container);
        return account == null ? FloatingLong.ZERO : toFloatingLong(account.availableEnergyJoules(conversion()));
    }

    @Override
    public void setEnergy(int container, FloatingLong amount) {
    }

    @Override
    public FloatingLong getMaxEnergy(int container) {
        ResourceAccount account = account(container);
        return account == null ? FloatingLong.ZERO : toFloatingLong(BigDecimal.valueOf(port.capacity())
                .multiply(conversion()).add(account.retainedEnergyJoules));
    }

    @Override
    public FloatingLong getNeededEnergy(int container) {
        return FloatingLong.ZERO;
    }

    @Override
    public FloatingLong insertEnergy(int container, FloatingLong amount, Action action) {
        return amount;
    }

    @Override
    public FloatingLong extractEnergy(int container, FloatingLong amount, Action action) {
        if (amount.isZero() || action == null) {
            return FloatingLong.ZERO;
        }
        ResourceAccount account = account(container);
        if (account == null) {
            return FloatingLong.ZERO;
        }
        BigDecimal ratio = conversion();
        return ratio.signum() <= 0 ? FloatingLong.ZERO : toFloatingLong(account.extractEnergyJoules(
                port.reference(), new BigDecimal(amount.toString()), ratio, action.simulate()));
    }

    private static BigDecimal conversion() {
        return new BigDecimal(IEnergyConversionHelper.INSTANCE.feConversion().convertFrom(1).toString());
    }

    private static FloatingLong toFloatingLong(BigDecimal joules) {
        return joules.signum() == 0 ? FloatingLong.ZERO : FloatingLong.parseFloatingLong(
                joules.min(MAX_JOULES).setScale(4, RoundingMode.DOWN).toPlainString());
    }
}
