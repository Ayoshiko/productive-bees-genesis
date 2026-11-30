package com.ayoshiko.productivebeesgenesis.compat.sophisticated;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;

/** 整体插入的两个桥必须同时满足二进制合同；只读字节码，不提前加载可选类。 */
public final class SophisticatedStorageMixinContract {

	static final String SIMPLE_INSERTER = "net/p3pp3rf1y/sophisticatedcore/inventory/IItemHandlerSimpleInserter";
	static final String CACHED_INSERT = "net/p3pp3rf1y/sophisticatedcore/inventory/CachedFailedInsertInventoryHandler";
	private static final String MODIFIABLE_HANDLER = "net/neoforged/neoforge/items/IItemHandlerModifiable";
	private static final String ITEM_STACK = "Lnet/minecraft/world/item/ItemStack;";

	private SophisticatedStorageMixinContract() {
	}

	private static final class Holder {
		private static final boolean SUPPORTED = inspect();
	}

	public static boolean supported() {
		return Holder.SUPPORTED;
	}

	private static boolean inspect() {
		try {
			ClassNode simple = readClass(SIMPLE_INSERTER);
			ClassNode cached = readClass(CACHED_INSERT);
			String problem = incompatibility(simple, cached);
			if (problem == null) return true;
			return disabled(problem);
		} catch (IOException | RuntimeException | LinkageError failure) {
			return disabled(failure.toString());
		}
	}

