package com.ayoshiko.productivebeesgenesis.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PatchouliMyriadEggCompatibilityTest {
	private static final Path ENTRIES = Path.of(
			"src/main/resources/assets/productivebeesgenesis/patchouli_books/guide");

	@Test
	@DisplayName("Forge 1.20.1 Patchouli 万象教程使用 EntityTag 展示彩色刷怪蛋")
	void myriadEggUsesForgeItemNbt() throws Exception {
		for (String language : List.of("zh_cn", "en_us")) {
			Path entries = ENTRIES.resolve(language).resolve("entries");
			JsonObject gettingStarted = readJson(entries.resolve("getting_started/genesis_bees.json"));
			JsonObject myriad = readJson(entries.resolve("automation/myriad.json"));
			String expectedEggData = "EntityTag:{id:'productivebees:configurable_bee',type:'productivebees:myriadcreations'}";
			assertTrue(gettingStarted.get("icon").getAsString().contains(expectedEggData));
			assertTrue(myriad.get("icon").getAsString().contains(expectedEggData));

			JsonObject egg = myriad.getAsJsonArray("pages").get(0).getAsJsonObject().getAsJsonObject("item");
			assertEquals("productivebees:spawn_egg_configurable_bee", egg.get("item").getAsString());
			JsonObject entityTag = egg.getAsJsonObject("nbt").getAsJsonObject("EntityTag");
			assertEquals("productivebees:configurable_bee", entityTag.get("id").getAsString());
			assertEquals("productivebees:myriadcreations", entityTag.get("type").getAsString());
			assertFalse(egg.has("components"), "Patchouli 1.20.1 不解析新版本 components 字段");

			for (var pageElement : myriad.getAsJsonArray("pages")) {
				JsonObject page = pageElement.getAsJsonObject();
				if (page.has("item")) {
					JsonObject item = page.getAsJsonObject("item");
					assertTrue(item.has("nbt"), "可配置蜂种的教程物品需要使用 Forge EntityTag");
					assertFalse(item.has("components"));
				}
			}
		}
	}

	private static JsonObject readJson(Path path) throws Exception {
		try (Reader reader = Files.newBufferedReader(path)) {
			return JsonParser.parseReader(reader).getAsJsonObject();
		}
	}
}
