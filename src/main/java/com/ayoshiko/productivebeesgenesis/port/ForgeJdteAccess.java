package com.ayoshiko.productivebeesgenesis.port;

import net.minecraftforge.fluids.capability.IFluidHandler;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Supplier;

/** Forge 专用 JDTE 桥。只缓存成员与配置项，不持有宿主、世界或配置值的快照。 */
public final class ForgeJdteAccess {
    private static final ClassValue<ForgeJdteAccess> ACCESS = new ClassValue<>() {
        @Override protected ForgeJdteAccess computeValue(Class<?> factory) {
            try {
                return new ForgeJdteAccess(factory);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("JDTE Forge bio factory contract changed", failure);
            }
        }
    };

    private final Field owner;
    private final Field recipe;
    private final Method dirty;
    private final Method power;
    private final Method extract;
    private final Method stored;
    private final Method timeTank;
    private final Method lifeTank;
    private final Method processTank;
    private final Method upgrades;
    private final Method tierCount;
    private final Method creative;
    private final Method adjust;
    private final Supplier<?> lifeYield;

    private ForgeJdteAccess(Class<?> factory) throws ReflectiveOperationException {
        var loader = factory.getClassLoader();
        var base = Class.forName("com.direwolf20.justdirethings.common.blockentities.basebe.BaseMachineBE", false, loader);
        var helper = Class.forName("com.jdte.common.upgrades.UpgradeHelper", false, loader);
        var config = Class.forName("com.jdte.setup.JDTEConfig", false, loader).getField("COMMON").get(null);
        lifeYield = (Supplier<?>) config.getClass().getField("bioFactoryLifeYieldMultiplier").get(config);
        owner = factory.getField("placedByUUID");
        recipe = factory.getDeclaredField("cachedRecipe");
        recipe.setAccessible(true);
        dirty = factory.getMethod("markDirtyClient");
        // getMethod 包含 JDT 的接口默认实现，参数按声明的原始类型精确匹配。
        power = factory.getMethod("hasEnoughPower", int.class);
        extract = factory.getMethod("extractEnergy", int.class, boolean.class);
        stored = factory.getMethod("getEnergyStored");
        timeTank = factory.getMethod("getTimeFluidTank");
        lifeTank = factory.getMethod("getLifeFluidTank");
        processTank = factory.getMethod("getProcessFluidTank");
        upgrades = factory.getMethod("getUpgradeHandler");
        tierCount = upgrades.getReturnType().getMethod("countProductivityTier", int.class);
        creative = helper.getMethod("hasCreativeUpgrade", base);
        adjust = helper.getMethod("adjustEnergyCost", base, int.class);
    }

    public static ForgeJdteAccess forFactory(Class<?> factory) {
        return ACCESS.get(factory);
    }

    public UUID owner(Object host) { return (UUID) read(owner, host); }
    public boolean hasRecipe(Object host) { return read(recipe, host) != null; }
    public boolean creative(Object host) { return (boolean) call(creative, null, host); }
    public boolean hasPower(Object host, int energy) { return (boolean) call(power, host, energy); }
    public int stored(Object host) { return (int) call(stored, host); }
    public int energyCost(Object host, int base) { return (int) call(adjust, null, host, base); }
    public int extract(Object host, int energy) { return (int) call(extract, host, energy, false); }
    public void dirty(Object host) { call(dirty, host); }
    public double lifeMultiplier() { return ((Number) lifeYield.get()).doubleValue(); }
    public boolean blockOutput(Object host) { return (int) call(tierCount, call(upgrades, host), 4) > 0; }
    public IFluidHandler time(Object host) { return (IFluidHandler) call(timeTank, host); }
    public IFluidHandler life(Object host) { return (IFluidHandler) call(lifeTank, host); }
    public IFluidHandler process(Object host) { return (IFluidHandler) call(processTank, host); }

    private static Object read(Field field, Object host) {
        try {
            return field.get(host);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot access " + field, failure);
        }
    }

    private static Object call(Method method, Object owner, Object... arguments) {
        try {
            return method.invoke(owner, arguments);
        } catch (InvocationTargetException failure) {
            var cause = failure.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException("JDTE call failed: " + method, cause);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Cannot access " + method, failure);
        }
    }
}
