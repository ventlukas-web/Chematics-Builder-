package dev.toasty.builder;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.state.property.Property;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.*;

/** Platziert Schematic-Bloecke in Reichweite automatisch aus dem Inventar. */
public final class Printer {
    /** Eigenschaften, die beim Platzieren ueber Blickrichtung/Klickseite entstehen und stimmen muessen. */
    private static final Set<String> ORIENT = Set.of(
        "facing", "axis", "half", "type", "hinge", "rotation", "face", "orientation", "attachment", "hanging");
    private static final int RETRY_TICKS = 10;
    private static final int SCAN_PER_TICK = 20000;

    public Schematic schem;
    public BlockPos origin = BlockPos.ORIGIN;
    public BlockRotation rotation = BlockRotation.NONE;
    public boolean active;

    private BlockState[] rotPalette = new BlockState[0];
    private final Long2ObjectOpenHashMap<IntArrayList> buckets = new Long2ObjectOpenHashMap<>();
    private final Long2LongOpenHashMap lastTry = new Long2LongOpenHashMap();
    private final Long2IntOpenHashMap posIndex = new Long2IntOpenHashMap();
    private long tick;
    public long lastPlaceTick = Long.MIN_VALUE / 2;
    public long ticks() { return tick; }
    private int cooldown;

    // Fortschritt (rundenweise ueber das ganze Schematic)
    private int scanCursor, scanDone, scanWrong;
    private Map<Item, Integer> scanNeed = new HashMap<>();
    public int done, wrong;
    public Map<Item, Integer> need = new HashMap<>();
    public final Set<Item> missingNear = new LinkedHashSet<>();
    /** Warum gerade nichts gesetzt wird (fürs HUD). */
    public String reason = "";
    public int placedTotal;
    private int noSupport, notReplaceable, inReach;

    // ---------------------------------------------------------------- Setup

    public void set(Schematic s, BlockPos origin, BlockRotation rot) {
        this.schem = s; this.origin = origin; this.rotation = rot;
        rebuild();
    }

    public void unload() { schem = null; active = false; reason = ""; placedTotal = 0; buckets.clear(); done = wrong = 0; need = new HashMap<>(); }

    public void rebuild() {
        buckets.clear(); lastTry.clear(); posIndex.clear(); posIndex.defaultReturnValue(-1);
        scanCursor = scanDone = scanWrong = 0; scanNeed = new HashMap<>();
        done = wrong = 0; need = new HashMap<>();
        if (schem == null) return;
        rotPalette = new BlockState[schem.palette.length];
        for (int i = 0; i < rotPalette.length; i++) rotPalette[i] = schem.palette[i].rotate(rotation);
        for (int i = 0; i < schem.count; i++) {
            BlockPos p = worldPos(i);
            long key = ChunkPos.toLong(p.getX() >> 4, p.getZ() >> 4);
            buckets.computeIfAbsent(key, k -> new IntArrayList()).add(i);
            posIndex.put(p.asLong(), i);
        }
    }

    public BlockPos worldPos(int i) {
        int x = schem.xs[i], y = schem.ys[i], z = schem.zs[i];
        int rx, rz;
        switch (rotation) {
            case CLOCKWISE_90 -> { rx = -z; rz = x; }
            case CLOCKWISE_180 -> { rx = -x; rz = -z; }
            case COUNTERCLOCKWISE_90 -> { rx = z; rz = -x; }
            default -> { rx = x; rz = z; }
        }
        return new BlockPos(origin.getX() + rx, origin.getY() + y, origin.getZ() + rz);
    }

    public BlockState target(int i) { return rotPalette[schem.st[i]]; }

    // ---------------------------------------------------------------- Tick

