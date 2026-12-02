package dev.vexmount.mount;

import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.util.Compat;
import net.minecraft.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * Passenger operations. Everything here uses real Minecraft riding (startRiding/stopRiding) and then
 * verifies the result against the entity, so a vehicle that refuses a passenger is reported instead
 * of being recorded. Phase 1 uses each vehicle's native seats only; capacities above a vehicle's
 * native capacity are rejected because VexMount has no custom seat system yet.
 */
public final class PassengerManager {
    public record Result(boolean ok, String message) {}

    /** Command-level assignment teleports nothing, so the bot must already be close. */
    public static final double MAX_ASSIGN_DISTANCE = 32.0;

    private final MountManager manager;

    PassengerManager(MountManager manager) {
        this.manager = manager;
    }

    private static Result success(String m) { return new Result(true, m); }
    private static Result failure(String m) { return new Result(false, m); }

    private static String canonical(ManagedMount m, String botName) {
        if (botName == null) return null;
        for (String p : m.passengers()) if (p.equalsIgnoreCase(botName)) return p;
        return null;
    }

    private void finish(MinecraftServer server, ManagedMount m, Entity mount) {
        manager.syncOrder(server, m, mount);
        manager.reindex();
        manager.markDirty();
    }

    // ---------------------------------------------------------------- capacity

    public Result setCapacity(ManagedMount m, int n) {
        MountCapability cap = manager.capabilityOf(m);
        if (cap == null) return failure("Mount " + m.id() + " has an unknown type (" + m.typeId() + ").");
        if (n < 1 || n > 4) return failure("Capacity must be between 1 and 4.");
        if (n > cap.nativeCapacity()) {
            return failure(cap.shortName() + " has " + cap.nativeCapacity() + " native seat(s); VexMount has no custom seat system yet, so "
                    + n + " is not possible.");
        }
        if (n < m.passengers().size()) {
            return failure("Mount " + m.id() + " carries " + m.passengers().size()
                    + " passenger(s). Remove passengers first; lowering capacity never ejects anyone.");
        }
        m.setCapacity(n);
        manager.markDirty();
        return success("Mount " + m.id() + " capacity set to " + n + ".");
    }

    // ---------------------------------------------------------------- add / remove / clear

    public Result add(MinecraftServer server, ManagedMount m, String botName) {
        Entity mount = manager.resolveEntity(server, m);
        if (mount == null) return failure("Mount " + m.id() + " is not loaded.");
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, botName);
        if (bot == null) return failure("'" + botName + "' is not an online VexBot bot.");
        if (!bot.isAlive()) return failure(bot.getNameForScoreboard() + " is dead.");
        String name = bot.getNameForScoreboard();

        if (canonical(m, name) != null) return failure(name + " is already a passenger of mount " + m.id() + ".");
        var other = manager.ofBot(name);
        if (other.isPresent()) return failure(name + " is already assigned to mount " + other.get().id() + ". Remove it there first.");
        if (bot.hasVehicle()) return failure(name + " is already riding something else. Dismount it first.");
        if (m.passengers().size() >= m.capacity()) {
            return failure("Mount " + m.id() + " is full (" + m.passengers().size() + "/" + m.capacity() + ").");
        }
        if (Compat.worldOf(bot) != Compat.worldOf(mount)) return failure(name + " is in a different dimension than mount " + m.id() + ".");
        if (bot.distanceTo(mount) > MAX_ASSIGN_DISTANCE) {
            return failure(name + " is more than " + (int) MAX_ASSIGN_DISTANCE + " blocks from mount " + m.id() + ".");
        }

