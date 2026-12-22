package com.ayoshiko.productivebeesgenesis.resource.emc;

/** Project Expansion 2.x dropped the loader segment from its Java packages. */
public final class ProjectExpansionClasses {
    private ProjectExpansionClasses() {}

    public static Class<?> find(String relativeName) throws ClassNotFoundException {
        var loader = ProjectExpansionClasses.class.getClassLoader();
        try {
            return Class.forName("cool.furry.mc.projectexpansion." + relativeName, false, loader);
        } catch (ClassNotFoundException modernMissing) {
            try {
                return Class.forName("cool.furry.mc.neoforge.projectexpansion." + relativeName, false, loader);
            } catch (ClassNotFoundException legacyMissing) {
                modernMissing.addSuppressed(legacyMissing);
                throw modernMissing;
            }
        }
    }
}
