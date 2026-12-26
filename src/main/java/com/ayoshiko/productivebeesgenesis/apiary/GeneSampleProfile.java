package com.ayoshiko.productivebeesgenesis.apiary;

import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

import static com.ayoshiko.productivebeesgenesis.apiary.BeeNbtHelper.geneValue;

/** Immutable snapshot of the integer attributes saved by ProductiveBee. */
record GeneSampleProfile(int productivity, int endurance, int temper, int behavior, int weatherTolerance) {
    private static final GeneSampleProfile DEFAULT = new GeneSampleProfile(0, 0, 1, 0, 0);

    static GeneSampleProfile fromBeeData(@Nullable CompoundTag beeData) {
        if (beeData == null) return DEFAULT;
        return new GeneSampleProfile(geneValue(beeData, GeneAttribute.PRODUCTIVITY),
                geneValue(beeData, GeneAttribute.ENDURANCE), geneValue(beeData, GeneAttribute.TEMPER),
                geneValue(beeData, GeneAttribute.BEHAVIOR), geneValue(beeData, GeneAttribute.WEATHER_TOLERANCE));
    }

    int value(GeneAttribute attribute) {
        return switch (attribute) {
            case PRODUCTIVITY -> productivity;
            case ENDURANCE -> endurance;
            case TEMPER -> temper;
            case BEHAVIOR -> behavior;
            case WEATHER_TOLERANCE -> weatherTolerance;
            case TYPE -> throw new IllegalArgumentException("TYPE is represented by the bee registry key");
        };
    }
}
