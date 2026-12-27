package com.ayoshiko.productivebeesgenesis.resource;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.objectweb.asm.Opcodes.*;

/** 变异测试只操作内存中的 ASM 元数据，不在运行类路径定义可选模组类。实包接入由专服探针验证。 */
class JdteResourceContractForgeTest {
    private static final String FACTORY = "com/jdte/common/blockentities/BioFactoryBE";
    private static final String BASE = "com/direwolf20/justdirethings/common/blockentities/basebe/";
    private static final String UPGRADES = "com/jdte/common/upgrades/";

    @Test
    void unknownForgeRebuildsAndNeoForgeArtifactsCannotEnterPrivateHooks() {
        for (var version : List.of("0.5.9-Fix", "0.6.5.4-beta", "0.6.5.5", "0.5.8")) {
            assertFalse(JdteResourceMixinContract.supported(version));
            assertFalse(JdteResourceMixinContract.needsProductivityFix(version));
        }
    }

    @Test
    void fieldTypeAndAccessibleForgeMethodsMustMatch() {
        var node = factory();
        assertNull(JdteResourceMixinContract.incompatibility(node));
        node.fields.stream().filter(field -> field.name.equals("cachedBee")).findFirst().orElseThrow().desc = "Ljava/lang/Object;";
        assertNotNull(JdteResourceMixinContract.incompatibility(node));
        node = factory();
        method(node, "getMachineHandler").desc = "()Lnet/neoforged/neoforge/items/ItemStackHandler;";
        assertNotNull(JdteResourceMixinContract.incompatibility(node));
        node = factory();
        method(node, "getTimeFluidTank").access = ACC_PRIVATE;
        assertNotNull(JdteResourceMixinContract.incompatibility(node));
        node = factory();
        method(node, "getProcessFluidCost").access |= ACC_STATIC;
        assertNotNull(JdteResourceMixinContract.incompatibility(node));
    }

    @Test
    void twoRedstoneReadsOrAnAdditionalCompletionCannotReuseOnePulse() {
        var node = factory();
        var calls = method(node, "tickServer").instructions;
        calls.insert(new MethodInsnNode(INVOKEVIRTUAL, FACTORY, "isActiveRedstone", "()Z", false));
        assertNotNull(JdteResourceMixinContract.incompatibility(node));
        node = factory();
        calls = method(node, "tickServer").instructions;
        calls.remove(calls.getFirst());
        assertNotNull(JdteResourceMixinContract.incompatibility(node));
        node = factory();
        method(node, "resolveRecipe").instructions.add(new MethodInsnNode(INVOKEVIRTUAL, FACTORY, "completeCycle", "()V", false));
        assertNotNull(JdteResourceMixinContract.incompatibility(node));
    }

    @Test
    void changedSlotLayoutCannotOverwriteTheFlower() {
        var node = factory();
        node.fields.stream().filter(field -> field.name.equals("OUTPUT_START_SLOT")).findFirst().orElseThrow().value = 1;
        assertNotNull(JdteResourceMixinContract.incompatibility(node));
    }

    @Test
    void onlyTheFourOldNamespacesNeedTranslation() {
        assertTrue(productivityFix("productivelib", 4));
        assertFalse(productivityFix("productivebees", 4));
        assertFalse(productivityFix("productivelib", 3));
        assertFalse(productivityFix("productivelib", 5));
    }

