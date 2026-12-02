package dev.vexmount.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.CommandNode;
import dev.vexmount.VexMountInitializer;
import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.mount.ManagedMount;
import dev.vexmount.mount.MountCapability;
import dev.vexmount.mount.MountManager;
import dev.vexmount.mount.MountRegistry;
import dev.vexmount.mount.MountSpawner;
import dev.vexmount.mount.PassengerManager;
import dev.vexmount.mount.RidingState;
import dev.vexmount.util.Compat;
import net.minecraft.command.CommandSource;
import net.minecraft.entity.Entity;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

/**
 * Builds the {@code vexmount} subtree and grafts it onto VexBot's existing {@code vexbot} node.
 * There is deliberately no root literal of our own: if the {@code vexbot} node does not exist, nothing
 * is registered. Access control is inherited from VexBot's root node, because Brigadier checks a
 * parent's requirement before it will descend into its children.
 */
public final class VexMountCommand {
    private static final int HELP_PAGE_SIZE = 8;

    private static final SuggestionProvider<ServerCommandSource> MOUNT_IDS = (ctx, builder) -> {
        List<String> ids = new ArrayList<>();
        for (ManagedMount m : VexMountInitializer.manager().all()) ids.add(m.id());
        return CommandSource.suggestMatching(ids, builder);
    };
    private static final SuggestionProvider<ServerCommandSource> BOTS =
            (ctx, builder) -> CommandSource.suggestMatching(VexBotIntegration.listBots(), builder);
    private static final SuggestionProvider<ServerCommandSource> MOBS =
            (ctx, builder) -> CommandSource.suggestMatching(MountRegistry.shortNames(), builder);

    /** Only commands that actually work are listed here. */
    private static final List<String[]> HELP = List.of(
            new String[]{"help [page]", "Show this list."},
            new String[]{"status", "Integration status, seat totals, measured reconcile cost."},
            new String[]{"list", "All managed mounts."},
            new String[]{"inspect <bot>", "Riding state of one bot."},
            new String[]{"inspect mount <mount-id>", "Details of one mount."},
            new String[]{"spawn <bot> <mob>", "Spawn a mount at the bot and seat the bot on it."},
            new String[]{"dismount <bot>", "Take a bot off its mount."},
            new String[]{"despawn <mount-id>", "Remove a mount (passengers are dismounted)."},
            new String[]{"capacity <mount-id> <1-4>", "Set a mount's passenger capacity."},
            new String[]{"capacity status <mount-id>", "Capacity and occupancy of a mount."},
            new String[]{"passenger list <mount-id>", "Passengers in seat order."},
            new String[]{"passenger add <mount-id> <bot>", "Seat a nearby bot."},
            new String[]{"passenger remove <mount-id> <bot>", "Dismount one passenger."},
            new String[]{"passenger clear <mount-id>", "Dismount everyone."},
            new String[]{"passenger seat <mount-id> <bot> <seat>", "Move a passenger to another seat."},
            new String[]{"happy_ghast capacity <1-4>", "Default capacity for newly spawned Happy Ghasts."},
            new String[]{"happy_ghast capacity status", "Default plus every Happy Ghast's capacity."},
            new String[]{"happy_ghast capacity <mount-id> <1-4>", "Capacity of one Happy Ghast."},
            new String[]{"happy_ghast pilot auto", "Re-check pilots of all Happy Ghasts now."},
            new String[]{"happy_ghast pilot <mount-id> <bot>", "Make a passenger the pilot (seat 1)."},
            new String[]{"happy_ghast pilot status <mount-id>", "Current pilot and state."},
            new String[]{"happy_ghast pilot replace <mount-id> <bot>", "Bring a bot aboard if needed and make it pilot."}
    );

    private VexMountCommand() {}

    // ================================================================ registration

    public static void attach(CommandDispatcher<ServerCommandSource> dispatcher) {
        CommandNode<ServerCommandSource> vexbot = dispatcher.getRoot().getChild("vexbot");
        if (vexbot == null) {
            VexMountInitializer.LOG.error("[VexMount] No /vexbot command exists, so /vexbot vexmount was not registered. "
                    + "Is VexBot installed and loaded?");
            return;
        }
        if (vexbot.getChild("vexmount") != null) return; // already attached to this dispatcher
        vexbot.addChild(build().build());
    }

