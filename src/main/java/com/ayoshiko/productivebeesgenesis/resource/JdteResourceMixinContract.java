package com.ayoshiko.productivebeesgenesis.resource;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 只读 Forge 包字节码。早期 Mixin 选择不能初始化 JDTE、JDT 或 Minecraft 类。 */
public final class JdteResourceMixinContract {
    static final String TARGET = "com/jdte/common/blockentities/BioFactoryBE";
    private static final String PUBLIC_EVENT = "com/jdte/api/BioFactoryResourceCycleEvent";
    private static final String JDT = "com/direwolf20/justdirethings/common/blockentities/basebe/";
    private static final String BASE = JDT + "BaseMachineBE";
    private static final String POWER = JDT + "PoweredMachineBE";
    private static final String REDSTONE = JDT + "RedstoneControlledBE";
    private static final String UPGRADES = "com/jdte/common/upgrades/";
    private static final String HANDLER = UPGRADES + "BioFactoryUpgradeItemStackHandler";
    private static final String CONFIG = "com/jdte/setup/JDTEConfig";
    private static final String TANK = "()L" + UPGRADES + "JDTEFluidTank;";
    private static final Set<String> VERSIONS = Set.of("0.5.8-forge-1.20.1", "0.6.5.4");
    private static final Map<String, String> FIELDS = Map.of(
            "cachedRecipe", "Lcom/jdte/common/recipes/BioFactoryRecipe;",
            "cachedBee", "Lnet/minecraft/world/entity/animal/Bee;",
            "cachedSpecimen", "Lnet/minecraft/world/item/ItemStack;",
            "progress", "I");
    private static final Set<String> PRIVATE_METHODS = Set.of(
            "resolveRecipe()Z", "completeCycle()V", "clearRecipeCache()V",
            "getInputStacks()Ljava/util/List;", "inputsMatchCache(Ljava/util/List;)Z", "getCurrentProcessTicks()I",
            "getEffectiveTimeFluidCost()I", "getEffectiveLifeFluidCost()I", "getProcessFluidCost()I");
    private static final Set<String> PUBLIC_METHODS = Set.of(
            "tickServer()V", "getStandardEnergyCost()I", "getProductivityMultiplier()D", "getActiveOutputSlots()I",
            "getUpgradeHandler()L" + HANDLER + ";", "getLifeFluidTank" + TANK,
            "getTimeFluidTank" + TANK, "getProcessFluidTank" + TANK,
            "getMachineHandler()Lnet/minecraftforge/items/ItemStackHandler;", "canRun()Z");
    private static final List<String> TICK_CALLS = List.of(
            TARGET + ".isActiveRedstone()Z", TARGET + ".canRun()Z", TARGET + ".resolveRecipe()Z",
            "com/jdte/common/integrations/ProductiveBeesBioFactoryIntegration.canOperate("
                    + "Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/animal/Bee;)Z",
            TARGET + ".completeCycle()V");

    private JdteResourceMixinContract() {}

    /** 与资源宿主注册共用版本、字段、接口默认方法和结算调用边界。 */
    public static boolean supported(String version) {
        if (!VERSIONS.contains(version)) return false;
        try {
            if (read(PUBLIC_EVENT) != null) return false;
            String problem = incompatibility(read(TARGET));
            if (problem != null) return disabled(problem);
            var base = read(BASE);
            if (!hasField(base, "placedByUUID", "Ljava/util/UUID;", Opcodes.ACC_PUBLIC)
                    || !hasMethod(base, "markDirtyClient()V", Opcodes.ACC_PUBLIC)) {
                return disabled("JDT machine ownership or client sync changed");
            }
            var power = read(POWER);
            if (!hasMethod(power, "hasEnoughPower(I)Z", Opcodes.ACC_PUBLIC)
                    || !hasMethod(power, "extractEnergy(IZ)I", Opcodes.ACC_PUBLIC)
                    || !hasMethod(power, "getEnergyStored()I", Opcodes.ACC_PUBLIC)
                    || !hasMethod(read(REDSTONE), "isActiveRedstone()Z", Opcodes.ACC_PUBLIC)) {
                return disabled("JDT power or redstone defaults changed");
            }
            var helper = read(UPGRADES + "UpgradeHelper");
            int global = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
            if (!hasMethod(helper, "hasCreativeUpgrade(L" + BASE + ";)Z", global)
                    || !hasMethod(helper, "adjustEnergyCost(L" + BASE + ";I)I", global)
                    || !hasMethod(read(HANDLER), "countProductivityTier(I)I", Opcodes.ACC_PUBLIC)
                    || !hasField(read(CONFIG), "COMMON", "L" + CONFIG + "$Common;", global)
                    || !hasField(read(CONFIG + "$Common"), "bioFactoryLifeYieldMultiplier",
                        "Lnet/minecraftforge/common/ForgeConfigSpec$DoubleValue;", Opcodes.ACC_PUBLIC)) {
                return disabled("JDTE upgrades or yield configuration changed");
            }
            return true;
        } catch (IOException | RuntimeException failure) {
            return disabled(failure.toString());
        }
    }