	static String incompatibility(ClassNode simple, ClassNode cached) {
		if (simple == null || cached == null) return "Missing simulation bridge target";
		if (!SIMPLE_INSERTER.equals(simple.name) || (simple.access & Opcodes.ACC_INTERFACE) == 0
				|| !simple.interfaces.contains(MODIFIABLE_HANDLER)) {
			return "Changed simple inserter interface";
		}
		if (simple.methods.stream().noneMatch(method -> method.name.equals("insertItem")
				&& method.desc.equals("(" + ITEM_STACK + "Z)" + ITEM_STACK)
				&& (method.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC))
				== (Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT))) {
			return "Missing public whole-inventory simulation method";
		}
		if (!CACHED_INSERT.equals(cached.name) || (cached.access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT)) != 0
				|| !cached.interfaces.contains(MODIFIABLE_HANDLER)) {
			return "Changed external insert wrapper";
		}
		if (cached.fields.stream().noneMatch(field -> field.name.equals("wrappedHandlerGetter")
				&& field.desc.equals("Ljava/util/function/Supplier;")
				&& (field.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL | Opcodes.ACC_STATIC))
				== (Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL))) {
			return "Missing final dynamic inventory supplier";
		}
		MethodNode externalInsert = cached.methods.stream().filter(method -> method.name.equals("insertItem")
				&& method.desc.equals("(I" + ITEM_STACK + "Z)" + ITEM_STACK)
				&& (method.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE))
				== Opcodes.ACC_PUBLIC).findFirst().orElse(null);
		if (externalInsert == null) {
			return "Missing public external insert method";
		}
		if (!forwardsSimulation(externalInsert)) return "Changed external simulation policy";
		if (!forwardsCachedExecution(externalInsert)) return "Changed external execution policy";
		return null;
	}

	/** 原执行只有本刻拒收记忆和当前处理器委托；其它政策出现时回退原逐槽能力。 */
	private static boolean forwardsCachedExecution(MethodNode method) {
		var code = new ArrayList<AbstractInsnNode>();
		for (AbstractInsnNode instruction : method.instructions) {
			if (instruction.getOpcode() >= 0) code.add(instruction);
		}
		if (code.size() != 52 || !method.tryCatchBlocks.isEmpty()) return false;
		return variable(code.get(11), Opcodes.ALOAD, 0)
				&& field(code.get(12), Opcodes.GETFIELD, "currentCacheTime", "J")
				&& variable(code.get(13), Opcodes.ALOAD, 0)
				&& field(code.get(14), Opcodes.GETFIELD, "timeSupplier", "Ljava/util/function/LongSupplier;")
				&& call(code.get(15), "java/util/function/LongSupplier", "getAsLong", "()J")
				&& code.get(16).getOpcode() == Opcodes.LCMP
				&& code.get(17).getOpcode() == Opcodes.IFEQ
				&& variable(code.get(18), Opcodes.ALOAD, 0)
				&& field(code.get(19), Opcodes.GETFIELD, "failedInsertStacks", "Ljava/util/Set;")
				&& call(code.get(20), "java/util/Set", "clear", "()V")
				&& variable(code.get(21), Opcodes.ALOAD, 0)
				&& variable(code.get(22), Opcodes.ALOAD, 0)
				&& field(code.get(23), Opcodes.GETFIELD, "timeSupplier", "Ljava/util/function/LongSupplier;")
				&& call(code.get(24), "java/util/function/LongSupplier", "getAsLong", "()J")
				&& field(code.get(25), Opcodes.PUTFIELD, "currentCacheTime", "J")
				&& variable(code.get(26), Opcodes.ALOAD, 0)
				&& field(code.get(27), Opcodes.GETFIELD, "failedInsertStacks", "Ljava/util/Set;")
				&& variable(code.get(28), Opcodes.ALOAD, 2)
				&& call(code.get(29), "java/util/Set", "contains", "(Ljava/lang/Object;)Z")
				&& code.get(30).getOpcode() == Opcodes.IFEQ
				&& variable(code.get(31), Opcodes.ALOAD, 2)
				&& code.get(32).getOpcode() == Opcodes.ARETURN
				&& variable(code.get(33), Opcodes.ALOAD, 0)
				&& field(code.get(34), Opcodes.GETFIELD, "wrappedHandlerGetter", "Ljava/util/function/Supplier;")
				&& call(code.get(35), "java/util/function/Supplier", "get", "()Ljava/lang/Object;")
				&& code.get(36) instanceof TypeInsnNode cast && cast.getOpcode() == Opcodes.CHECKCAST
				&& cast.desc.equals(MODIFIABLE_HANDLER)
				&& variable(code.get(37), Opcodes.ILOAD, 1)
				&& variable(code.get(38), Opcodes.ALOAD, 2)
				&& code.get(39).getOpcode() == Opcodes.ICONST_0
				&& call(code.get(40), MODIFIABLE_HANDLER, "insertItem", "(I" + ITEM_STACK + "Z)" + ITEM_STACK)
				&& variable(code.get(41), Opcodes.ASTORE, 4)
				&& variable(code.get(42), Opcodes.ALOAD, 4)
				&& variable(code.get(43), Opcodes.ALOAD, 2)
				&& code.get(44).getOpcode() == Opcodes.IF_ACMPNE
				&& variable(code.get(45), Opcodes.ALOAD, 0)
				&& field(code.get(46), Opcodes.GETFIELD, "failedInsertStacks", "Ljava/util/Set;")
				&& variable(code.get(47), Opcodes.ALOAD, 2)
				&& call(code.get(48), "java/util/Set", "add", "(Ljava/lang/Object;)Z")
				&& code.get(49).getOpcode() == Opcodes.POP
				&& variable(code.get(50), Opcodes.ALOAD, 4)
				&& code.get(51).getOpcode() == Opcodes.ARETURN;
	}

	private static boolean field(AbstractInsnNode instruction, int opcode, String name, String descriptor) {
		return instruction instanceof FieldInsnNode field && field.getOpcode() == opcode
				&& field.owner.equals(CACHED_INSERT) && field.name.equals(name) && field.desc.equals(descriptor);
	}

	private static boolean forwardsSimulation(MethodNode method) {
		if (!method.tryCatchBlocks.isEmpty()) return false;
		var prefix = new ArrayList<AbstractInsnNode>(11);
		for (AbstractInsnNode instruction : method.instructions) {
			if (instruction.getOpcode() < 0) continue;
			prefix.add(instruction);
			if (instruction.getOpcode() == Opcodes.ARETURN || prefix.size() > 11) break;
		}
		return prefix.size() == 11
				&& variable(prefix.get(0), Opcodes.ILOAD, 3)
				&& prefix.get(1) instanceof JumpInsnNode branch && branch.getOpcode() == Opcodes.IFEQ
				&& variable(prefix.get(2), Opcodes.ALOAD, 0)
				&& prefix.get(3) instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETFIELD
				&& field.owner.equals(CACHED_INSERT) && field.name.equals("wrappedHandlerGetter")
				&& field.desc.equals("Ljava/util/function/Supplier;")
				&& call(prefix.get(4), "java/util/function/Supplier", "get", "()Ljava/lang/Object;")
				&& prefix.get(5) instanceof TypeInsnNode cast && cast.getOpcode() == Opcodes.CHECKCAST
				&& cast.desc.equals(MODIFIABLE_HANDLER)
				&& variable(prefix.get(6), Opcodes.ILOAD, 1)
				&& variable(prefix.get(7), Opcodes.ALOAD, 2)
				&& prefix.get(8).getOpcode() == Opcodes.ICONST_1
				&& call(prefix.get(9), MODIFIABLE_HANDLER, "insertItem", "(I" + ITEM_STACK + "Z)" + ITEM_STACK)
				&& prefix.get(10).getOpcode() == Opcodes.ARETURN;
	}

	private static boolean variable(AbstractInsnNode instruction, int opcode, int index) {
		return instruction instanceof VarInsnNode variable && variable.getOpcode() == opcode && variable.var == index;
	}

	private static boolean call(AbstractInsnNode instruction, String owner, String name, String descriptor) {
		return instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEINTERFACE
				&& call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(descriptor);
	}

	private static ClassNode readClass(String name) throws IOException {
		try (InputStream input = openClass(name + ".class")) {
			if (input == null) return null;
			ClassNode node = new ClassNode();
			new ClassReader(input).accept(node,
					ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
			return node;
		}
	}

	private static InputStream openClass(String resource) {
		ClassLoader context = Thread.currentThread().getContextClassLoader();
		if (context != null) {
			InputStream input = context.getResourceAsStream(resource);
			if (input != null) return input;
		}
		return SophisticatedStorageMixinContract.class.getClassLoader().getResourceAsStream(resource);
	}

	private static boolean disabled(String reason) {
		System.err.println("[ProductiveBeesGenesis] Sophisticated whole-inventory insertion disabled: " + reason);
		return false;
	}
}