    public static void verifyAttached(MinecraftServer server) {
        CommandNode<ServerCommandSource> vexbot = server.getCommandManager().getDispatcher().getRoot().getChild("vexbot");
        if (vexbot == null || vexbot.getChild("vexmount") == null) {
            VexMountInitializer.LOG.error("[VexMount] /vexbot vexmount is NOT available (VexBot's /vexbot node was "
                    + (vexbot == null ? "missing" : "found but the attach failed") + ").");
        } else {
            VexMountInitializer.LOG.info("[VexMount] /vexbot vexmount is registered.");
        }
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> mountArg() {
        return argument("mount-id", StringArgumentType.word()).suggests(MOUNT_IDS);
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> botArg() {
        return argument("bot", StringArgumentType.word()).suggests(BOTS);
    }

    private static LiteralArgumentBuilder<ServerCommandSource> build() {
        return literal("vexmount")
                .executes(c -> help(c.getSource(), 1))
                .then(literal("help")
                        .executes(c -> help(c.getSource(), 1))
                        .then(argument("page", IntegerArgumentType.integer(1))
                                .executes(c -> help(c.getSource(), IntegerArgumentType.getInteger(c, "page")))))
                .then(literal("status").executes(c -> status(c.getSource())))
                .then(literal("list").executes(c -> list(c.getSource())))
                .then(literal("inspect")
                        .then(literal("mount").then(mountArg().executes(c -> inspectMount(c.getSource(), mountId(c)))))
                        .then(botArg().executes(c -> inspectBot(c.getSource(), botName(c)))))
                .then(literal("spawn").then(botArg()
                        .then(argument("mob", StringArgumentType.word()).suggests(MOBS)
                                .executes(c -> spawn(c.getSource(), botName(c), StringArgumentType.getString(c, "mob"))))))
                .then(literal("dismount").then(botArg().executes(c -> dismount(c.getSource(), botName(c)))))
                .then(literal("despawn").then(mountArg().executes(c -> despawn(c.getSource(), mountId(c)))))
                .then(literal("capacity")
                        .then(literal("status").then(mountArg().executes(c -> capacityStatus(c.getSource(), mountId(c)))))
                        .then(mountArg().then(argument("capacity", IntegerArgumentType.integer(1, 4))
                                .executes(c -> setCapacity(c.getSource(), mountId(c), IntegerArgumentType.getInteger(c, "capacity"), false)))))
                .then(literal("passenger")
                        .then(literal("list").then(mountArg().executes(c -> passengerList(c.getSource(), mountId(c)))))
                        .then(literal("add").then(mountArg().then(botArg()
                                .executes(c -> passengerAdd(c.getSource(), mountId(c), botName(c))))))
                        .then(literal("remove").then(mountArg().then(botArg()
                                .executes(c -> passengerRemove(c.getSource(), mountId(c), botName(c))))))
                        .then(literal("clear").then(mountArg().executes(c -> passengerClear(c.getSource(), mountId(c)))))
                        .then(literal("seat").then(mountArg().then(botArg()
                                .then(argument("seat", IntegerArgumentType.integer(1, 4))
                                        .executes(c -> passengerSeat(c.getSource(), mountId(c), botName(c),
                                                IntegerArgumentType.getInteger(c, "seat"))))))))
                .then(literal("happy_ghast")
                        .then(literal("capacity")
                                .then(literal("status").executes(c -> ghastCapacityStatus(c.getSource())))
                                .then(argument("default", IntegerArgumentType.integer(1, 4))
                                        .executes(c -> ghastDefaultCapacity(c.getSource(), IntegerArgumentType.getInteger(c, "default"))))
                                .then(mountArg().then(argument("capacity", IntegerArgumentType.integer(1, 4))
                                        .executes(c -> setCapacity(c.getSource(), mountId(c), IntegerArgumentType.getInteger(c, "capacity"), true)))))
                        .then(literal("pilot")
                                .then(literal("auto").executes(c -> pilotAuto(c.getSource())))
                                .then(literal("status").then(mountArg().executes(c -> pilotStatus(c.getSource(), mountId(c)))))
                                .then(literal("replace").then(mountArg().then(botArg()
                                        .executes(c -> pilotReplace(c.getSource(), mountId(c), botName(c))))))
                                .then(mountArg().then(botArg()
                                        .executes(c -> pilotSet(c.getSource(), mountId(c), botName(c)))))));
    }

    // ================================================================ helpers

    private static String mountId(CommandContext<ServerCommandSource> c) { return StringArgumentType.getString(c, "mount-id"); }
    private static String botName(CommandContext<ServerCommandSource> c) { return StringArgumentType.getString(c, "bot"); }
    private static MountManager mgr() { return VexMountInitializer.manager(); }

    private static void info(ServerCommandSource src, String msg) {
        src.sendFeedback(() -> Text.literal(msg), false);
    }

    private static void header(ServerCommandSource src, String msg) {
        src.sendFeedback(() -> Text.literal(msg).formatted(Formatting.GOLD), false);
    }

    private static int fail(ServerCommandSource src, String msg) {
        src.sendError(Text.literal(msg));
        return 0;
    }

    private static int reply(ServerCommandSource src, PassengerManager.Result r) {
        if (r.ok()) {
            src.sendFeedback(() -> Text.literal(r.message()).formatted(Formatting.GREEN), false);
            return 1;
        }
        return fail(src, r.message());
    }

    private static boolean needVexBot(ServerCommandSource src) {
        if (VexBotIntegration.available()) return false;
        fail(src, "VexBot integration is unavailable: " + VexBotIntegration.detail());
        return true;
    }

    private static ManagedMount mountOrError(ServerCommandSource src, String id) {
        var m = mgr().get(id);
        if (m.isEmpty()) {
            fail(src, "No managed mount with id '" + id + "'. Use /vexbot vexmount list.");
            return null;
        }
        return m.get();
    }

    private static ManagedMount ghastOrError(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return null;
        if (!m.isHappyGhast()) {
            fail(src, "Mount " + m.id() + " is a " + m.typeId().getPath() + ", not a happy_ghast.");
            return null;
        }
        return m;
    }

    private static String where(ManagedMount m) {
        return m.lastX() + " " + m.lastY() + " " + m.lastZ() + " in " + m.dimension();
    }

    // ================================================================ info commands

    private static int help(ServerCommandSource src, int page) {
        int pages = (HELP.size() + HELP_PAGE_SIZE - 1) / HELP_PAGE_SIZE;
        if (page > pages) return fail(src, "Help has pages 1-" + pages + ".");
        header(src, "VexMount help, page " + page + "/" + pages + " (every command starts with /vexbot vexmount)");
        for (int i = (page - 1) * HELP_PAGE_SIZE; i < Math.min(HELP.size(), page * HELP_PAGE_SIZE); i++) {
            String[] e = HELP.get(i);
            info(src, e[0] + " - " + e[1]);
        }
        if (page < pages) info(src, "Next: /vexbot vexmount help " + (page + 1));
        return 1;
    }

    private static int status(ServerCommandSource src) {
        MountManager m = mgr();
        header(src, "VexMount status (Phase 1: passenger management)");
        info(src, "VexBot integration: " + VexBotIntegration.status() + " - " + VexBotIntegration.detail());
        if (VexBotIntegration.available() && !VexBotIntegration.optionalMethods().isEmpty()) {
            info(src, "VexBotApi methods present for later phases: " + String.join(", ", VexBotIntegration.optionalMethods()));
        }
        info(src, "Managed mounts: " + m.mountCount() + " (loaded " + m.loadedCount() + ", unloaded " + (m.mountCount() - m.loadedCount()) + ")");
        info(src, "Seats: " + m.seatsOccupied() + " occupied of " + m.seatsTotal() + " configured (= mounted bots: " + m.seatsOccupied() + ")");

        Map<String, Integer> byType = new TreeMap<>();
        for (ManagedMount mm : m.all()) byType.merge(mm.typeId().getPath(), 1, Integer::sum);
        if (!byType.isEmpty()) {
            List<String> parts = new ArrayList<>();
            byType.forEach((k, v) -> parts.add(k + " x" + v));
            info(src, "Types: " + String.join(", ", parts));
        }
        info(src, "Navigation / riding AI: not implemented yet. Mounts hold passengers; they do not move on their own.");
        if (m.reconcileCalls() == 0) {
            info(src, "Reconcile cost: no checks measured yet.");
        } else {
            info(src, String.format("Reconcile cost: avg %.1f us per mount check over %d checks; slowest single tick %.1f us.",
                    m.avgReconcileMicros(), m.reconcileCalls(), m.slowestTickMicros()));
        }
        return 1;
    }

    private static int list(ServerCommandSource src) {
        MountManager m = mgr();
        if (m.mountCount() == 0) {
            info(src, "No managed mounts. Create one with /vexbot vexmount spawn <bot> <mob>.");
            return 1;
        }
        header(src, "Managed mounts (" + m.mountCount() + ")");
        for (ManagedMount mm : m.all()) {
            String pilot = mm.pilot() == null ? "-" : mm.pilot();
            info(src, mm.id() + "  " + mm.typeId().getPath() + "  " + mm.passengers().size() + "/" + mm.capacity()
                    + "  pilot=" + pilot + "  " + (mm.loaded() ? "loaded" : "UNLOADED") + "  " + where(mm));
        }
        return 1;
    }

    private static int inspectMount(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        MinecraftServer server = src.getServer();
        MountCapability cap = mgr().capabilityOf(m);
        Entity entity = mgr().resolveEntity(server, m);
        header(src, "Mount " + m.id() + " (" + m.typeId().getPath() + ")");
        info(src, "Entity: " + m.entityUuid() + " - " + (entity != null ? "loaded" : "not loaded"));
        info(src, "Category: " + (cap == null ? "unknown" : cap.category() + ", native seats " + cap.nativeCapacity()));
        info(src, "Capacity: " + m.passengers().size() + "/" + m.capacity() + "   State: " + m.vehicleState());
        info(src, "Last position: " + where(m));
        if (entity != null && cap != null && cap.canFly()) {
            info(src, "Airborne: " + (entity.isOnGround() ? "no" : "yes"));
        }
        if (m.passengers().isEmpty()) {
            info(src, "Passengers: none");
        } else {
            for (int i = 0; i < m.passengers().size(); i++) {
                String name = m.passengers().get(i);
                ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
                String s = bot == null ? "not online" : (bot.isAlive() ? "alive" : "dead");
                info(src, "Seat " + (i + 1) + (i == 0 ? " (pilot)" : "") + ": " + name + " [" + s + "]");
            }
        }
        return 1;
    }

    private static int inspectBot(ServerCommandSource src, String name) {
        if (needVexBot(src)) return 0;
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(src.getServer(), name);
        if (bot == null) return fail(src, "'" + name + "' is not an online VexBot bot.");
        String canonical = bot.getNameForScoreboard();
        RidingState state = bot.hasVehicle() ? RidingState.RIDING : RidingState.IDLE;
        header(src, "Bot " + canonical);
        info(src, "Riding state: " + state + " (Phase 1 distinguishes only IDLE and RIDING)");
        Entity vehicle = bot.getVehicle();
        info(src, "Vehicle: " + (vehicle == null ? "none" : Registries.ENTITY_TYPE.getId(vehicle.getType()).toString()));
        var mm = mgr().ofBot(canonical);
        if (mm.isPresent()) {
            ManagedMount m = mm.get();
            info(src, "Managed mount: " + m.id() + ", seat " + (m.passengers().indexOf(canonical) + 1) + " of " + m.capacity()
                    + (m.passengers().indexOf(canonical) == 0 ? " (pilot)" : ""));
        } else {
            info(src, "Managed mount: none");
        }
        return 1;
    }

    // ================================================================ spawn / dismount / despawn

    private static int spawn(ServerCommandSource src, String botName, String mob) {
        if (needVexBot(src)) return 0;
        MinecraftServer server = src.getServer();
        MountCapability cap = MountRegistry.byShortName(mob);
        if (cap == null) {
            return fail(src, "Unknown mount '" + mob + "'. Available: " + String.join(", ", MountRegistry.shortNames()));
        }
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, botName);
        if (bot == null) return fail(src, "'" + botName + "' is not an online VexBot bot.");
        if (!bot.isAlive()) return fail(src, bot.getNameForScoreboard() + " is dead.");
        String name = bot.getNameForScoreboard();
        var existing = mgr().ofBot(name);
        if (existing.isPresent()) return fail(src, name + " is already on mount " + existing.get().id() + ".");
        if (bot.hasVehicle()) return fail(src, name + " is already riding something else.");

        ServerWorld world = Compat.worldOf(bot);
        Entity entity = MountSpawner.spawn(world, cap, new Vec3d(bot.getX(), bot.getY(), bot.getZ()), bot.getYaw());
        if (entity == null) return fail(src, "Minecraft could not spawn a " + cap.shortName() + " there.");

        ManagedMount m = mgr().register(entity, cap);
        PassengerManager.Result r = mgr().passengers().add(server, m, name);
        if (!r.ok()) {
            entity.discard();
            mgr().remove(m);
            return fail(src, "Spawned a " + cap.shortName() + " but could not seat " + name + ": " + r.message() + " The mount was removed again.");
        }
        return reply(src, new PassengerManager.Result(true,
                "Spawned " + cap.shortName() + " as mount " + m.id() + " and seated " + name + " (capacity " + m.capacity() + ")."));
    }

    private static int dismount(ServerCommandSource src, String botName) {
        MinecraftServer server = src.getServer();
        var managed = mgr().ofBot(botName);
        if (managed.isPresent()) {
            return reply(src, mgr().passengers().remove(server, managed.get(), botName));
        }
        if (needVexBot(src)) return 0;
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, botName);
        if (bot == null) return fail(src, "'" + botName + "' is not an online VexBot bot.");
        if (!bot.hasVehicle()) return fail(src, bot.getNameForScoreboard() + " is not riding anything.");
        bot.stopRiding();
        info(src, bot.getNameForScoreboard() + " dismounted (the vehicle was not managed by VexMount).");
        return 1;
    }

