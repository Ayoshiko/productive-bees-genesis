package com.ayoshiko.productivebeesgenesis.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

class BeeConfigApplierTest {
	@Test
	void configuredMyriadGenesUseTheIntegerTagsReadByProductiveBees12() {
		CompoundTag data = new CompoundTag();
		BeeConfigApplier.putBeeAttributes(data, "weather_tolerance.any", "temper.hostile",
				"behavior.metaturnal", "endurance.strong", "productivity.very_high");

		assertIntegerGene(data, "weather_tolerance", 2);
		assertIntegerGene(data, "temper", 3);
		assertIntegerGene(data, "behavior", 2);
		assertIntegerGene(data, "endurance", 3);
		assertIntegerGene(data, "productivity", 3);
	}

	@Test
	void changingConfiguredGenesReplacesTheOldNumericValues() {
		CompoundTag data = new CompoundTag();
		BeeConfigApplier.putBeeAttributes(data, "weather_tolerance.any", "temper.passive",
				"behavior.metaturnal", "endurance.strong", "productivity.very_high");
		BeeConfigApplier.putBeeAttributes(data, "weather_tolerance.none", "temper.aggressive",
				"behavior.nocturnal", "endurance.weak", "productivity.medium");

		assertIntegerGene(data, "weather_tolerance", 0);
		assertIntegerGene(data, "temper", 2);
		assertIntegerGene(data, "behavior", 1);
		assertIntegerGene(data, "endurance", 0);
		assertIntegerGene(data, "productivity", 1);
	}

	private static void assertIntegerGene(CompoundTag data, String key, int expected) {
		assertTrue(data.contains(key, Tag.TAG_INT), key + " must be stored as an integer");
		assertEquals(expected, data.getInt(key));
	}
}
