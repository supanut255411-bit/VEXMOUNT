package dev.vexmount.mount;

import dev.vexmount.VexMountInitializer;
import dev.vexmount.util.Compat;
import net.minecraft.entity.Entity;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Owns every managed mount: registration, lookup, the staggered reconcile pass, persistence and the
 * runtime metrics shown by /vexbot vexmount status. Main-thread only.
 *
 * The real passenger relationship on the Minecraft entity is the source of truth. Reconcile rebuilds
 * each mount's ordered passenger list from the entity's actual passengers, so a bot that dismounted,
 * died or was removed by anything (including VexBot itself) simply drops out of the list.
 */
public final class MountManager {
    private static final int RECONCILE_INTERVAL = 20;   // each mount is checked once per second, staggered by id hash
    private static final int SAVE_INTERVAL = 6000;      // autosave when dirty, every 5 minutes
    private static final int MISS_LIMIT = 3;            // consecutive misses (chunk loaded, entity absent) before purge

    private final Map<String, ManagedMount> mounts = new LinkedHashMap<>();
    private final Map<String, String> botIndex = new HashMap<>(); // lower-case bot name -> mount id
    private final PassengerManager passengers = new PassengerManager(this);

    private int nextId = 1;
    private int happyGhastDefaultCapacity = 4;
    private boolean dirty;
    private long tickCounter;
    private long reconcileCalls;
    private long reconcileNanos;
    private long slowestTickNanos;

    public PassengerManager passengers() { return passengers; }

    // ---------------------------------------------------------------- lookup

    public Collection<ManagedMount> all() { return mounts.values(); }

    public Optional<ManagedMount> get(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(mounts.get(id.toLowerCase()));
    }

    public Optional<ManagedMount> ofBot(String botName) {
        if (botName == null) return Optional.empty();
        String id = botIndex.get(botName.toLowerCase());
        return id == null ? Optional.empty() : Optional.ofNullable(mounts.get(id));
    }

    public MountCapability capabilityOf(ManagedMount m) {
        return MountRegistry.byEntityId(m.typeId());
    }

