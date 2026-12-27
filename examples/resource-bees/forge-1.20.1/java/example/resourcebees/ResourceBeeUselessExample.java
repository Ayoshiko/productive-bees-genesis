package example.resourcebees;

import com.ayoshiko.productivebeesgenesis.resource.ResourceCentrifugeRecipe;
import com.sorrowmist.useless.api.recipe.IRecipeAdapter;
import com.sorrowmist.useless.content.recipe.AdvancedAlloyFurnaceRecipe;
import com.sorrowmist.useless.content.recipe.AlloyFurnaceRecipeManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import java.util.List;

/**
 * Load this class only in the optional AE2 + Useless 20.2.5.6 integration.
 * Genesis already registers the adapter at common setup. Reuse it to avoid duplicate conversions.
 * Unsupported ME keys, random yields and mixed PB + Genesis outputs have no static projection.
 * Useless owns the resulting inventory. Do not also credit a Genesis account.
 */
public final class ResourceBeeUselessExample {
    private ResourceBeeUselessExample() {}

    public static List<AdvancedAlloyFurnaceRecipe> conversions(ServerLevel level, ResourceLocation recipeId) {
        return convert(level, adapter(), recipeId);
    }

    public static AdvancedAlloyFurnaceRecipe lookup(ServerLevel level, ItemStack input) {
        return AlloyFurnaceRecipeManager.getInstance().findRecipe(level, List.of(input.copy()), List.of(),
                adapter().getMoldItem());
    }

    private static IRecipeAdapter<?> adapter() {
        var manager = AlloyFurnaceRecipeManager.getInstance();
        var adapters = manager.getRegisteredAdapters().stream()
                .filter(a -> "productivebeesgenesis".equals(manager.getAdapterSourceId(a)))
                .filter(a -> a.getRecipeClass() == ResourceCentrifugeRecipe.class).toList();
        if (adapters.size() != 1) throw new IllegalStateException("Expected one Genesis centrifuge adapter, got " + adapters.size());
        return adapters.get(0);
    }

    private static <T extends Recipe<?>> List<AdvancedAlloyFurnaceRecipe> convert(
            ServerLevel level, IRecipeAdapter<T> adapter, ResourceLocation recipeId) {
        var recipe = adapter.getGeneratedRecipes(level).stream().filter(holder -> holder.id().equals(recipeId))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("No current centrifuge recipe " + recipeId));
        return adapter.convertAll(recipe, level);
    }
}