    private static int despawn(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        MinecraftServer server = src.getServer();
        Entity entity = mgr().resolveEntity(server, m);
        if (entity == null) {
            return fail(src, "Mount " + m.id() + " is not loaded, so it cannot be removed right now.");
        }
        int n = m.passengers().size();
        mgr().passengers().clear(server, m);
        entity.discard();
        mgr().remove(m);
        info(src, "Mount " + id + " removed" + (n > 0 ? " (" + n + " passenger(s) dismounted)." : "."));
        return 1;
    }

    // ================================================================ capacity

    private static int setCapacity(ServerCommandSource src, String id, int n, boolean ghastOnly) {
        ManagedMount m = ghastOnly ? ghastOrError(src, id) : mountOrError(src, id);
        if (m == null) return 0;
        return reply(src, mgr().passengers().setCapacity(m, n));
    }

    private static int capacityStatus(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        MountCapability cap = mgr().capabilityOf(m);
        info(src, "Mount " + m.id() + " (" + m.typeId().getPath() + "): " + m.passengers().size() + "/" + m.capacity() + " seats used"
                + (cap == null ? "" : ", native capacity " + cap.nativeCapacity()));
        return 1;
    }

    private static int ghastDefaultCapacity(ServerCommandSource src, int n) {
        mgr().setHappyGhastDefaultCapacity(n);
        info(src, "New Happy Ghasts will start with capacity " + n + ". Existing ones are unchanged; use happy_ghast capacity <mount-id> <1-4>.");
        return 1;
    }