    public void tick(MinecraftClient mc) {
        tick++;
        if (schem == null || mc.player == null || mc.world == null || mc.interactionManager == null) return;
        scanProgress(mc.world);
        if (!active) return;
        if (mc.currentScreen != null) return;
        if (cooldown > 0) { cooldown--; return; }

        ClientPlayerEntity p = mc.player;
        Vec3d eye = p.getEyePos();
        double reach = p.getBlockInteractionRange();
        int pcx = p.getBlockX() >> 4, pcz = p.getBlockZ() >> 4;

        List<int[]> cand = new ArrayList<>(); // {index, y, distSq*100}
        for (int cx = pcx - 1; cx <= pcx + 1; cx++) {
            for (int cz = pcz - 1; cz <= pcz + 1; cz++) {
                IntArrayList b = buckets.get(ChunkPos.toLong(cx, cz));
                if (b == null) continue;
                for (int k = 0; k < b.size(); k++) {
                    int i = b.getInt(k);
                    BlockPos wp = worldPos(i);
                    double d = Vec3d.ofCenter(wp).squaredDistanceTo(eye);
                    if (d > (reach + 0.5) * (reach + 0.5)) continue;
                    cand.add(new int[]{i, wp.getY(), (int) (d * 100)});
                }
            }
        }
        // Von unten nach oben, dann naechste zuerst – so gibt es immer Nachbarn zum Anklicken
        cand.sort(Comparator.<int[]>comparingInt(a -> a[1]).thenComparingInt(a -> a[2]));

        missingNear.clear();
        noSupport = notReplaceable = 0; inReach = cand.size();
        int placed = 0;
        for (int[] c : cand) {
            if (placed >= Config.speed) break;
            if (tryPlace(mc, p, c[0], eye, reach)) placed++;
        }
        if (placed > 0) { cooldown = Config.delay; placedTotal += placed; reason = ""; }
        else if (inReach == 0) reason = "kein Schematic-Block in Reichweite (Ursprung " + origin.getX() + " " + origin.getY() + " " + origin.getZ() + ")";
        else if (!missingNear.isEmpty()) reason = "Material fehlt im Inventar";
        else if (noSupport > 0) reason = "kein Nachbarblock zum Anklicken";
        else if (notReplaceable > 0) reason = "andere Blöcke im Weg";
        else reason = "";
    }

    private boolean tryPlace(MinecraftClient mc, ClientPlayerEntity p, int i, Vec3d eye, double reach) {
        ClientWorld w = mc.world;
        BlockPos pos = worldPos(i);
        BlockState target = target(i);
        if (skip(target)) return false;
        BlockState cur = w.getBlockState(pos);
        if (isDone(cur, target)) return false;

        long key = pos.asLong();
        if (tick - lastTry.getOrDefault(key, Long.MIN_VALUE / 2) < RETRY_TICKS) return false;

        Item item = target.getBlock().asItem();
        PlayerInventory inv = p.getInventory();
        int slot = findSlot(inv, item);

        Plan plan;
        if (isDoubleSlab(target) && cur.getBlock() == target.getBlock()) {
            // Zweite Haelfte auf vorhandene Stufe setzen
            Direction side = "top".equals(prop(cur, "type")) ? Direction.DOWN : Direction.UP;
            Vec3d hit = Vec3d.ofCenter(pos); // Mitte = Oberkante unterer bzw. Unterkante oberer Stufe
            if (hit.distanceTo(eye) > reach) return false;
            if (slot < 0) { missingNear.add(item); return false; }
            plan = new Plan(new BlockHitResult(hit, side, pos, false), aimYaw(eye, hit), aimPitch(eye, hit));
        } else {
            if (!cur.isReplaceable()) { notReplaceable++; return false; } // falscher Block steht da – nichts abbauen
            if (slot < 0) { missingNear.add(item); return false; }
            plan = findPlan(p, w, pos, target, inv.getStack(slot), eye, reach);
            if (plan == null) { noSupport++; return false; }
        }

        if (p.getBoundingBox().intersects(new net.minecraft.util.math.Box(pos)) && target.isFullCube(w, pos)) return false; // steht im Weg
        place(mc, p, slot, plan);
        lastTry.put(key, tick);
        lastPlaceTick = tick;
        return true;
    }