    private static boolean productivityFix(String namespace, int count) {
        var owner = UPGRADES + "BioFactoryUpgradeItemStackHandler";
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, owner, null, "java/lang/Object", null);
        var init = writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        init.visitCode();
        for (int i = 1; i <= count; i++) {
            init.visitLdcInsn(namespace);
            init.visitLdcInsn(i == 1 ? "upgrade_productivity" : "upgrade_productivity_" + i);
            init.visitInsn(POP2);
        }
        init.visitInsn(RETURN);
        init.visitMaxs(2, 0);
        init.visitEnd();
        writer.visitEnd();
        return inspect(owner, writer, () -> JdteResourceMixinContract.needsProductivityFix("0.6.5.4"));
    }

    @Test
    void accelerationRequiresBothInstanceMethodsWithTheirActualDescriptors() {
        assertTrue(acceleration("(I)V", ACC_PUBLIC | ACC_ABSTRACT));
        assertFalse(acceleration("(J)V", ACC_PUBLIC | ACC_ABSTRACT));
        assertFalse(acceleration("(I)V", ACC_PUBLIC | ACC_STATIC));
    }

    @Test
    void coalescedMachinesRequireAnAccessibleAndCompleteInterface() {
        assertTrue(acceleration("(I)V", ACC_PUBLIC), "public default flush method");
        assertFalse(acceleration("(I)V", ACC_PUBLIC | ACC_ABSTRACT, 0, false), "package-private interface");
        assertFalse(acceleration("(I)V", ACC_PRIVATE, ACC_PUBLIC, false), "private flush method");
        assertFalse(acceleration("(I)V", ACC_PUBLIC | ACC_ABSTRACT, ACC_PUBLIC, true), "new required method");
    }

    private static boolean acceleration(String ticks, int flushAccess) {
        return acceleration(ticks, flushAccess, ACC_PUBLIC, false);
    }

    private static boolean acceleration(String ticks, int flushAccess, int visibility, boolean extraMethod) {
        var owner = "com/jdte/common/blockentities/CoalescedAcceleratedMachine";
        var writer = new ClassWriter(0);
        writer.visit(V17, visibility | ACC_ABSTRACT | ACC_INTERFACE, owner, null, "java/lang/Object", null);
        writer.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "accumulateAcceleratedTicks", ticks, null, null).visitEnd();
        if (extraMethod) writer.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "newRequiredStep", "()V", null, null).visitEnd();
        var flush = writer.visitMethod(flushAccess, "flushAcceleratedTicks", "()V", null, null);
        if ((flushAccess & ACC_ABSTRACT) == 0) {
            flush.visitCode();
            flush.visitInsn(RETURN);
            flush.visitMaxs(0, (flushAccess & ACC_STATIC) != 0 ? 0 : 1);
        }
        flush.visitEnd();
        writer.visitEnd();
        return inspect(owner, writer, JdteResourceMixinContract::accelerationSupported);
    }

    private static boolean inspect(String owner, ClassWriter writer, BooleanSupplier check) {
        var thread = Thread.currentThread();
        var original = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(new ClassLoader(null) {
                @Override public InputStream getResourceAsStream(String name) {
                    return (owner + ".class").equals(name) ? new ByteArrayInputStream(writer.toByteArray()) : null;
                }
            });
            return check.getAsBoolean();
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    private static MethodNode method(ClassNode node, String name) {
        return node.methods.stream().filter(method -> method.name.equals(name)).findFirst().orElseThrow();
    }

    private static ClassNode factory() {
        var node = new ClassNode();
        node.visit(V17, ACC_PUBLIC, FACTORY, null, BASE + "BaseMachineBE",
                new String[]{BASE + "PoweredMachineBE", BASE + "RedstoneControlledBE"});
        node.visitField(ACC_PRIVATE, "progress", "I", null, null);
        node.visitField(ACC_PRIVATE, "cachedBee", "Lnet/minecraft/world/entity/animal/Bee;", null, null);
        node.visitField(ACC_PRIVATE, "cachedSpecimen", "Lnet/minecraft/world/item/ItemStack;", null, null);
        node.visitField(ACC_PRIVATE, "cachedRecipe", "Lcom/jdte/common/recipes/BioFactoryRecipe;", null, null);
        node.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "SPECIMEN_SLOT", "I", null, 0);
        node.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, "OUTPUT_START_SLOT", "I", null, 2);
        for (var signature : List.of("resolveRecipe()Z", "completeCycle()V", "clearRecipeCache()V",
                "getInputStacks()Ljava/util/List;", "inputsMatchCache(Ljava/util/List;)Z", "getCurrentProcessTicks()I",
                "getEffectiveTimeFluidCost()I", "getEffectiveLifeFluidCost()I", "getProcessFluidCost()I")) {
            declare(node, ACC_PRIVATE, signature);
        }
        for (var signature : List.of("getStandardEnergyCost()I", "getProductivityMultiplier()D", "getActiveOutputSlots()I",
                "getUpgradeHandler()L" + UPGRADES + "BioFactoryUpgradeItemStackHandler;",
                "getMachineHandler()Lnet/minecraftforge/items/ItemStackHandler;", "canRun()Z")) {
            declare(node, ACC_PUBLIC, signature);
        }
        for (var tank : List.of("Time", "Life", "Process")) {
            declare(node, ACC_PUBLIC, "get" + tank + "FluidTank()L" + UPGRADES + "JDTEFluidTank;");
        }
        var tick = node.visitMethod(ACC_PUBLIC, "tickServer", "()V", null, null);
        for (var check : List.of("isActiveRedstone", "canRun", "resolveRecipe")) {
            tick.visitMethodInsn(INVOKEVIRTUAL, FACTORY, check, "()Z", false);
        }
        tick.visitMethodInsn(INVOKESTATIC, "com/jdte/common/integrations/ProductiveBeesBioFactoryIntegration", "canOperate",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/animal/Bee;)Z", false);
        tick.visitMethodInsn(INVOKEVIRTUAL, FACTORY, "completeCycle", "()V", false);
        return node;
    }

    private static void declare(ClassNode node, int access, String signature) {
        int split = signature.indexOf('(');
        node.visitMethod(access, signature.substring(0, split), signature.substring(split), null, null);
    }
}