    private static int ghastCapacityStatus(ServerCommandSource src) {
        header(src, "Happy Ghast capacity (default for new mounts: " + mgr().happyGhastDefaultCapacity() + ")");
        int count = 0;
        for (ManagedMount m : mgr().all()) {
            if (!m.isHappyGhast()) continue;
            count++;
            info(src, m.id() + ": " + m.passengers().size() + "/" + m.capacity());
        }
        if (count == 0) info(src, "No managed Happy Ghasts.");
        return 1;
    }

    // ================================================================ passengers

    private static int passengerList(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        if (m.passengers().isEmpty()) {
            info(src, "Mount " + m.id() + " has no passengers (0/" + m.capacity() + ").");
            return 1;
        }
        header(src, "Mount " + m.id() + " passengers (" + m.passengers().size() + "/" + m.capacity() + ")");
        for (int i = 0; i < m.passengers().size(); i++) {
            info(src, "Seat " + (i + 1) + (i == 0 ? " (pilot)" : "") + ": " + m.passengers().get(i));
        }
        return 1;
    }

    private static int passengerAdd(ServerCommandSource src, String id, String bot) {
        if (needVexBot(src)) return 0;
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().add(src.getServer(), m, bot));
    }

    private static int passengerRemove(ServerCommandSource src, String id, String bot) {
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().remove(src.getServer(), m, bot));
    }

    private static int passengerClear(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().clear(src.getServer(), m));
    }

    private static int passengerSeat(ServerCommandSource src, String id, String bot, int seat) {
        if (needVexBot(src)) return 0;
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().setSeat(src.getServer(), m, bot, seat));
    }

    // ================================================================ happy ghast pilot

    private static int pilotAuto(ServerCommandSource src) {
        MinecraftServer server = src.getServer();
        int checked = 0;
        List<ManagedMount> ghasts = new ArrayList<>();
        for (ManagedMount m : mgr().all()) if (m.isHappyGhast()) ghasts.add(m);
        if (ghasts.isEmpty()) return fail(src, "No managed Happy Ghasts.");
        header(src, "Pilot check (succession is automatic; this forces a re-check now)");
        for (ManagedMount m : ghasts) {
            if (mgr().recheckNow(server, m)) {
                info(src, m.id() + ": mount no longer exists, record removed.");
                continue;
            }
            checked++;
            if (!m.loaded()) info(src, m.id() + ": not loaded, skipped.");
            else info(src, m.id() + ": pilot " + (m.pilot() == null ? "none (nobody aboard)" : m.pilot()) + ", state " + m.vehicleState());
        }
        return checked;
    }

    private static int pilotStatus(ServerCommandSource src, String id) {
        ManagedMount m = ghastOrError(src, id);
        if (m == null) return 0;
        info(src, "Mount " + m.id() + ": pilot " + (m.pilot() == null ? "none" : m.pilot()) + ", state " + m.vehicleState()
                + ", passengers " + m.passengers().size() + "/" + m.capacity());
        return 1;
    }

    private static int pilotSet(ServerCommandSource src, String id, String bot) {
        ManagedMount m = ghastOrError(src, id);
        if (m == null) return 0;
        boolean aboard = false;
        for (String p : m.passengers()) if (p.equalsIgnoreCase(bot)) aboard = true;
        if (!aboard) return fail(src, bot + " is not aboard mount " + m.id() + ". Use happy_ghast pilot replace to bring a bot aboard first.");
        return reply(src, mgr().passengers().promote(src.getServer(), m, bot));
    }

    private static int pilotReplace(ServerCommandSource src, String id, String bot) {
        if (needVexBot(src)) return 0;
        ManagedMount m = ghastOrError(src, id);
        if (m == null) return 0;
        MinecraftServer server = src.getServer();
        boolean aboard = false;
        for (String p : m.passengers()) if (p.equalsIgnoreCase(bot)) aboard = true;
        if (!aboard) {
            PassengerManager.Result added = mgr().passengers().add(server, m, bot);
            if (!added.ok()) return fail(src, added.message());
        }
        return reply(src, mgr().passengers().promote(server, m, bot));
    }
}
