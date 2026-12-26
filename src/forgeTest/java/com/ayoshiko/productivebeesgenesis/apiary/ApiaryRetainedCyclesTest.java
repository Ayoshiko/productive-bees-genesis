package com.ayoshiko.productivebeesgenesis.apiary;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiaryRetainedCyclesTest {
    private static CompoundTag bee(int productivity) {
        var bee = new CompoundTag();
        bee.putString("type", "productivebees:iron");
        bee.putInt("bee_productivity", productivity);
        return bee;
    }

    @Test
    void mergeRequiresTheOriginalSlotBeeAndCompletedWorkAndAnUnblockedGroup() {
        var work = new ApiaryRetainedCycles();
        assertTrue(work.accept(0, 2, bee(1)));
        assertTrue(work.accept(0, 3, bee(1)));
        assertEquals(5, work.counts[0]);
        assertTrue(work.accept(1, 7, bee(1)));
        assertTrue(work.accept(0, 11, bee(3)));
        assertTrue(work.accept(0, 13, bee(1), true, false, index -> true));
        assertTrue(work.accept(0, 17, bee(1), true, true, index -> true));
        assertTrue(work.accept(0, 19, bee(1), false, false, index -> index != 0));
        assertEquals(6, work.groups());
        assertEquals(72, work.total());
        var saved = work.save();
        var loaded = new ApiaryRetainedCycles();
        loaded.load(saved, 2);
        assertEquals(saved, loaded.save());
        saved.getCompound(0).getCompound("bee").putInt("bee_productivity", 0);
        assertEquals(1, work.bees[0].getProductivityLevel());
        assertEquals(1, loaded.bees[0].getProductivityLevel());
        assertEquals(1, loaded.sourceSlot(1));
        assertTrue(loaded.conversionCompleted[3]);
        assertFalse(loaded.myriadCompleted[3]);
        assertTrue(loaded.myriadCompleted[4]);
    }

    @Test
    void fullLedgerRefusesAdditionalWorkWithoutWrappingOrReplacingPaidGroups() {
        var work = new ApiaryRetainedCycles();
        for (int i = 0; i < ApiaryRetainedCycles.MAX_GROUPS; i++) {
            assertTrue(work.accept(0, Integer.MAX_VALUE, bee(2)));
        }
        long total = (long) Integer.MAX_VALUE * ApiaryRetainedCycles.MAX_GROUPS;
        var full = work.save();
        assertFalse(work.accept(0, 1, bee(2)));
        assertEquals(full, work.save());
        assertEquals(total, work.total());
        work.clear(3);
        assertTrue(work.accept(1, 7, bee(0)));
        assertEquals(1, work.sourceSlot(3));
        assertEquals(total - Integer.MAX_VALUE + 7, work.total());
    }

    @Test
    void legacyEntriesKeepPaidCountsAndRejectDuplicateOrImpossibleProgress() {
        var work = new ApiaryRetainedCycles();
        assertTrue(work.accept(0, 9, bee(3)));
        var legacy = work.save();
        var restored = new ApiaryRetainedCycles();
        restored.load(legacy, 1);
        assertEquals(9, restored.counts[0]);
        assertFalse(restored.conversionCompleted[0]);
        assertFalse(restored.myriadCompleted[0]);
        var duplicate = legacy.copy();
        duplicate.add(legacy.getCompound(0).copy());
        assertThrows(IllegalArgumentException.class, () -> new ApiaryRetainedCycles().load(duplicate, 1));
        legacy.getCompound(0).putBoolean("myriad_completed", true);
        assertThrows(IllegalArgumentException.class, () -> new ApiaryRetainedCycles().load(legacy, 1));
    }
}
