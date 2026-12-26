package com.ayoshiko.productivebeesgenesis.mixin.beehive;

import com.ayoshiko.productivebeesgenesis.resource.ResourceOutputAccess;
import com.hollingsworth.arsnouveau.api.source.ISourceTile;
import cy.jdkdigital.productivebees.common.block.entity.AdvancedBeehiveBlockEntityAbstract;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = {TileEntityMekanism.class, AdvancedBeehiveBlockEntityAbstract.class}, remap = false)
public abstract class ResourceArsSourceMixin implements ISourceTile {
    @Unique
    private ISourceTile genesis$source() {
        var access = ResourceOutputAccess.find((BlockEntity) (Object) this);
        return access == null ? null : (ISourceTile) access.sourceCapability();
    }

    @Override
    public int getTransferRate() {
        var source = genesis$source();
        return source == null ? 0 : source.getTransferRate();
    }

    @Override public boolean canAcceptSource() { return false; }

    @Override
    public int getSource() {
        var source = genesis$source();
        return source == null ? 0 : source.getSource();
    }

    @Override
    public int getMaxSource() {
        var source = genesis$source();
        return source == null ? 0 : source.getMaxSource();
    }

    @Override public void setMaxSource(int maximum) {}
    @Override public int setSource(int amount) { return getSource(); }
    @Override public int addSource(int amount) { return getSource(); }

    @Override
    public int removeSource(int amount) {
        var source = genesis$source();
        return source == null ? 0 : source.removeSource(amount);
    }
}
