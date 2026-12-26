package com.ayoshiko.productivebeesgenesis.resource.ars;

import com.ayoshiko.productivebeesgenesis.resource.ResourceScalarOutput;
import com.hollingsworth.arsnouveau.api.source.ISourceTile;

/** Ars 4 的只出不入视图。所有变更方法都返回操作后的可见余额。 */
public final class ResourceSourceOutput implements ISourceTile {
    private final ResourceScalarOutput access;

    public ResourceSourceOutput(ResourceScalarOutput access) {
        this.access = access;
    }

    @Override public int getTransferRate() { return access.canExtract() ? Integer.MAX_VALUE : 0; }
    @Override public boolean canAcceptSource() { return false; }
    @Override public int getSource() { return (int) Math.min(Integer.MAX_VALUE, access.stored()); }
    @Override public int getMaxSource() { return (int) Math.min(Integer.MAX_VALUE, access.capacity()); }
    @Override public void setMaxSource(int maximum) {}
    @Override public int setSource(int amount) { return getSource(); }
    @Override public int addSource(int amount) { return getSource(); }

    @Override
    public int removeSource(int amount) {
        if (amount > 0) access.extract(amount, false);
        return getSource();
    }
}
