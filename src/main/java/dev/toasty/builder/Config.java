package dev.toasty.builder;

import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Einstellungen in config/toastybuilder.properties. */
public final class Config {
    private Config() {}

    public static int speed = 1;        // Bloecke pro Platzier-Tick (1–8)
    public static int delay = 1;        // Pause in Ticks nach einer Platzierung (0–20)
    public static boolean silent = true; // Kamera dreht sich beim Platzieren nicht mit
    public static boolean hud = true;
    public static boolean walk = true;  // automatisch laufen/springen/hochbauen
    public static String lastFile = "";
    public static int ox, oy, oz;
    public static int rot;              // 0, 90, 180, 270

    private static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("toastybuilder.properties"); }

    public static void load() {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file())) { p.load(r); } catch (Exception ignored) { return; }
        speed = clamp(parse(p.getProperty("speed"), 1), 1, 8);
        delay = clamp(parse(p.getProperty("delay"), 1), 0, 20);
        silent = !"false".equals(p.getProperty("silent"));
        hud = !"false".equals(p.getProperty("hud"));
        walk = !"false".equals(p.getProperty("walk"));
        lastFile = p.getProperty("lastFile", "");
        ox = parse(p.getProperty("ox"), 0); oy = parse(p.getProperty("oy"), 0); oz = parse(p.getProperty("oz"), 0);
        rot = parse(p.getProperty("rot"), 0);
    }

    public static void save() {
        Properties p = new Properties();
        p.setProperty("speed", "" + speed); p.setProperty("delay", "" + delay);
        p.setProperty("silent", "" + silent); p.setProperty("hud", "" + hud); p.setProperty("walk", "" + walk);
        p.setProperty("lastFile", lastFile);
        p.setProperty("ox", "" + ox); p.setProperty("oy", "" + oy); p.setProperty("oz", "" + oz);
        p.setProperty("rot", "" + rot);
        try { Files.createDirectories(file().getParent()); } catch (Exception ignored) {}
        try (Writer w = Files.newBufferedWriter(file())) { p.store(w, "Toasty Builder"); } catch (Exception ignored) {}
    }

    private static int parse(String s, int def) { try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; } }
    static int clamp(int v, int a, int b) { return Math.max(a, Math.min(b, v)); }
}
