package dev.toasty.builder;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Item;
import net.minecraft.text.Text;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public final class ToastyBuilder implements ClientModInitializer {
    public static final String ID = "toastybuilder";
    public static final Printer PRINTER = new Printer();
    public static final Mover MOVER = new Mover(PRINTER);
    private static KeyBinding toggleKey, originKey;
    private static boolean triedAutoLoad;

    @Override
    public void onInitializeClient() {
        Config.load();

        KeyBinding.Category cat = KeyBinding.Category.create(Identifier.of(ID, "main"));
        toggleKey = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("key.toastybuilder.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_P, cat));
        originKey = KeyBindingHelper.registerKeyBinding(
            new KeyBinding("key.toastybuilder.origin", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, cat));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player == null) { triedAutoLoad = false; PRINTER.active = false; return; }
            if (!triedAutoLoad) {
                triedAutoLoad = true;
                autoLoad(mc);
                if (PRINTER.schem == null) msg(mc, "Toasty Builder ist aktiv. /autobuild list zeigt deine Schematics (Ordner .minecraft/schematics).", Formatting.GRAY);
            }
            while (toggleKey.wasPressed()) toggle(mc);
            while (originKey.wasPressed()) {
                if (PRINTER.schem == null) msg(mc, "Kein Schematic geladen.", Formatting.RED);
                else { setOrigin(mc.player.getBlockPos()); msg(mc, "Ursprung: " + fmt(PRINTER.origin), Formatting.GRAY); }
            }
            PRINTER.tick(mc);
            MOVER.tick(mc);
        });

        HudElementRegistry.attachElementAfter(VanillaHudElements.MISC_OVERLAYS,
            Identifier.of(ID, "hud"), (ctx, tick) -> renderHud(ctx));

        ClientCommandRegistrationCallback.EVENT.register((d, reg) -> {
            for (String root : new String[]{"autobuild", "ab"}) {
                d.register(ClientCommandManager.literal(root)
                    .executes(ToastyBuilder::info)
                    .then(ClientCommandManager.literal("list").executes(ToastyBuilder::list))
                    .then(ClientCommandManager.literal("load")
                        .then(ClientCommandManager.argument("datei", StringArgumentType.greedyString())
                            .suggests(FILES).executes(ToastyBuilder::load)))
                    .then(ClientCommandManager.literal("unload").executes(c -> {
                        PRINTER.unload(); Config.lastFile = ""; Config.save();
                        return ok(c, "Schematic entladen.");
                    }))
                    .then(ClientCommandManager.literal("start").executes(c -> setActive(c, true)))
                    .then(ClientCommandManager.literal("stop").executes(c -> setActive(c, false)))
                    .then(ClientCommandManager.literal("origin")
                        .executes(c -> { if (needSchem(c)) return 0; setOrigin(c.getSource().getPlayer().getBlockPos()); return ok(c, "Ursprung: " + fmt(PRINTER.origin)); })
                        .then(ClientCommandManager.argument("x", IntegerArgumentType.integer())
                            .then(ClientCommandManager.argument("y", IntegerArgumentType.integer())
                                .then(ClientCommandManager.argument("z", IntegerArgumentType.integer()).executes(c -> {
                                    if (needSchem(c)) return 0;
                                    setOrigin(new BlockPos(IntegerArgumentType.getInteger(c, "x"),
                                        IntegerArgumentType.getInteger(c, "y"), IntegerArgumentType.getInteger(c, "z")));
                                    return ok(c, "Ursprung: " + fmt(PRINTER.origin));
                                })))))
                    .then(ClientCommandManager.literal("move")
                        .then(ClientCommandManager.argument("dx", IntegerArgumentType.integer())
                            .then(ClientCommandManager.argument("dy", IntegerArgumentType.integer())
                                .then(ClientCommandManager.argument("dz", IntegerArgumentType.integer()).executes(c -> {
                                    if (needSchem(c)) return 0;
                                    setOrigin(PRINTER.origin.add(IntegerArgumentType.getInteger(c, "dx"),
                                        IntegerArgumentType.getInteger(c, "dy"), IntegerArgumentType.getInteger(c, "dz")));
                                    return ok(c, "Ursprung: " + fmt(PRINTER.origin));
                                })))))
                    .then(ClientCommandManager.literal("rotate")
                        .then(ClientCommandManager.argument("grad", IntegerArgumentType.integer(0, 270))
                            .suggests((c, b) -> { for (String s : new String[]{"0", "90", "180", "270"}) b.suggest(s); return b.buildFuture(); })
                            .executes(c -> {
                                if (needSchem(c)) return 0;
                                int g = IntegerArgumentType.getInteger(c, "grad");
                                if (g % 90 != 0) return err(c, "Nur 0, 90, 180 oder 270.");
                                Config.rot = g; Config.save();
                                PRINTER.rotation = rot(g); PRINTER.rebuild();
                                return ok(c, "Drehung: " + g + "° (im Uhrzeigersinn)");
                            })))
                    .then(ClientCommandManager.literal("speed")
                        .then(ClientCommandManager.argument("bloecke", IntegerArgumentType.integer(1, 8)).executes(c -> {
                            Config.speed = IntegerArgumentType.getInteger(c, "bloecke"); Config.save();
                            return ok(c, "Bloecke pro Tick: " + Config.speed);
                        })))
                    .then(ClientCommandManager.literal("delay")
                        .then(ClientCommandManager.argument("ticks", IntegerArgumentType.integer(0, 20)).executes(c -> {
                            Config.delay = IntegerArgumentType.getInteger(c, "ticks"); Config.save();
                            return ok(c, "Pause nach Platzieren: " + Config.delay + " Ticks");
                        })))
                    .then(ClientCommandManager.literal("silent")
                        .then(ClientCommandManager.argument("an", BoolArgumentType.bool()).executes(c -> {
                            Config.silent = BoolArgumentType.getBool(c, "an"); Config.save();
                            return ok(c, "Kamera bleibt ruhig: " + (Config.silent ? "an" : "aus"));
                        })))
                    .then(ClientCommandManager.literal("walk")
                        .then(ClientCommandManager.argument("an", BoolArgumentType.bool()).executes(c -> {
                            Config.walk = BoolArgumentType.getBool(c, "an"); Config.save();
                            if (!Config.walk) MOVER.reset(MinecraftClient.getInstance());
                            return ok(c, "Automatisch laufen: " + (Config.walk ? "an" : "aus"));
                        })))
                    .then(ClientCommandManager.literal("hud")
                        .then(ClientCommandManager.argument("an", BoolArgumentType.bool()).executes(c -> {
                            Config.hud = BoolArgumentType.getBool(c, "an"); Config.save();
                            return ok(c, "HUD: " + (Config.hud ? "an" : "aus"));
                        })))
                    .then(ClientCommandManager.literal("missing").executes(ToastyBuilder::missing)));
            }
        });
    }

    // ---------------------------------------------------------------- Befehle

    private static Path dir() { return MinecraftClient.getInstance().runDirectory.toPath().resolve("schematics"); }

    private static List<String> files() {
        List<String> out = new ArrayList<>();
        Path d = dir();
        if (!Files.isDirectory(d)) return out;
        try (Stream<Path> s = Files.walk(d, 6)) {
            s.filter(p -> p.toString().endsWith(".litematic"))
             .forEach(p -> out.add(d.relativize(p).toString().replace('\\', '/')));
        } catch (Exception ignored) {}
        out.sort(String::compareToIgnoreCase);
        return out;
    }

    private static final SuggestionProvider<FabricClientCommandSource> FILES = (c, b) -> {
        String rem = b.getRemaining().toLowerCase();
        for (String f : files()) if (f.toLowerCase().contains(rem)) b.suggest(f);
        return b.buildFuture();
    };

    private static int info(CommandContext<FabricClientCommandSource> c) {
        if (PRINTER.schem == null) {
            return ok(c, "Kein Schematic geladen. /autobuild list, dann /autobuild load <datei>");
        }
        Schematic s = PRINTER.schem;
        ok(c, s.name + " – " + s.count + " Bloecke, Ursprung " + fmt(PRINTER.origin) + ", Drehung " + Config.rot + "°");
        return ok(c, "Fertig: " + PRINTER.done + "/" + s.count + (PRINTER.wrong > 0 ? ", falsch: " + PRINTER.wrong : "")
            + " | " + (PRINTER.active ? "läuft" : "pausiert") + " | Speed " + Config.speed + ", Delay " + Config.delay);
    }

    private static int list(CommandContext<FabricClientCommandSource> c) {
        List<String> f = files();
        if (f.isEmpty()) return err(c, "Keine .litematic in " + dir());
        ok(c, f.size() + " Schematics:");
        for (String s : f) c.getSource().sendFeedback(Text.literal(" • ").formatted(Formatting.DARK_GRAY)
            .append(Text.literal(s).styled(st -> st.withColor(Formatting.LIGHT_PURPLE).withUnderline(true)
                .withClickEvent(new net.minecraft.text.ClickEvent.RunCommand("/autobuild load " + s))
                .withHoverEvent(new net.minecraft.text.HoverEvent.ShowText(Text.literal("Klicken: laden (Ursprung = deine Position)"))))));
        return ok(c, "Auf einen Namen klicken zum Laden, dann P oder /autobuild start.");
    }

    private static int load(CommandContext<FabricClientCommandSource> c) {
        String name = StringArgumentType.getString(c, "datei").trim();
        Path p = resolve(name);
        if (p == null) return err(c, "Nicht gefunden: " + name);
        try {
            Schematic s = Schematic.load(p);
            BlockPos o = c.getSource().getPlayer().getBlockPos();
            Config.lastFile = dir().relativize(p).toString().replace('\\', '/');
            Config.ox = o.getX(); Config.oy = o.getY(); Config.oz = o.getZ(); Config.rot = 0; Config.save();
            PRINTER.set(s, o, BlockRotation.NONE);
            PRINTER.active = false;
            ok(c, "Geladen: " + s.name + " (" + s.count + " Bloecke, " + (s.maxX - s.minX + 1) + "×"
                + (s.maxY - s.minY + 1) + "×" + (s.maxZ - s.minZ + 1) + ")");
            ok(c, "Ursprung = deine Position " + fmt(o) + ". Mit /autobuild origin x y z anpassen.");
            c.getSource().sendFeedback(prefix().copy().append(Text.literal("[Jetzt bauen]").styled(st -> st.withColor(Formatting.GREEN).withBold(true)
                .withClickEvent(new net.minecraft.text.ClickEvent.RunCommand("/autobuild start"))))
                .append(Text.literal("  oder Taste P").formatted(Formatting.GRAY)));
            return 1;
        } catch (Exception e) {
            return err(c, "Laden fehlgeschlagen: " + e.getMessage());
        }
    }

    private static Path resolve(String name) {
        Path d = dir();
        for (String cand : new String[]{name, name + ".litematic"}) {
            Path p = d.resolve(cand).normalize();
            if (p.startsWith(d) && Files.isRegularFile(p)) return p;
        }
        for (String f : files()) {
            String base = f.substring(f.lastIndexOf('/') + 1).replaceFirst("\\.litematic$", "");
            if (base.equalsIgnoreCase(name)) return d.resolve(f);
        }
        return null;
    }

    private static int missing(CommandContext<FabricClientCommandSource> c) {
        if (needSchem(c)) return 0;
        var inv = c.getSource().getPlayer().getInventory();
        List<Map.Entry<Item, Integer>> rows = new ArrayList<>(PRINTER.need.entrySet());
        rows.sort((a, b) -> b.getValue() - a.getValue());
        int shown = 0;
        ok(c, "Noch benötigt (Inventar abgezogen):");
        for (Map.Entry<Item, Integer> e : rows) {
            int miss = e.getValue() - Printer.countItem(inv, e.getKey());
            if (miss <= 0) continue;
            c.getSource().sendFeedback(Text.literal(" • ").formatted(Formatting.DARK_GRAY)
                .append(e.getKey().getName().copy().formatted(Formatting.WHITE))
                .append(Text.literal(" ×" + miss + stacks(miss)).formatted(Formatting.LIGHT_PURPLE)));
            shown++;
        }
        if (shown == 0) ok(c, "Alles da.");
        return 1;
    }

    private static String stacks(int n) { return n >= 64 ? " (" + (n / 64) + " St." + (n % 64 > 0 ? " + " + (n % 64) : "") + ")" : ""; }

    private static int setActive(CommandContext<FabricClientCommandSource> c, boolean on) {
        if (needSchem(c)) return 0;
        PRINTER.active = on;
        if (!on) MOVER.reset(MinecraftClient.getInstance());
        return ok(c, on ? "Auto-Bau gestartet." : "Auto-Bau pausiert.");
    }

    private static void toggle(MinecraftClient mc) {
        if (PRINTER.schem == null) { msg(mc, "Kein Schematic geladen. /autobuild load <datei>", Formatting.RED); return; }
        PRINTER.active = !PRINTER.active;
        if (!PRINTER.active) MOVER.reset(mc);
        msg(mc, PRINTER.active ? "Auto-Bau gestartet." : "Auto-Bau pausiert.", PRINTER.active ? Formatting.GREEN : Formatting.GRAY);
    }

    private static void autoLoad(MinecraftClient mc) {
        if (PRINTER.schem != null || Config.lastFile.isEmpty()) return;
        Path p = dir().resolve(Config.lastFile).normalize();
        if (!p.startsWith(dir()) || !Files.isRegularFile(p)) return;
        try {
            PRINTER.set(Schematic.load(p), new BlockPos(Config.ox, Config.oy, Config.oz), rot(Config.rot));
            msg(mc, "Wieder geladen: " + PRINTER.schem.name + " @ " + fmt(PRINTER.origin) + " (pausiert, P zum Starten)", Formatting.GRAY);
        } catch (Exception ignored) {}
    }

    private static void setOrigin(BlockPos o) {
        PRINTER.origin = o;
        Config.ox = o.getX(); Config.oy = o.getY(); Config.oz = o.getZ(); Config.save();
        PRINTER.rebuild();
    }

    static BlockRotation rot(int g) {
        return switch (((g % 360) + 360) % 360) {
            case 90 -> BlockRotation.CLOCKWISE_90;
            case 180 -> BlockRotation.CLOCKWISE_180;
            case 270 -> BlockRotation.COUNTERCLOCKWISE_90;
            default -> BlockRotation.NONE;
        };
    }

    private static boolean needSchem(CommandContext<FabricClientCommandSource> c) {
        if (PRINTER.schem != null) return false;
        err(c, "Kein Schematic geladen.");
        return true;
    }

    private static String fmt(BlockPos p) { return p.getX() + " " + p.getY() + " " + p.getZ(); }

    private static Text prefix() { return Text.literal("[Builder] ").formatted(Formatting.LIGHT_PURPLE); }

    private static int ok(CommandContext<FabricClientCommandSource> c, String s) {
        c.getSource().sendFeedback(prefix().copy().append(Text.literal(s).formatted(Formatting.WHITE)));
        return 1;
    }

    private static int err(CommandContext<FabricClientCommandSource> c, String s) {
        c.getSource().sendFeedback(prefix().copy().append(Text.literal(s).formatted(Formatting.RED)));
        return 0;
    }

    private static void msg(MinecraftClient mc, String s, Formatting f) {
        if (mc.player != null) mc.player.sendMessage(prefix().copy().append(Text.literal(s).formatted(f)), false);
    }

    // ---------------------------------------------------------------- HUD

    private static void renderHud(DrawContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!Config.hud || PRINTER.schem == null || mc.player == null || mc.options.hudHidden) return;
        TextRenderer tr = mc.textRenderer;
        Schematic s = PRINTER.schem;
        int pct = s.count == 0 ? 100 : (int) (PRINTER.done * 100L / s.count);

        List<String> lines = new ArrayList<>();
        lines.add(s.name);
        lines.add(PRINTER.done + "/" + s.count + "  (" + pct + "%)" + (PRINTER.wrong > 0 ? "  falsch: " + PRINTER.wrong : ""));
        if (PRINTER.active && !PRINTER.reason.isEmpty()) lines.add("Status: " + PRINTER.reason);
        if (Config.walk && PRINTER.active && !MOVER.status.isEmpty()) lines.add("Bewegung: " + MOVER.status);
        if (PRINTER.active) lines.add("Gesetzt: " + PRINTER.placedTotal);
        if (!PRINTER.missingNear.isEmpty()) {
            StringBuilder sb = new StringBuilder("Fehlt: ");
            int n = 0;
            for (Item it : PRINTER.missingNear) {
                if (n++ == 3) { sb.append(" …"); break; }
                if (n > 1) sb.append(", ");
                sb.append(it.getName().getString());
            }
            lines.add(sb.toString());
        }

        int x = 6, y = 6, pad = 5;
        String title = "Toasty Builder  " + (PRINTER.active ? "● AN" : "○ AUS");
        int w = tr.getWidth(title);
        for (String l : lines) w = Math.max(w, tr.getWidth(l));
        w += pad * 2;
        int h = pad * 2 + 10 * (lines.size() + 1) + 4;

        ctx.fill(x, y, x + w, y + h, 0x90180A28);
        ctx.fill(x, y, x + 2, y + h, PRINTER.active ? 0xFFD05CFF : 0xFF6B5A80);
        ctx.drawTextWithShadow(tr, title, x + pad, y + pad, PRINTER.active ? 0xFFE6A8FF : 0xFFB8A8CC);
        int ly = y + pad + 11;
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            int col = l.startsWith("Fehlt") || l.startsWith("Status") ? 0xFFFF7A9C : (i == 0 ? 0xFFFFFFFF : 0xFFCFC4E0);
            ctx.drawTextWithShadow(tr, lines.get(i), x + pad, ly, col);
            ly += 10;
        }
        // Fortschrittsbalken
        int bx = x + pad, bw = w - pad * 2, by = y + h - pad - 2;
        ctx.fill(bx, by, bx + bw, by + 2, 0x60FFFFFF);
        ctx.fill(bx, by, bx + (int) (bw * pct / 100.0), by + 2, 0xFFD05CFF);
    }
}
