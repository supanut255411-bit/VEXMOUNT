package dev.vexmount.mount;

import dev.vexmount.VexMountInitializer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnReason;
import net.minecraft.entity.passive.AbstractHorseEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

/** Creates a mount entity and makes it rideable (tame + saddle for steerable animals, harness for Happy Ghast). */
public final class MountSpawner {
    private MountSpawner() {}

    /** @return the spawned entity, or null if Minecraft could not create or add it */
    public static Entity spawn(ServerWorld world, MountCapability cap, Vec3d pos, float yaw) {
        EntityType<?> type = Registries.ENTITY_TYPE.get(cap.entityId());
        Entity entity = type.create(world, SpawnReason.COMMAND);
        if (entity == null) return null;
        entity.setPosition(pos.x, pos.y, pos.z);
        entity.setYaw(yaw);
        prepare(entity, cap);
        return world.spawnEntity(entity) ? entity : null;
    }

    private static void prepare(Entity entity, MountCapability cap) {
        if (entity instanceof AbstractHorseEntity horse) {
            horse.setTame(true); // untamed horses throw their rider
        }
        if (entity instanceof LivingEntity living) {
            if (cap.requiresSaddle()) {
                living.equipStack(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
            }
            if (cap.requiresHarness()) {
                Identifier harness = Identifier.of("minecraft", "white_harness");
                if (Registries.ITEM.containsId(harness)) {
                    living.equipStack(EquipmentSlot.BODY, new ItemStack(Registries.ITEM.get(harness)));
                } else {
                    VexMountInitializer.LOG.warn("[VexMount] Item {} not found; the {} will have no harness and cannot be ridden.", harness, cap.shortName());
                }
            }
        }
    }
}