        boolean started = bot.startRiding(mount, false);
        if (!started || bot.getVehicle() != mount) {
            return failure("Minecraft refused to seat " + name + " on mount " + m.id()
                    + " (it may need a saddle/harness, be a baby, or have no free native seat).");
        }
        m.passengers().add(name);
        finish(server, m, mount);
        return success(name + " is now in seat " + (m.passengers().indexOf(name) + 1) + " of mount " + m.id() + ".");
    }

    public Result remove(MinecraftServer server, ManagedMount m, String botName) {
        String name = canonical(m, botName);
        if (name == null) return failure(botName + " is not a passenger of mount " + m.id() + ".");
        Entity mount = manager.resolveEntity(server, m);
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
        if (bot != null && mount != null && bot.getVehicle() == mount) bot.stopRiding();
        m.passengers().remove(name);
        if (mount != null) finish(server, m, mount);
        else {
            manager.reindex();
            manager.markDirty();
        }
        return success(name + " left mount " + m.id() + ".");
    }

    public Result clear(MinecraftServer server, ManagedMount m) {
        if (m.passengers().isEmpty()) return failure("Mount " + m.id() + " has no passengers.");
        int n = m.passengers().size();
        Entity mount = manager.resolveEntity(server, m);
        for (String name : new ArrayList<>(m.passengers())) {
            ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
            if (bot != null && mount != null && bot.getVehicle() == mount) bot.stopRiding();
        }
        m.passengers().clear();
        if (mount != null) finish(server, m, mount);
        else {
            manager.reindex();
            manager.markDirty();
        }
        return success("Removed " + n + " passenger(s) from mount " + m.id() + ".");
    }

    // ---------------------------------------------------------------- seats / pilot

    /**
     * Moves a passenger to a seat (1 = pilot). Seats fill in order, so the target seat must already be
     * occupied. Re-seating briefly dismounts the affected bots, so it is refused for flying mounts
     * that are off the ground (a mid-air dismount would drop them).
     */
    public Result setSeat(MinecraftServer server, ManagedMount m, String botName, int seat) {
        String name = canonical(m, botName);
        if (name == null) return failure(botName + " is not a passenger of mount " + m.id() + ".");
        Entity mount = manager.resolveEntity(server, m);
        if (mount == null) return failure("Mount " + m.id() + " is not loaded.");
        if (seat < 1 || seat > m.capacity()) return failure("Seat must be between 1 and " + m.capacity() + " for mount " + m.id() + ".");
        if (seat > m.passengers().size()) {
            return failure("Seats fill in order; mount " + m.id() + " has " + m.passengers().size() + " passenger(s), so valid seats are 1-"
                    + m.passengers().size() + ".");
        }
        int current = m.passengers().indexOf(name) + 1;
        if (current == seat) return success(name + " already sits in seat " + seat + ".");

        MountCapability cap = manager.capabilityOf(m);
        if (cap != null && cap.canFly() && !mount.isOnGround()) {
            return failure("Mount " + m.id() + " is airborne. Re-seating dismounts bots for a moment and would drop them; land it first.");
        }

        List<String> desired = new ArrayList<>(m.passengers());
        desired.remove(name);
        desired.add(seat - 1, name);

        int k = 0;
        while (k < desired.size() && desired.get(k).equals(m.passengers().get(k))) k++;

        List<ServerPlayerEntity> moving = new ArrayList<>();
        for (int i = k; i < desired.size(); i++) {
            ServerPlayerEntity b = VexBotIntegration.resolveBot(server, desired.get(i));
            if (b == null || b.getVehicle() != mount) {
                return failure("Cannot re-seat: " + desired.get(i) + " is not aboard right now.");
            }
            moving.add(b);
        }
        for (int i = moving.size() - 1; i >= 0; i--) moving.get(i).stopRiding();

        List<String> failed = new ArrayList<>();
        for (ServerPlayerEntity b : moving) {
            if (!b.startRiding(mount, false) || b.getVehicle() != mount) failed.add(b.getNameForScoreboard());
        }
        finish(server, m, mount);
        m.setLastPilot(m.pilot()); // an explicit reseat is not a "succession"
        if (!failed.isEmpty()) {
            return failure("Re-seating partly failed; " + String.join(", ", failed) + " could not be seated again and are now off the mount.");
        }
        return success(name + " moved to seat " + seat + " of mount " + m.id() + ".");
    }

    public Result promote(MinecraftServer server, ManagedMount m, String botName) {
        return setSeat(server, m, botName, 1);
    }
}