    /** The live entity of a mount, or null when it is unloaded or gone. */
    public Entity resolveEntity(MinecraftServer server, ManagedMount m) {
        ServerWorld preferred = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, m.dimension()));
        if (preferred != null) {
            Entity e = preferred.getEntity(m.entityUuid());
            if (e != null && !e.isRemoved()) return e;
        }
        for (ServerWorld w : server.getWorlds()) {
            if (w == preferred) continue;
            Entity e = w.getEntity(m.entityUuid());
            if (e != null && !e.isRemoved()) return e;
        }
        return null;
    }

    // ---------------------------------------------------------------- registration

    public ManagedMount register(Entity entity, MountCapability cap) {
        String id = "m" + nextId++;
        int capacity = cap.shortName().equals("happy_ghast")
                ? Math.min(happyGhastDefaultCapacity, cap.maxConfigurableCapacity())
                : cap.maxConfigurableCapacity();
        ServerWorld world = Compat.worldOf(entity);
        BlockPos p = entity.getBlockPos();
        ManagedMount m = new ManagedMount(id, entity.getUuid(), cap.entityId(), capacity,
                world.getRegistryKey().getValue(), p.getX(), p.getY(), p.getZ());
        mounts.put(id, m);
        dirty = true;
        return m;
    }

    public void remove(ManagedMount m) {
        mounts.remove(m.id());
        reindex();
        dirty = true;
    }

    void reindex() {
        botIndex.clear();
        for (ManagedMount m : mounts.values()) {
            for (String p : m.passengers()) botIndex.put(p.toLowerCase(), m.id());
        }
    }

    public void markDirty() { dirty = true; }

    public int happyGhastDefaultCapacity() { return happyGhastDefaultCapacity; }

    public void setHappyGhastDefaultCapacity(int n) {
        happyGhastDefaultCapacity = Math.max(1, Math.min(4, n));
        dirty = true;
    }

    // ---------------------------------------------------------------- reconcile

    /**
     * Rebuilds the mount's ordered passenger list from the entity's real passengers (tracked bots
     * only), detects pilot succession and refreshes the vehicle state. Does not touch the world.
     */
    void syncOrder(MinecraftServer server, ManagedMount m, Entity entity) {
        List<String> before = new ArrayList<>(m.passengers());
        List<String> after = new ArrayList<>();
        for (Entity p : entity.getPassengerList()) {
            if (p instanceof ServerPlayerEntity sp && sp.isAlive()) {
                String n = sp.getNameForScoreboard();
                for (String tracked : before) {
                    if (tracked.equalsIgnoreCase(n)) {
                        after.add(tracked);
                        break;
                    }
                }
            }
        }
        if (!after.equals(before)) {
            m.setPassengers(after);
            reindex();
            dirty = true;
        }

        String pilot = m.pilot();
        String previous = m.lastPilot();
        boolean succession = previous != null && (pilot == null || !previous.equalsIgnoreCase(pilot));
        if (succession) {
            if (pilot != null) {
                VexMountInitializer.LOG.info("[VexMount] Mount {}: pilot {} is gone, seat 1 is now {}.", m.id(), previous, pilot);
            } else {
                VexMountInitializer.LOG.info("[VexMount] Mount {}: pilot {} is gone and nobody is aboard.", m.id(), previous);
            }
        }
        m.setLastPilot(pilot);

        if (after.isEmpty()) m.setVehicleState(VehicleState.UNASSIGNED);
        else if (succession && pilot != null && m.isHappyGhast()) m.setVehicleState(VehicleState.PILOT_TRANSFER);
        else m.setVehicleState(VehicleState.IDLE);
    }

    /** @return true when the mount record is stale and must be dropped */
    private boolean reconcile(MinecraftServer server, ManagedMount m) {
        Entity entity = resolveEntity(server, m);
        if (entity == null) {
            ServerWorld w = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, m.dimension()));
            boolean chunkLoaded = w != null && w.isChunkLoaded(m.lastX() >> 4, m.lastZ() >> 4);
            m.setLoaded(false);
            if (chunkLoaded) {
                m.setMissCount(m.missCount() + 1);
                return m.missCount() >= MISS_LIMIT;
            }
            m.setMissCount(0); // chunk simply not loaded: keep the record, it is not stale
            return false;
        }
        m.setMissCount(0);
        m.setLoaded(true);
        if (!entity.isAlive()) return true;
        BlockPos p = entity.getBlockPos();
        m.setLocation(Compat.worldOf(entity).getRegistryKey().getValue(), p.getX(), p.getY(), p.getZ());
        syncOrder(server, m, entity);
        return false;
    }

    /** Runs a reconcile for one mount right now. @return true when the mount was purged as stale. */
    public boolean recheckNow(MinecraftServer server, ManagedMount m) {
        if (reconcile(server, m)) {
            VexMountInitializer.LOG.info("[VexMount] Mount {} no longer exists; record removed.", m.id());
            remove(m);
            return true;
        }
        return false;
    }

    public void tick(MinecraftServer server) {
        tickCounter++;
        if (!mounts.isEmpty()) {
            long start = System.nanoTime();
            List<ManagedMount> stale = null;
            for (ManagedMount m : mounts.values()) {
                if (Math.floorMod(m.id().hashCode() + tickCounter, RECONCILE_INTERVAL) != 0) continue;
                long t = System.nanoTime();
                boolean drop = reconcile(server, m);
                reconcileNanos += System.nanoTime() - t;
                reconcileCalls++;
                if (drop) {
                    if (stale == null) stale = new ArrayList<>();
                    stale.add(m);
                }
            }
            if (stale != null) {
                for (ManagedMount m : stale) {
                    VexMountInitializer.LOG.info("[VexMount] Mount {} ({}) no longer exists; record removed.", m.id(), m.typeId());
                    mounts.remove(m.id());
                }
                reindex();
                dirty = true;
            }
            long total = System.nanoTime() - start;
            if (total > slowestTickNanos) slowestTickNanos = total;
        }
        if (dirty && tickCounter % SAVE_INTERVAL == 0) save(server);
    }

    // ---------------------------------------------------------------- persistence

    public void load(MinecraftServer server) {
        mounts.clear();
        botIndex.clear();
        nextId = 1;
        happyGhastDefaultCapacity = 4;
        dirty = false;
        reconcileCalls = 0;
        reconcileNanos = 0;
        slowestTickNanos = 0;
        tickCounter = 0;

        Path file = MountPersistence.file(server);
        try {
            MountPersistence.Snapshot s = MountPersistence.read(file);
            nextId = Math.max(1, s.nextId());
            happyGhastDefaultCapacity = Math.max(1, Math.min(4, s.happyGhastDefaultCapacity()));
            int skipped = s.skipped();
            for (ManagedMount m : s.mounts()) {
                MountCapability cap = MountRegistry.byEntityId(m.typeId());
                if (cap == null) {
                    skipped++;
                    continue;
                }
                m.setCapacity(Math.max(1, Math.min(m.capacity(), cap.maxConfigurableCapacity())));
                if (m.passengers().size() > m.capacity()) m.setPassengers(m.passengers().subList(0, m.capacity()));
                if (mounts.putIfAbsent(m.id(), m) != null) {
                    skipped++;
                    continue;
                }
                if (m.id().startsWith("m")) {
                    try {
                        nextId = Math.max(nextId, Integer.parseInt(m.id().substring(1)) + 1);
                    } catch (NumberFormatException ignored) {
                        // non-numeric id: harmless, nextId stays as is
                    }
                }
            }
            reindex();
            VexMountInitializer.LOG.info("[VexMount] Loaded {} managed mount(s){}.", mounts.size(),
                    skipped > 0 ? " (" + skipped + " unusable entr" + (skipped == 1 ? "y" : "ies") + " skipped)" : "");
        } catch (IOException | RuntimeException e) {
            VexMountInitializer.LOG.error("[VexMount] Could not read {}: {}. Starting empty; the unreadable file is kept as a backup.", file, e.toString());
            try {
                Files.copy(file, file.resolveSibling("mounts.json.corrupt-" + System.currentTimeMillis()));
            } catch (IOException | RuntimeException backupFailure) {
                VexMountInitializer.LOG.error("[VexMount] Backup of the unreadable file also failed: {}", backupFailure.toString());
            }
        }
    }

    public void save(MinecraftServer server) {
        Path file = MountPersistence.file(server);
        try {
            MountPersistence.write(file, new MountPersistence.Snapshot(nextId, happyGhastDefaultCapacity,
                    new ArrayList<>(mounts.values()), 0));
            dirty = false;
        } catch (IOException | RuntimeException e) {
            VexMountInitializer.LOG.error("[VexMount] Could not save {}: {}", file, e.toString());
        }
    }

    // ---------------------------------------------------------------- metrics (real data only)

    public int mountCount() { return mounts.size(); }

    public int loadedCount() {
        int n = 0;
        for (ManagedMount m : mounts.values()) if (m.loaded()) n++;
        return n;
    }

    public int seatsTotal() {
        int n = 0;
        for (ManagedMount m : mounts.values()) n += m.capacity();
        return n;
    }

    public int seatsOccupied() {
        int n = 0;
        for (ManagedMount m : mounts.values()) n += m.passengers().size();
        return n;
    }

    public long reconcileCalls() { return reconcileCalls; }

    public double avgReconcileMicros() {
        return reconcileCalls == 0 ? 0.0 : (reconcileNanos / 1000.0) / reconcileCalls;
    }

    public double slowestTickMicros() { return slowestTickNanos / 1000.0; }
}
