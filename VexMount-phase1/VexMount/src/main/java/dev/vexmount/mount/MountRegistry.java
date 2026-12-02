package dev.vexmount.mount;

import dev.vexmount.VexMountInitializer;
import net.minecraft.entity.Entity;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Registry of mount types VexMount can track. Entries are checked against the live entity-type
 * registry, so a type that does not exist in this Minecraft build is skipped (and logged) instead of
 * being assumed. Types that cannot be verified yet (nautilus variants, camel husk, llamas, modded
 * mounts) are intentionally absent.
 */
public final class MountRegistry {
    private static final Map<String, MountCapability> BY_NAME = new LinkedHashMap<>();
    private static final Map<Identifier, MountCapability> BY_ID = new HashMap<>();

    private MountRegistry() {}

    public static void init() {
        BY_NAME.clear();
        BY_ID.clear();

        // Ground (every one needs a saddle to be steered; passenger-only use works without)
        for (String n : List.of("horse", "donkey", "mule", "skeleton_horse", "zombie_horse", "pig")) {
            add(n, MountCategory.GROUND, 1, false, false, true, true, false);
        }
        add("camel", MountCategory.GROUND, 2, false, false, true, true, false);
        add("strider", MountCategory.GROUND, 1, false, false, true, true, false);

        // Aquatic: boats carry 2, chest boats/rafts carry 1
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak")) {
            add(wood + "_boat", MountCategory.AQUATIC, 2, false, true, false, false, false);
            add(wood + "_chest_boat", MountCategory.AQUATIC, 1, false, true, false, false, false);
        }
        add("bamboo_raft", MountCategory.AQUATIC, 2, false, true, false, false, false);
        add("bamboo_chest_raft", MountCategory.AQUATIC, 1, false, true, false, false, false);

        // Flying
        add("happy_ghast", MountCategory.FLYING, 4, true, false, false, false, true);

        // Rail (chest/hopper/etc. minecarts cannot be ridden, so they are not registered)
        add("minecart", MountCategory.RAIL, 1, false, false, false, false, false);

        VexMountInitializer.LOG.info("[VexMount] Registered {} mount types.", BY_NAME.size());
    }

    private static void add(String shortName, MountCategory cat, int capacity, boolean fly, boolean swim,
                            boolean land, boolean saddle, boolean harness) {
        Identifier id = Identifier.of("minecraft", shortName);
        if (!Registries.ENTITY_TYPE.containsId(id)) {
            VexMountInitializer.LOG.warn("[VexMount] Entity type {} does not exist in this build; skipped.", id);
            return;
        }
        MountCapability cap = new MountCapability(id, shortName, cat, capacity, fly, swim, land, saddle, harness);
        BY_NAME.put(shortName, cap);
        BY_ID.put(id, cap);
    }

    public static MountCapability byShortName(String name) {
        if (name == null) return null;
        String n = name.toLowerCase();
        if (n.startsWith("minecraft:")) n = n.substring("minecraft:".length());
        return BY_NAME.get(n);
    }

    public static MountCapability byEntityId(Identifier id) {
        return BY_ID.get(id);
    }

    public static MountCapability byEntity(Entity entity) {
        return BY_ID.get(Registries.ENTITY_TYPE.getId(entity.getType()));
    }

    public static Collection<MountCapability> all() {
        return BY_NAME.values();
    }

    public static List<String> shortNames() {
        return new ArrayList<>(BY_NAME.keySet());
    }
}
