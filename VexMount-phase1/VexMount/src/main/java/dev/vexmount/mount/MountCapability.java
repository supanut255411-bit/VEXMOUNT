package dev.vexmount.mount;

import net.minecraft.util.Identifier;

/**
 * What a mount type can really do, taken from vanilla behavior. Only facts that are known today live
 * here; speed, acceleration, armor and variant data are added together with the controllers and
 * customization code that use them.
 */
public record MountCapability(
        Identifier entityId,
        String shortName,
        MountCategory category,
        int nativeCapacity,
        boolean canFly,
        boolean canSwim,
        boolean canTravelOnLand,
        boolean requiresSaddle,
        boolean requiresHarness) {

    /** Highest capacity a managed mount of this type may be configured to (native seats only for now). */
    public int maxConfigurableCapacity() {
        return Math.min(4, nativeCapacity);
    }
}
