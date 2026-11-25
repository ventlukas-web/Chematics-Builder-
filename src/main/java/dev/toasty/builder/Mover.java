package dev.toasty.builder;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Laeuft automatisch zum naechsten offenen Block, springt Stufen hoch und baut sich
 * nach oben (Springen + Block unter sich), wenn das Ziel zu hoch ist.
 * Einfache Steuerung ohne Wegfindung: geradeaus, mit Abgrund-/Lava-Schutz.
 */
public final class Mover {
    private static final double STAND_DIST = 2.5;  // so nah laeuft er ans Ziel
    private static final int MAX_UP = 3;           // hoeher als Fuesse+3 -> hochbauen
    private static final int MAX_DROP = 3;         // tiefer faellt er nicht
    private static final int BAN_TICKS = 400;

    private final Printer pr;
    private final Long2LongOpenHashMap banned = new Long2LongOpenHashMap();
    private int goalIdx = -1;
    private BlockPos goal;
    private long nextSearch, stuckSince, reachSince = -1;
    private Vec3d stuckRef = Vec3d.ZERO;
    private BlockPos pillarBase;
    private boolean pressing;
    public String status = "";

    public Mover(Printer pr) { this.pr = pr; }

    public void reset(MinecraftClient mc) { release(mc); goal = null; goalIdx = -1; banned.clear(); status = ""; }

    public void tick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        ClientWorld w = mc.world;
        if (!Config.walk || !pr.active || pr.schem == null || p == null || w == null || mc.currentScreen != null) {
            release(mc); status = ""; return;
        }
        long t = pr.ticks();

        // Er baut gerade -> stehen bleiben
        if (t - pr.lastPlaceTick < 8) { release(mc); status = "baut"; reachSince = -1; return; }

        if (goal == null || t >= nextSearch || Printer.isDone(w.getBlockState(goal), pr.target(goalIdx))) {
            int g = pr.findGoal(w, p, banned, t);
            if (g != goalIdx) { stuckRef = new Vec3d(p.getX(), p.getY(), p.getZ()); stuckSince = t; reachSince = -1; }
            goalIdx = g;
            goal = g < 0 ? null : pr.worldPos(g);
            nextSearch = t + 20;
        }
        if (goal == null) {
            release(mc);
            status = pr.missingNear.isEmpty() ? "nichts offen in der Nähe" : "Material fehlt";
            return;
        }

        BlockPos feet = p.getBlockPos();
        double dx = goal.getX() + 0.5 - p.getX(), dz = goal.getZ() + 0.5 - p.getZ();
        double hd = Math.sqrt(dx * dx + dz * dz);
        int up = goal.getY() - feet.getY();
        float toGoal = MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(dz, dx)) - 90f);

        // Steht im Zielblock -> zurueckweichen
        if (goal.equals(feet) || goal.equals(feet.up())) {
            p.setYaw(toGoal);
            press(mc, false, true, false);
            status = "macht Platz";
            checkStuck(p, t);
            return;
        }

        if (hd > STAND_DIST || (up < -MAX_DROP + 1 && hd > 0.9)) {
            pillarBase = null;
            walk(mc, p, w, toGoal, t);
            return;
        }

        if (up > MAX_UP) { pillar(mc, p, w, feet, t); return; }

        // In Position, aber der Drucker setzt nichts -> Ziel ueberspringen
        release(mc);
        status = "in Position";
        if (reachSince < 0) reachSince = t;
        if (t - reachSince > 30) { ban(t); reachSince = -1; }
    }

    private void walk(MinecraftClient mc, ClientPlayerEntity p, ClientWorld w, float yaw, long t) {
        p.setYaw(yaw);
        if (!safeAhead(w, p, yaw)) {
            release(mc); status = "Abgrund/Lava – Ziel übersprungen"; ban(t); return;
        }
        boolean jump = p.horizontalCollision && p.isOnGround();
        press(mc, true, false, jump);
        status = "läuft";
        checkStuck(p, t);
    }

    private void pillar(MinecraftClient mc, ClientPlayerEntity p, ClientWorld w, BlockPos feet, long t) {
        status = "baut hoch";
        if (solid(w, feet.up(2))) { release(mc); status = "Decke im Weg"; ban(t); return; }
        if (p.isOnGround()) {
            pillarBase = feet;
            press(mc, false, false, true);
            stuckSince = t; stuckRef = new Vec3d(p.getX(), p.getY(), p.getZ());
            return;
        }
        press(mc, false, false, true);
        if (pillarBase != null && p.getY() >= pillarBase.getY() + 1.0) {
            if (pr.placeBelow(mc, pillarBase)) pillarBase = null;
            else if (p.getVelocity().y < 0) { release(mc); status = "kein Block zum Hochbauen"; ban(t); pillarBase = null; }
        }
    }

    private boolean safeAhead(ClientWorld w, ClientPlayerEntity p, float yaw) {
        double r = Math.toRadians(yaw);
        BlockPos ahead = BlockPos.ofFloored(p.getX() - Math.sin(r) * 0.8, p.getY(), p.getZ() + Math.cos(r) * 0.8);
        if (danger(w, ahead) || danger(w, ahead.up())) return false;
        if (solid(w, ahead)) return true; // Stufe/Wand: Springen regelt das
        for (int i = 1; i <= MAX_DROP; i++) {
            BlockPos b = ahead.down(i);
            if (danger(w, b)) return false;
            if (solid(w, b)) return true;
        }
        return false;
    }

    private void checkStuck(ClientPlayerEntity p, long t) {
        if (t - stuckSince < 60) return;
        if (new Vec3d(p.getX(), p.getY(), p.getZ()).squaredDistanceTo(stuckRef) < 1.0) { status = "steckt fest – Ziel übersprungen"; ban(t); }
        stuckRef = new Vec3d(p.getX(), p.getY(), p.getZ()); stuckSince = t;
    }

    private void ban(long t) {
        if (goal != null) banned.put(goal.asLong(), t + BAN_TICKS);
        goal = null; goalIdx = -1; nextSearch = 0;
    }

    private void press(MinecraftClient mc, boolean fwd, boolean back, boolean jump) {
        mc.options.forwardKey.setPressed(fwd);
        mc.options.backKey.setPressed(back);
        mc.options.jumpKey.setPressed(jump);
        mc.options.sprintKey.setPressed(false);
        pressing = true;
    }

    private void release(MinecraftClient mc) {
        if (!pressing) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        pressing = false;
        pillarBase = null;
    }

    private static boolean solid(ClientWorld w, BlockPos pos) {
        return !w.getBlockState(pos).getCollisionShape(w, pos).isEmpty();
    }

    private static boolean danger(ClientWorld w, BlockPos pos) {
        BlockState s = w.getBlockState(pos);
        return s.getFluidState().isIn(FluidTags.LAVA) || s.isOf(Blocks.FIRE) || s.isOf(Blocks.SOUL_FIRE)
            || s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.CAMPFIRE) || s.isOf(Blocks.SWEET_BERRY_BUSH)
            || s.isOf(Blocks.CACTUS) || s.isOf(Blocks.POWDER_SNOW);
    }
}
