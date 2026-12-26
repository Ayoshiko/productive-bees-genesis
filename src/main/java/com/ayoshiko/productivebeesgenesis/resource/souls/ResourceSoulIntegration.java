package com.ayoshiko.productivebeesgenesis.resource.souls;

import com.ayoshiko.productivebeesgenesis.logistics.LoadedBlockEntities;
import com.ayoshiko.productivebeesgenesis.resource.ResourceNativeOutput;
import com.ayoshiko.productivebeesgenesis.util.LogThrottle;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Forge 1.20.1 的灵魂存在激光基座，管网只维护基座列表，没有可供外部抽取的灵魂能力。 */
public final class ResourceSoulIntegration {
    private ResourceSoulIntegration() {}

    /** 仅在已加载可选模组且查询灵魂接收方时解析一次。 */
    private static final class Api {
        private static final String SOULS = "com.buuz135.industrialforegoingsouls.";
        private static final String TITANIUM = "com.hrznstudio.titanium.block_network.";
        private static final Class<?> BASE, NETWORK_TILE, NETWORK, ELEMENT;
        private static final Method GET_MANAGER, GET_ELEMENT, GET_LEVEL, GET_POS, GET_NETWORK, GET_DRILLS, STORED, SYNC;
        private static final Field AMOUNT, CAPACITY;

        static {
            try {
                BASE = Class.forName(SOULS + "block.tile.SoulLaserBaseBlockEntity");
                NETWORK_TILE = Class.forName(SOULS + "block.tile.NetworkBlockEntity");
                NETWORK = Class.forName(SOULS + "block_network.SoulNetwork");
                ELEMENT = Class.forName(TITANIUM + "element.NetworkElement");
                var manager = Class.forName(TITANIUM + "NetworkManager");
                GET_MANAGER = manager.getMethod("get", Level.class);
                GET_ELEMENT = manager.getMethod("getElement", BlockPos.class);
                GET_LEVEL = ELEMENT.getMethod("getLevel");
                GET_POS = ELEMENT.getMethod("getPos");
                GET_NETWORK = ELEMENT.getMethod("getNetwork");
                GET_DRILLS = NETWORK.getMethod("getSoulLaserDrills");
                STORED = BASE.getMethod("getSoulAmount");
                SYNC = BASE.getMethod("syncObject", Object.class);
                // 1.0.9 仅公开 getSoulAmount / useSoul，没有增加库存的 setter。
                AMOUNT = BASE.getDeclaredField("soulAmount");
                AMOUNT.setAccessible(true);
                CAPACITY = Class.forName(SOULS + "config.ConfigSoulLaserBase").getField("SOUL_STORAGE_AMOUNT");
            } catch (ReflectiveOperationException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    private static Object network(Object manager, BlockPos pos) throws ReflectiveOperationException {
        // 区块刚加载时 Titanium 可能尚未将方块加入网络，原模组的 getNetwork() 会直接解引用空元素。
        var element = Api.GET_ELEMENT.invoke(manager, pos);
        return element == null ? null : Api.GET_NETWORK.invoke(element);
    }

    public static ResourceNativeOutput.Receiver receiver(ServerLevel level, BlockPos pos) {
        if (!level.getServer().isSameThread()) return null;
        var neighbor = LoadedBlockEntities.get(level, pos);
        if (neighbor == null) return null;
        try {
            if (Api.BASE.isInstance(neighbor)) return new Target(level, neighbor, neighbor, null);
            if (!Api.NETWORK_TILE.isInstance(neighbor)) return null;
            var manager = Api.GET_MANAGER.invoke(null, level);
            var network = network(manager, pos);
            if (!Api.NETWORK.isInstance(network) || !(Api.GET_DRILLS.invoke(network) instanceof Iterable<?> drills)) return null;
            for (var endpoint : drills) {
                if (!Api.ELEMENT.isInstance(endpoint) || Api.GET_LEVEL.invoke(endpoint) != level
                        || !(Api.GET_POS.invoke(endpoint) instanceof BlockPos basePos)
                        || Api.GET_ELEMENT.invoke(manager, basePos) != endpoint || Api.GET_NETWORK.invoke(endpoint) != network) continue;
                var base = LoadedBlockEntities.get(level, basePos);
                if (!Api.BASE.isInstance(base)) continue;
                var target = new Target(level, neighbor, base, network);
                if (target.simulate(1) > 0) return target;
            }
        } catch (ReflectiveOperationException | LinkageError failure) {
            LogThrottle.warn("resource_soul_network", "无法读取灵魂管网，保留账户余额", failure);
        }
        return null;
    }

    static int accepted(int stored, int capacity, long offered) {
        if (stored < 0 || capacity <= stored || offered <= 0) return 0;
        return (int) Math.min(offered, capacity - stored);
    }

    private record Target(ServerLevel level, BlockEntity neighbor, BlockEntity base, Object soulNetwork)
            implements ResourceNativeOutput.Receiver {
        @Override public void validate() {
            if (LoadedBlockEntities.get(level, neighbor.getBlockPos()) != neighbor
                    || (base != neighbor && LoadedBlockEntities.get(level, base.getBlockPos()) != base)) {
                throw new IllegalStateException("Soul receiver changed or unloaded");
            }
            if (soulNetwork == null) return;
            try {
                var manager = Api.GET_MANAGER.invoke(null, level);
                if (network(manager, neighbor.getBlockPos()) != soulNetwork || network(manager, base.getBlockPos()) != soulNetwork) {
                    throw new IllegalStateException("Soul network changed");
                }
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot validate soul network", failure);
            }
        }

        @Override public long simulate(long maximum) {
            try {
                return accepted((int) Api.STORED.invoke(base), Api.CAPACITY.getInt(null), maximum);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot read soul storage", failure);
            }
        }

        @Override public long execute(long amount) {
            validate();
            int sent;
            int after;
            try {
                int before = (int) Api.STORED.invoke(base);
                sent = accepted(before, Api.CAPACITY.getInt(null), amount);
                if (sent == 0) return 0;
                after = before + sent;
                Api.AMOUNT.setInt(base, after);
                base.setChanged();
                if ((int) Api.STORED.invoke(base) != after) throw new IllegalStateException("Soul storage write was not exact");
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot update soul storage", failure);
            }
            // 与原厂的生产和消耗使用同一通知。库存已核实，显示同步失败不能导致再次入账。
            try {
                Api.SYNC.invoke(base, after);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                LogThrottle.warn("resource_soul_sync", "灵魂已入账，基座显示同步失败，位置 {}", base.getBlockPos(), failure);
            }
            return sent;
        }
    }
}
