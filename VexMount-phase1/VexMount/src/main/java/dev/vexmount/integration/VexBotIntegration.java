package dev.vexmount.integration;

import dev.vexmount.VexMountInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reflection adapter over {@code vexbot.api.VexBotApi}.
 *
 * Why reflection: VexBot is not a compile dependency, and the adapter can verify at startup that
 * every method it needs really exists with the expected shape. The method list below was taken from
 * the javap member signatures of vexbot-3.2.5+mc1.21.11.jar (reference/CLASS_MEMBER_SIGNATURES.txt);
 * nothing here is guessed. If VexBot is absent or its API drifted, the status says so and every
 * lookup returns "nothing" instead of throwing.
 */
public final class VexBotIntegration {
    public enum Status { NOT_PROBED, AVAILABLE, MISSING, INCOMPATIBLE }

    public static final String TESTED_VERSION_PREFIX = "3.2.5";
    private static final String API_CLASS = "vexbot.api.VexBotApi";

    private static Status status = Status.NOT_PROBED;
    private static String detail = "not probed yet";
    private static String version = "unknown";
    private static boolean versionUntested;

    private static Method mResolveBot;
    private static Method mListBots;
    private static Method mIsBot;
    private static final Set<String> optionalPresent = new TreeSet<>();
    private static final Set<String> warned = new HashSet<>();

    private VexBotIntegration() {}

    public static void probe() {
        mResolveBot = null;
        mListBots = null;
        mIsBot = null;
        optionalPresent.clear();
        versionUntested = false;

        Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer("vexbot");
        if (mod.isEmpty()) {
            set(Status.MISSING, "VexBot is not installed. VexMount needs VexBot " + TESTED_VERSION_PREFIX
                    + " and cannot manage bots without it.");
            VexMountInitializer.LOG.error("[VexMount] {}", detail);
            return;
        }
        version = mod.get().getMetadata().getVersion().getFriendlyString();
        versionUntested = !version.startsWith(TESTED_VERSION_PREFIX);

        Class<?> api;
        try {
            api = Class.forName(API_CLASS);
        } catch (ClassNotFoundException | LinkageError e) {
            set(Status.INCOMPATIBLE, "VexBot " + version + " is installed but " + API_CLASS + " could not be loaded: " + e);
            VexMountInitializer.LOG.error("[VexMount] {}", detail);
            return;
        }

        mResolveBot = find(api, "resolveBot", 2, ServerPlayerEntity.class);
        mListBots = find(api, "listBots", 0, List.class);
        mIsBot = find(api, "isBot", 2, boolean.class);
        if (find(api, "spawnBot", 5, boolean.class) != null) optionalPresent.add("spawnBot");
        if (find(api, "despawnBot", 2, boolean.class) != null) optionalPresent.add("despawnBot");
        if (find(api, "applyKitId", 3, boolean.class) != null) optionalPresent.add("applyKitId");

        List<String> missing = new ArrayList<>();
        if (mResolveBot == null) missing.add("resolveBot(MinecraftServer,String)");
        if (mListBots == null) missing.add("listBots()");
        if (mIsBot == null) missing.add("isBot(MinecraftServer,String)");
        if (!missing.isEmpty()) {
            set(Status.INCOMPATIBLE, "VexBot " + version + " is installed but its API lacks: " + String.join(", ", missing));
            VexMountInitializer.LOG.error("[VexMount] {}", detail);
            return;
        }

        set(Status.AVAILABLE, versionUntested
                ? "VexBot " + version + " detected. VexMount was written against " + TESTED_VERSION_PREFIX + "; other versions are untested."
                : "VexBot " + version + " detected.");
        if (versionUntested) VexMountInitializer.LOG.warn("[VexMount] {}", detail);
        else VexMountInitializer.LOG.info("[VexMount] {}", detail);
    }

    private static void set(Status s, String d) {
        status = s;
        detail = d;
    }

    private static Method find(Class<?> api, String name, int params, Class<?> returnType) {
        for (Method m : api.getMethods()) {
            if (m.getName().equals(name)
                    && m.getParameterCount() == params
                    && Modifier.isStatic(m.getModifiers())
                    && returnType.isAssignableFrom(m.getReturnType())) {
                return m;
            }
        }
        return null;
    }

    public static boolean available() { return status == Status.AVAILABLE; }
    public static Status status() { return status; }
    public static String detail() { return detail; }
    public static String version() { return version; }
    public static Set<String> optionalMethods() { return optionalPresent; }

    /** The live bot player, or null when VexBot is unavailable or no such bot is online. */
    public static ServerPlayerEntity resolveBot(MinecraftServer server, String name) {
        if (!available() || name == null) return null;
        Object r = call(mResolveBot, server, name);
        return r instanceof ServerPlayerEntity p ? p : null;
    }

    public static List<String> listBots() {
        if (!available()) return List.of();
        Object r = call(mListBots);
        if (!(r instanceof List<?> raw)) return List.of();
        List<String> out = new ArrayList<>(raw.size());
        for (Object o : raw) if (o != null) out.add(o.toString());
        return out;
    }

    public static boolean isBot(MinecraftServer server, String name) {
        if (!available() || name == null) return false;
        return Boolean.TRUE.equals(call(mIsBot, server, name));
    }

    private static Object call(Method m, Object... args) {
        try {
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            warnOnce(m.getName(), e.getCause());
        } catch (ReflectiveOperationException | RuntimeException e) {
            warnOnce(m.getName(), e);
        }
        return null;
    }

    private static void warnOnce(String method, Throwable t) {
        if (warned.add(method)) {
            VexMountInitializer.LOG.warn("[VexMount] VexBotApi.{} threw {}; further failures of this call are not logged.", method, t);
        }
    }
}