    /** 仅修正实际使用 1.21 命名空间的四条生产力升级，保留已自行修正或布局不同的版本。 */
    public static boolean needsProductivityFix(String version) {
        if (!VERSIONS.contains(version)) return false;
        try {
            var handler = read(HANDLER);
            if (handler == null) return false;
            var constants = new ArrayList<String>();
            for (var method : handler.methods) {
                if (!"<clinit>".equals(method.name)) continue;
                for (var instruction : method.instructions) {
                    if (instruction instanceof LdcInsnNode ldc && ldc.cst instanceof String value) constants.add(value);
                }
            }
            return constants.equals(List.of("productivelib", "upgrade_productivity", "productivelib", "upgrade_productivity_2",
                    "productivelib", "upgrade_productivity_3", "productivelib", "upgrade_productivity_4"));
        } catch (IOException | RuntimeException failure) {
            System.err.println("[ProductiveBeesGenesis] Cannot inspect JDTE productivity upgrades: " + failure);
            return false;
        }
    }

    /** 合并加速不依赖生物工厂版本。跨包注入只接受公开接口和机器能够实现的必需方法。 */
    public static boolean accelerationSupported() {
        try {
            var api = read("com/jdte/common/blockentities/CoalescedAcceleratedMachine");
            int flags = Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE;
            if (api == null || (api.access & flags) != flags) return false;
            var missing = new HashSet<>(List.of("accumulateAcceleratedTicks(I)V", "flushAcceleratedTicks()V"));
            for (var method : api.methods) {
                if ((method.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC)) == Opcodes.ACC_PUBLIC
                        && missing.remove(method.name + method.desc)) continue;
                if ((method.access & Opcodes.ACC_ABSTRACT) != 0) return false;
            }
            return missing.isEmpty();
        } catch (IOException | RuntimeException failure) {
            System.err.println("[ProductiveBeesGenesis] Cannot inspect JDTE acceleration: " + failure);
            return false;
        }
    }

    /** 正式 API 的早期标记；未知事件版本也不能与过渡 Mixin 同时处理。 */
    public static boolean publicApiSupported() {
        try {
            var event = read(PUBLIC_EVENT);
            int flags = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL;
            return event != null && event.fields.stream().anyMatch(field -> field.name.equals("API_VERSION")
                    && field.desc.equals("I") && (field.access & flags) == flags
                    && field.value instanceof Integer version && version >= 1 && version <= 3);
        } catch (IOException | RuntimeException invalid) {
            return disabled(invalid.toString());
        }
    }

    private static ClassNode read(String name) throws IOException {
        var loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = JdteResourceMixinContract.class.getClassLoader();
        try (var input = loader.getResourceAsStream(name + ".class")) {
            if (input == null) return null;
            var node = new ClassNode();
            int flags = ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES;
            new ClassReader(input).accept(node, TARGET.equals(name) || HANDLER.equals(name)
                    ? flags : flags | ClassReader.SKIP_CODE);
            return node;
        }
    }

    private static boolean hasField(ClassNode node, String name, String desc, int required) {
        return node != null && node.fields.stream().anyMatch(field -> field.name.equals(name) && field.desc.equals(desc)
                && (field.access & (required | Opcodes.ACC_STATIC)) == required);
    }

    private static boolean hasMethod(ClassNode node, String signature, int required) {
        int flags = required | Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE;
        return node != null && node.methods.stream().anyMatch(method -> signature.equals(method.name + method.desc)
                && (method.access & flags) == required);
    }

    static String incompatibility(ClassNode node) {
        if (node == null || !TARGET.equals(node.name) || !BASE.equals(node.superName)
                || !node.interfaces.contains(POWER) || !node.interfaces.contains(REDSTONE)) {
            return "Unexpected JDTE factory or JDT interfaces";
        }
        for (var expected : FIELDS.entrySet()) {
            if (!hasField(node, expected.getKey(), expected.getValue(), Opcodes.ACC_PRIVATE)) {
                return "Missing instance field " + expected.getKey() + ":" + expected.getValue();
            }
        }
        for (var signature : PRIVATE_METHODS) {
            if (!hasMethod(node, signature, Opcodes.ACC_PRIVATE)) return "Missing private method " + signature;
        }
        for (var signature : PUBLIC_METHODS) {
            if (!hasMethod(node, signature, Opcodes.ACC_PUBLIC)) return "Missing public method " + signature;
        }
        for (var expected : Map.of("SPECIMEN_SLOT", 0, "OUTPUT_START_SLOT", 2).entrySet()) {
            if (node.fields.stream().noneMatch(field -> field.name.equals(expected.getKey())
                    && "I".equals(field.desc) && expected.getValue().equals(field.value))) {
                return "Changed JDTE inventory layout: " + expected.getKey();
            }
        }
        // PULSE 在第一次 isActiveRedstone() 时即被消费。完成边界必须在原生资格检查之后且只有一个入口。
        int index = 0;
        for (var method : node.methods) {
            boolean tick = "tickServer()V".equals(method.name + method.desc);
            for (var instruction : method.instructions) {
                if (!(instruction instanceof MethodInsnNode call)) continue;
                if (!tick) {
                    if (TARGET.equals(call.owner) && "completeCycle".equals(call.name)
                            && "()V".equals(call.desc)) return "Unexpected second completion boundary";
                    continue;
                }
                String name = call.owner + "." + call.name + call.desc;
                if (!TICK_CALLS.contains(name)) continue;
                int opcode = TARGET.equals(call.owner) ? Opcodes.INVOKEVIRTUAL : Opcodes.INVOKESTATIC;
                if (call.getOpcode() != opcode || index >= TICK_CALLS.size() || !TICK_CALLS.get(index++).equals(name)) {
                    return "Changed JDTE qualification or completion order";
                }
            }
        }
        return index == TICK_CALLS.size() ? null : "Missing JDTE qualification or completion call";
    }

    private static boolean disabled(String reason) {
        System.err.println("[ProductiveBeesGenesis] JDTE resource bridge disabled: " + reason);
        return false;
    }
}