    private void place(MinecraftClient mc, ClientPlayerEntity p, int slot, Plan plan) {
        PlayerInventory inv = p.getInventory();
        // Item in die Hand
        if (slot < 9) {
            inv.setSelectedSlot(slot);
        } else {
            mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, slot, inv.getSelectedSlot(), SlotActionType.SWAP, p);
        }
        float oy = p.getYaw(), op = p.getPitch();
        p.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(plan.yaw, plan.pitch, p.isOnGround(), p.horizontalCollision));
        p.setYaw(plan.yaw); p.setPitch(plan.pitch);
        mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, plan.hit);
        p.swingHand(Hand.MAIN_HAND);
        if (Config.silent) { p.setYaw(oy); p.setPitch(op); }
    }

    // ---------------------------------------------------------------- Bewegung (fuer Mover)

    private static final Item[] FILLER = {
        Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.DIRT, Items.NETHERRACK, Items.STONE, Items.DEEPSLATE,
        Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF, Items.BLACKSTONE, Items.END_STONE };

    /** Setzt beim Hochbauen einen Block an pos (unter den Fuessen). Nimmt den Schematic-Block, sonst Fuellblock. */
    public boolean placeBelow(MinecraftClient mc, BlockPos pos) {
        ClientPlayerEntity p = mc.player;
        ClientWorld w = mc.world;
        if (p == null || w == null || mc.interactionManager == null) return false;
        if (!w.getBlockState(pos).isReplaceable()) return false;
        if (w.getBlockState(pos.down()).isReplaceable()) return false;
        PlayerInventory inv = p.getInventory();
        int slot = -1;
        int idx = schem == null ? -1 : posIndex.get(pos.asLong());
        if (idx >= 0) {
            BlockState t = target(idx);
            if (!skip(t) && t.isFullCube(w, pos)) slot = findSlot(inv, t.getBlock().asItem());
        }
        if (slot < 0) for (Item it : FILLER) { slot = findSlot(inv, it); if (slot >= 0) break; }
        if (slot < 0) return false;
        Vec3d hit = new Vec3d(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        place(mc, p, slot, new Plan(new BlockHitResult(hit, Direction.UP, pos.down(), false), p.getYaw(), 90f));
        lastTry.put(pos.asLong(), tick);
        return true;
    }

    public static boolean hasFiller(PlayerInventory inv) {
        for (Item it : FILLER) if (findSlot(inv, it) >= 0) return true;
        return false;
    }

    /** Naechstes Ziel: tiefste Schicht zuerst, dann naechster Block. Nur Bloecke mit Material und Stuetze. -1 = keins. */
    public int findGoal(ClientWorld w, ClientPlayerEntity p, Long2LongOpenHashMap banned, long now) {
        if (schem == null) return -1;
        PlayerInventory inv = p.getInventory();
        int pcx = p.getBlockX() >> 4, pcz = p.getBlockZ() >> 4;
        int best = -1; long bestScore = Long.MAX_VALUE;
        for (int cx = pcx - 8; cx <= pcx + 8; cx++) {
            for (int cz = pcz - 8; cz <= pcz + 8; cz++) {
                IntArrayList b = buckets.get(ChunkPos.toLong(cx, cz));
                if (b == null || !w.getChunkManager().isChunkLoaded(cx, cz)) continue;
                for (int k = 0; k < b.size(); k++) {
                    int i = b.getInt(k);
                    BlockState t = target(i);
                    if (skip(t)) continue;
                    BlockPos wp = worldPos(i);
                    if (banned.get(wp.asLong()) > now) continue;
                    BlockState cur = w.getBlockState(wp);
                    if (isDone(cur, t)) continue;
                    boolean slabFix = isDoubleSlab(t) && cur.getBlock() == t.getBlock();
                    if (!slabFix && !cur.isReplaceable()) continue;
                    if (!slabFix && !hasSupport(w, wp)) continue;
                    if (findSlot(inv, t.getBlock().asItem()) < 0) continue;
                    double dx = wp.getX() + 0.5 - p.getX(), dz = wp.getZ() + 0.5 - p.getZ();
                    long score = (long) wp.getY() * 100_000L + (long) (Math.sqrt(dx * dx + dz * dz) * 10);
                    if (score < bestScore) { bestScore = score; best = i; }
                }
            }
        }
        return best;
    }

    private static boolean hasSupport(ClientWorld w, BlockPos pos) {
        for (Direction d : Direction.values()) {
            BlockState s = w.getBlockState(pos.offset(d));
            if (!s.isReplaceable() && !s.isAir()) return true;
        }
        return false;
    }

    private record Plan(BlockHitResult hit, float yaw, float pitch) {}

    /** Sucht Klickseite + Blickrichtung, bei der Minecraft genau den Ziel-Zustand platzieren wuerde. */
    private Plan findPlan(ClientPlayerEntity p, ClientWorld w, BlockPos pos, BlockState target, ItemStack stack, Vec3d eye, double reach) {
        float oy = p.getYaw(), op = p.getPitch();
        boolean sneaking = p.isSneaking();
        try {
            for (Direction d : Direction.values()) {
                BlockPos n = pos.offset(d);
                BlockState ns = w.getBlockState(n);
                if (ns.isReplaceable() || ns.isAir()) continue;
                if (!sneaking && interactive(ns)) continue;
                Direction side = d.getOpposite();
                Vec3d face = Vec3d.ofCenter(n).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
                double[] yOffs = side.getAxis() == Direction.Axis.Y ? new double[]{0} : new double[]{0.25, -0.25};
                for (double yo : yOffs) {
                    Vec3d hit = face.add(0, yo, 0);
                    if (hit.distanceTo(eye) > reach) continue;
                    BlockHitResult bhr = new BlockHitResult(hit, side, n, false);
                    float ay = aimYaw(eye, hit), ap = aimPitch(eye, hit);
                    float[] yaws = {ay, 0, 90, 180, -90};
                    float[] pitches = {ap, 0, 75, -75};
                    for (float yaw : yaws) {
                        for (float pitch : pitches) {
                            p.setYaw(yaw); p.setPitch(pitch);
                            ItemPlacementContext ctx = new ItemPlacementContext(p, Hand.MAIN_HAND, stack, bhr);
                            if (!ctx.canPlace() || !ctx.getBlockPos().equals(pos)) continue;
                            BlockState sim = target.getBlock().getPlacementState(ctx);
                            if (orientMatches(target, sim, true)) return new Plan(bhr, yaw, pitch);
                        }
                    }
                }
            }
            return null;
        } finally {
            p.setYaw(oy); p.setPitch(op);
        }
    }

    // ---------------------------------------------------------------- Fortschritt

    private void scanProgress(ClientWorld w) {
        int end = Math.min(schem.count, scanCursor + SCAN_PER_TICK);
        for (int i = scanCursor; i < end; i++) {
            BlockState t = target(i);
            if (skip(t)) { scanDone++; continue; }
            BlockPos pos = worldPos(i);
            if (!w.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                scanNeed.merge(t.getBlock().asItem(), 1, Integer::sum);
                continue;
            }
            BlockState cur = w.getBlockState(pos);
            if (isDone(cur, t)) scanDone++;
            else {
                if (!cur.isReplaceable() && cur.getBlock() != t.getBlock()) scanWrong++;
                scanNeed.merge(t.getBlock().asItem(), 1, Integer::sum);
            }
        }
        scanCursor = end;
        if (scanCursor >= schem.count) {
            done = scanDone; wrong = scanWrong; need = scanNeed;
            scanCursor = scanDone = scanWrong = 0; scanNeed = new HashMap<>();
        }
    }

    // ---------------------------------------------------------------- Hilfen

    /** Bloecke, die nicht direkt platzierbar sind (Luft, Fluessigkeit, obere Tuer-/Betthaelfte ...). */
    public static boolean skip(BlockState t) {
        if (t.isAir()) return true;
        Block b = t.getBlock();
        if (b instanceof FluidBlock) return true;
        if (b.asItem() == Items.AIR) return true;
        if ("upper".equals(prop(t, "half"))) return true;
        if ("head".equals(prop(t, "part"))) return true;
        return false;
    }

    public static boolean isDone(BlockState cur, BlockState target) {
        if (cur == target) return true;
        if (cur.getBlock() != target.getBlock()) return false;
        if (isDoubleSlab(target) && !"double".equals(prop(cur, "type"))) return false;
        return orientMatches(target, cur, false);
    }

    private static boolean isDoubleSlab(BlockState s) { return "double".equals(prop(s, "type")); }

    private static boolean orientMatches(BlockState target, BlockState other, boolean placing) {
        if (other == null || other.getBlock() != target.getBlock()) return false;
        for (Property<?> p : target.getProperties()) {
            String n = p.getName();
            if (!ORIENT.contains(n)) continue;
            String tv = name(target, p);
            if (n.equals("type")) {
                // nur Stufen (top/bottom/double); Truhen-Typ (left/right) haengt von Nachbarn ab
                if (!tv.equals("top") && !tv.equals("bottom") && !tv.equals("double")) continue;
                if (placing && tv.equals("double")) continue; // erste Haelfte egal
            }
            if (!other.contains(p)) return false;
            if (!tv.equals(name(other, p))) return false;
        }
        return true;
    }

    static String prop(BlockState s, String name) {
        Property<?> p = s.getBlock().getStateManager().getProperty(name);
        return p == null ? null : name(s, p);
    }

    private static <T extends Comparable<T>> String name(BlockState s, Property<T> p) {
        return p.name(s.get(p));
    }

    private static boolean interactive(BlockState s) {
        Block b = s.getBlock();
        return s.hasBlockEntity()
            || b instanceof DoorBlock || b instanceof TrapdoorBlock || b instanceof FenceGateBlock
            || b instanceof ButtonBlock || b instanceof LeverBlock || b instanceof BedBlock
            || b instanceof CraftingTableBlock || b instanceof AnvilBlock || b instanceof NoteBlock
            || b instanceof RepeaterBlock || b instanceof ComparatorBlock || b instanceof CakeBlock
            || b instanceof StonecutterBlock || b instanceof GrindstoneBlock || b instanceof LoomBlock
            || b instanceof CartographyTableBlock || b instanceof RespawnAnchorBlock
            || b instanceof ComposterBlock || b instanceof FlowerPotBlock;
    }

    public static int findSlot(PlayerInventory inv, Item item) {
        if (item == Items.AIR) return -1;
        for (int i = 0; i < 9; i++) if (inv.getStack(i).isOf(item)) return i;
        for (int i = 9; i < 36; i++) if (inv.getStack(i).isOf(item)) return i;
        return -1;
    }

    public static int countItem(PlayerInventory inv, Item item) {
        int c = 0;
        for (int i = 0; i < 36; i++) { ItemStack s = inv.getStack(i); if (s.isOf(item)) c += s.getCount(); }
        return c;
    }

    private static float aimYaw(Vec3d eye, Vec3d t) {
        double dx = t.x - eye.x, dz = t.z - eye.z;
        return MathHelper.wrapDegrees((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0));
    }

    private static float aimPitch(Vec3d eye, Vec3d t) {
        double dx = t.x - eye.x, dy = t.y - eye.y, dz = t.z - eye.z;
        return MathHelper.clamp((float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))), -90f, 90f);
    }
}
