package com.ayoshiko.productivebeesgenesis.client.jei;

import cy.jdkdigital.productivebees.common.recipe.BeeBreedingRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeConversionRecipe;
import cy.jdkdigital.productivebees.common.recipe.BeeFishingRecipe;
import cy.jdkdigital.productivebees.compat.jei.ingredients.BeeIngredient;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.util.Lazy;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("minecraft")
class JeiRecipeHiderTest {
    private static final ResourceLocation TARGET = ResourceLocation.parse("test:myriad");
    private static final ResourceLocation OTHER = ResourceLocation.parse("test:other");

    @Test
    void findsBeeIngredientsInActualProductiveBeesRecipeFields() {
        var breeding = new BeeBreedingRecipe(id("breeding"),
                List.of(Lazy.of(() -> bee(OTHER)), Lazy.of(() -> bee(TARGET))), Lazy.of(() -> bee(OTHER)));
        var fishing = new BeeFishingRecipe(id("fishing"), Lazy.of(() -> bee(TARGET)), List.of(), 1.0);
        var conversion = new BeeConversionRecipe(id("conversion"), Lazy.of(() -> bee(OTHER)),
                Lazy.of(() -> bee(TARGET)), null, 100);
        var spawning = new OutputFieldRecipe(List.of(Lazy.of(() -> bee(TARGET))));

        assertTrue(JeiRecipeHider.isRecipeForBeeType(breeding, TARGET.toString()));
        assertTrue(JeiRecipeHider.isRecipeForBeeType(fishing, TARGET.toString()));
        assertTrue(JeiRecipeHider.isRecipeForBeeType(conversion, TARGET.toString()));
        assertTrue(JeiRecipeHider.isRecipeForBeeType(spawning, TARGET.toString()));
        assertFalse(JeiRecipeHider.isRecipeForBeeType(new BeeFishingRecipe(id("other"),
                Lazy.of(() -> bee(OTHER)), List.of(), 1.0), TARGET.toString()));
    }

    private static BeeIngredient bee(ResourceLocation id) {
        return new BeeIngredient(null, id);
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.parse("test:" + path);
    }

    /** Matches PB 12 BeeSpawningRecipe's public Lazy<BeeIngredient> output field shape. */
    private static final class OutputFieldRecipe {
        public final List<Lazy<BeeIngredient>> output;

        private OutputFieldRecipe(List<Lazy<BeeIngredient>> output) {
            this.output = output;
        }
    }
}
