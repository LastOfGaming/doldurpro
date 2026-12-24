package tr.doldur;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BarrelBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.enums.ChestType;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.UpdatePlayerAbilitiesC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * Alan doldurucu. İşaretli kaynaklardan (sandık, fıçı, yerleştirilmiş shulker) ilk bulduğu blok türünü alır,
 * seçilen kutuyu kat kat doldurur. Blokları yerde yürüyerek koyar (yılan düzeni, koyduğu bloğun üstünde ilerler),
 * blok almaya giderken uçar. Sohbete yazmaz. Komutlar: /doldur ...   Tuş: U
 */
public class Doldur implements ClientModInitializer {

    // ---- ayar / ilerleme ----
    private static int x1, z1, x2, z2, surfY;
    private static boolean has1, has2;
    private static final List<BlockPos> sources = new ArrayList<>();
    private static int height = 1, speed = 3, level = 0, srcCur = 0;
    private static final Set<BlockPos> emptied = new HashSet<>();
    private static BlockPos sa1 = null, sa2 = null;           // kaynak tarama alanı köşeleri
    private static int feedBars = 4;                           // 0 = kapalı; açlık bu çubuk sayısına inince komut gönder
    private static String feedCmd = "feed";
    private static long feedDue = 0, lastFeedTick = -100000;
    private static double limitHours = 0;                      // 0 = süre sınırı yok
    private static long runMs = 0, runStamp = 0;
    private static String endCmd = "is go";
    private static Item blockItem = null;

    private static final Random rnd = new Random();
    private static KeyBinding toggleKey;

    // ---- çalışma durumu ----
    private enum Mode { BUILD, FLY_SRC, OPEN, TAKE, FLY_BACK }
    private static Mode mode = Mode.BUILD;
    private static boolean running = false;
    private static String stopReason = "";
    private static String toast = null;
    private static long toastUntil = 0, tickNo = 0, startMs = 0;
    private static int pi = 0, ci = -1, cooldown = 0, pauseTicks = 0, sincePause = 0, pauseAt = 40;
    private static int tries = 0, lastTryIdx = -1, aimIdx = -1;
    private static long lastTryTick = -100;
    private static double aimJx = 0, aimJz = 0, aimJy = 0;
    private static final Set<Integer> skipped = new HashSet<>();
    private static int placedTotal = 0, fails = 0, startPlaced = 0, remainAtStart = 0;
    private static int wantStacks = 1, taken = 0, takeSlot = 0, openWait = 0, openTries = 0;
    private static boolean wantInit = false;
    private static Direction srcFace = Direction.UP;
    private static Vec3d srcStand = null, srcHit = null;

    @Override
    public void onInitializeClient() {
        load();
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.doldur.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_U, "category.doldur"));
        // Tuş dinleme tik sonunda; asıl iş tik BAŞINDA yapılır (paket sırası normal istemciyle aynı olsun:
        // önce etkileşim paketleri, sonra hareket paketi).
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (toggleKey.wasPressed()) {
                if (running) stop("Durduruldu"); else start(mc);
            }
        });
        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            tickNo++;
            if (running) {
                try {
                    tick(mc);
                } catch (Exception e) {
                    stop("Hata: " + e.getClass().getSimpleName());
                }
            }
        });
        HudRenderCallback.EVENT.register((ctx, tc) -> render(ctx));
        ClientCommandRegistrationCallback.EVENT.register((d, ra) -> d.register(ClientCommandManager.literal("doldur")
                .then(ClientCommandManager.literal("kose").executes(c -> { setCorner(true); return 1; }))
                .then(ClientCommandManager.literal("karsi").executes(c -> { setCorner(false); return 1; }))
                .then(ClientCommandManager.literal("kaynak")
                        .executes(c -> { addSource(); return 1; })
                        .then(ClientCommandManager.literal("temizle").executes(c -> {
                            sources.clear(); emptied.clear(); sa1 = null; sa2 = null; blockItem = null; save(); show("Kaynaklar, tarama alanı ve blok türü silindi", 3000); return 1;
                        })))
                .then(ClientCommandManager.literal("kaynakalan1").executes(c -> { setSourceCorner(true); return 1; }))
                .then(ClientCommandManager.literal("kaynakalan2").executes(c -> { setSourceCorner(false); return 1; }))
                .then(ClientCommandManager.literal("tara").executes(c -> {
                    emptied.clear();
                    int n = scanSources(MinecraftClient.getInstance());
                    save();
                    show(n < 0 ? "Önce /doldur kaynakalan1 ve kaynakalan2" : "Taranan alandan " + n + " yeni kaynak eklendi (toplam " + sources.size() + ")", 5000);
                    return 1;
                }))
                .then(ClientCommandManager.literal("ac")
                        .then(ClientCommandManager.argument("n", IntegerArgumentType.integer(0, 10)).executes(c -> {
                            feedBars = IntegerArgumentType.getInteger(c, "n"); save();
                            show(feedBars == 0 ? "Yemek komutu kapalı" : "Açlık " + feedBars + " çubuğa inince /" + feedCmd + " yazılacak", 4000); return 1;
                        })))
                .then(ClientCommandManager.literal("saat")
                        .then(ClientCommandManager.argument("n", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0, 72)).executes(c -> {
                            limitHours = com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "n");
                            runMs = 0; save();
                            show(limitHours <= 0 ? "Süre sınırı kapalı" : "Süre sınırı: " + fmtHours(limitHours) + " çalışınca durur ve /" + endCmd + " yazar", 5000);
                            return 1;
                        })))
                .then(ClientCommandManager.literal("sonkomut")
                        .then(ClientCommandManager.argument("komut", com.mojang.brigadier.arguments.StringArgumentType.greedyString()).executes(c -> {
                            String v = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "komut").trim();
                            endCmd = v.startsWith("/") ? v.substring(1) : v; save();
                            show("Süre dolunca yazılacak komut: /" + endCmd, 5000);
                            return 1;
                        })))
                .then(ClientCommandManager.literal("yemek")
                        .then(ClientCommandManager.argument("komut", com.mojang.brigadier.arguments.StringArgumentType.word()).executes(c -> {
                            feedCmd = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "komut"); save();
                            show("Yemek komutu: /" + feedCmd, 4000); return 1;
                        })))
                .then(ClientCommandManager.literal("yukseklik")
                        .then(ClientCommandManager.argument("n", IntegerArgumentType.integer(1, 300)).executes(c -> {
                            height = IntegerArgumentType.getInteger(c, "n"); save(); show("Yükseklik: " + height + " kat", 3000); return 1;
                        })))
                .then(ClientCommandManager.literal("hiz")
                        .then(ClientCommandManager.argument("n", IntegerArgumentType.integer(1, 5)).executes(c -> {
                            speed = IntegerArgumentType.getInteger(c, "n"); save(); show("Hız: " + speed + "x", 3000); return 1;
                        })))
                .then(ClientCommandManager.literal("basla").executes(c -> { start(MinecraftClient.getInstance()); return 1; }))
                .then(ClientCommandManager.literal("durdur").executes(c -> { stop("Durduruldu"); return 1; }))
                .then(ClientCommandManager.literal("iptal").executes(c -> {
                    running = false;
                    cleanup(MinecraftClient.getInstance());
                    level = 0; pi = 0; ci = -1; skipped.clear(); fails = 0; placedTotal = 0; stopReason = ""; runMs = 0;
                    has1 = false; has2 = false; x1 = 0; z1 = 0; x2 = 0; z2 = 0; surfY = 0;
                    sources.clear(); emptied.clear(); sa1 = null; sa2 = null; blockItem = null;
                    save();
                    show("İptal edildi: köşeler, kaynaklar, blok türü ve ilerleme silindi", 5000);
                    return 1;
                }))
                .then(ClientCommandManager.literal("durum").executes(c -> { status(); return 1; }))));
    }

    // ---------- komutlar ----------

    private static BlockPos looked(MinecraftClient mc) {
        if (mc.crosshairTarget instanceof BlockHitResult b && b.getType() == HitResult.Type.BLOCK) return b.getBlockPos();
        return null;
    }

    private static void setCorner(boolean first) {
        BlockPos b = looked(MinecraftClient.getInstance());
        if (b == null) { show("Bir bloğa bak (zemin bloğu)", 3000); return; }
        if (first) { x1 = b.getX(); z1 = b.getZ(); surfY = b.getY(); has1 = true; }
        else { x2 = b.getX(); z2 = b.getZ(); has2 = true; }
        level = 0; pi = 0; ci = -1; skipped.clear();
        save();
        if (has1 && has2) show("Alan: " + W() + " x " + D() + " · zemin Y=" + surfY, 4000);
        else show((first ? "1. köşe" : "2. köşe") + " ayarlandı: " + b.getX() + ", " + b.getZ(), 3000);
    }

    private static void addSource() {
        BlockPos b = looked(MinecraftClient.getInstance());
        if (b == null) { show("Bir sandığa, fıçıya ya da shulker'a bak", 3000); return; }
        if (sources.contains(b)) { show("Bu kaynak zaten ekli", 3000); return; }
        sources.add(b);
        save();
        show("Kaynak eklendi (toplam " + sources.size() + "): " + b.getX() + ", " + b.getY() + ", " + b.getZ(), 4000);
    }

    private static void setSourceCorner(boolean first) {
        BlockPos b = looked(MinecraftClient.getInstance());
        if (b == null) { show("Bir bloğa bak", 3000); return; }
        if (first) sa1 = b; else sa2 = b;
        save();
        show((first ? "Kaynak alanı 1. köşe: " : "Kaynak alanı 2. köşe: ") + b.getX() + ", " + b.getY() + ", " + b.getZ(), 4000);
    }

    private static boolean isContainerBlock(Block b) {
        return b instanceof ChestBlock || b instanceof BarrelBlock || b instanceof ShulkerBoxBlock;
    }

    private static BlockPos partnerOf(MinecraftClient mc, BlockPos pos) {
        BlockState s = mc.world.getBlockState(pos);
        if (s.getBlock() instanceof ChestBlock && s.contains(ChestBlock.CHEST_TYPE) && s.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
            return pos.offset(ChestBlock.getFacing(s));
        }
        return null;
    }

    /** Seçili alandaki tüm sandık, fıçı ve shulker'ları kaynak listesine ekler. -1: alan seçilmemiş. */
    private static int scanSources(MinecraftClient mc) {
        if (sa1 == null || sa2 == null || mc.world == null) return -1;
        int ax = Math.min(sa1.getX(), sa2.getX()), bx = Math.max(sa1.getX(), sa2.getX());
        int ay = Math.min(sa1.getY(), sa2.getY()), by = Math.max(sa1.getY(), sa2.getY());
        int az = Math.min(sa1.getZ(), sa2.getZ()), bz = Math.max(sa1.getZ(), sa2.getZ());
        long vol = (long) (bx - ax + 1) * (by - ay + 1) * (bz - az + 1);
        if (vol > 600000L) { show("Kaynak alanı çok büyük (en fazla ~600 bin blok)", 5000); return 0; }
        int added = 0;
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int x = ax; x <= bx; x++) for (int y = ay; y <= by; y++) for (int z = az; z <= bz; z++) {
            m.set(x, y, z);
            if (!isContainerBlock(mc.world.getBlockState(m).getBlock())) continue;
            BlockPos pos = m.toImmutable();
            if (sources.contains(pos)) continue;
            BlockPos partner = partnerOf(mc, pos);
            if (partner != null && sources.contains(partner)) continue;
            sources.add(pos);
            added++;
        }
        return added;
    }

    /** Boşalmamış kaynaklardan oyuncuya en yakın olanın indeksi, yoksa -1. */
    private static int pickSource(ClientPlayerEntity p) {
        int best = -1;
        double bd = Double.MAX_VALUE;
        for (int i = 0; i < sources.size(); i++) {
            BlockPos b = sources.get(i);
            if (emptied.contains(b)) continue;
            double d = p.squaredDistanceTo(b.getX() + 0.5, b.getY() + 0.5, b.getZ() + 0.5);
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    private static void markEmpty(MinecraftClient mc, BlockPos pos) {
        emptied.add(pos);
        BlockPos partner = partnerOf(mc, pos);
        if (partner != null) emptied.add(partner);
    }

    private static String fmtHours(double h) {
        long m = Math.round(h * 60);
        return (m / 60) + " sa " + (m % 60) + " dk";
    }

    private static void status() {
        String s = (has1 && has2 ? "Alan " + W() + "x" + D() : "Alan yok") + " · " + height + " kat · kat " + (level + 1)
                + " · kaynak " + sources.size() + " · blok " + (blockItem == null ? "(ilk alımda belirlenir)" : Registries.ITEM.getId(blockItem).getPath())
                + " · hız " + speed + "x"
                + (limitHours > 0 ? " · süre " + fmtHours(Math.max(0, limitHours - runMs / 3600000.0)) + " kaldı" : "");
        show(s, 6000);
    }

    private static void start(MinecraftClient mc) {
        if (mc.player == null || mc.world == null) return;
        if (!has1 || !has2) { show("Önce /doldur kose ve /doldur karsi", 4000); return; }
        if (W() * D() < 2) { show("Alan en az 2 blok olmalı", 4000); return; }
        scanSources(mc);
        if (sources.isEmpty()) { show("Kaynak yok: /doldur kaynak ya da kaynakalan1/2", 4000); return; }
        if (!mc.player.getAbilities().allowFlying) { show("Blok almaya uçacak: önce /is fly yaz", 4000); return; }
        running = true;
        stopReason = "";
        startMs = System.currentTimeMillis();
        startPlaced = placedTotal;
        runStamp = System.currentTimeMillis();
        pi = 0; ci = -1; skipped.clear();
        advance();
        remainAtStart = remainingCells();
        cooldown = 0; pauseTicks = 0; tries = 0; lastTryIdx = -1;
        if (blockItem != null && count(mc.player, blockItem) > 0) enterBack(mc.player);
        else beginFetch();
        show("Doldurma başladı · kat " + (level + 1) + "/" + height, 3000);
    }

    private static void stop(String why) {
        running = false;
        stopReason = why;
        MinecraftClient mc = MinecraftClient.getInstance();
        cleanup(mc);
        save();
        show(why, 6000);
        if (!why.equals("Durduruldu") && mc != null) {
            try {
                mc.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_PLING.value(), 1.0f));
            } catch (Throwable ignored) {
            }
        }
    }

    private static void cleanup(MinecraftClient mc) {
        releaseKeys(mc);
        if (mc != null && mc.player != null) {
            mc.player.setVelocity(Vec3d.ZERO);
            if (mc.currentScreen instanceof HandledScreen) mc.player.closeHandledScreen();
        }
    }

    // ---------- geometri ----------

    private static int minX() { return Math.min(x1, x2); }
    private static int minZ() { return Math.min(z1, z2); }
    private static int W() { return Math.abs(x1 - x2) + 1; }
    private static int D() { return Math.abs(z1 - z2) + 1; }

    /** Katın k. hücresi (yılan sırası; tek katlarda ters sıra, böylece yeni kat son hücrenin üstünden başlar). */
    private static BlockPos cellPos(int lvl, int k) {
        int w = W(), n = w * D();
        int kk = (lvl % 2 == 0) ? k : n - 1 - k;
        int r = kk / w, c = kk % w;
        int x = (r % 2 == 0) ? c : w - 1 - c;
        return new BlockPos(minX() + x, surfY + 1 + lvl, minZ() + r);
    }

    private static Vec3d top(int k) { return Vec3d.ofBottomCenter(cellPos(level, k)).add(0, 1.0, 0); }

    /** Katın başında durulacak yer: 2. hücrenin bir alt katının üstü (ya da zemin). */
    private static Vec3d approach() { return Vec3d.ofBottomCenter(cellPos(level, 1)); }

    private static boolean solid(MinecraftClient mc, BlockPos pos) {
        BlockState s = mc.world.getBlockState(pos);
        return !s.isAir() && !s.isReplaceable();
    }

    private static boolean isDone(MinecraftClient mc, int k) {
        return skipped.contains(k) || solid(mc, cellPos(level, k));
    }

    private static void advance() {
        MinecraftClient mc = MinecraftClient.getInstance();
        int n = W() * D(), steps = 0;
        while (pi < n && steps < 600 && isDone(mc, pi)) { pi++; steps++; }
        placedTotal += steps;
    }

    private static int remainingCells() {
        return Math.max(0, (height - level) * W() * D() - pi);
    }

    // ---------- ana döngü ----------

    private static void tick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || mc.interactionManager == null) return;
        if (p.isDead()) { stop("Öldün, durdu"); return; }
        long now = System.currentTimeMillis();
        runMs += now - runStamp;
        runStamp = now;
        if (limitHours > 0 && runMs >= (long) (limitHours * 3600000.0)) { finishTimer(mc, p); return; }
        feedCheck(mc, p);
        switch (mode) {
            case BUILD -> build(mc, p);
            case FLY_SRC -> flySrc(mc, p);
            case OPEN -> openSrc(mc, p);
            case TAKE -> takeItems(mc, p);
            case FLY_BACK -> flyBack(mc, p);
        }
    }

    /** Süre dolunca durur, ardından bitiş komutunu (varsayılan /is go) yazar. */
    private static void finishTimer(MinecraftClient mc, ClientPlayerEntity p) {
        if (mc.currentScreen != null) { p.closeHandledScreen(); return; }
        String c = endCmd;
        String shown = fmtHours(limitHours);
        runMs = 0;
        stop("Süre doldu (" + shown + ")");
        if (c != null && !c.isBlank()) p.networkHandler.sendChatCommand(c);
    }

    /** Açlık eşiğin altına inince (rastgele kısa gecikmeyle) yemek komutunu yazar. */
    private static void feedCheck(MinecraftClient mc, ClientPlayerEntity p) {
        if (feedBars <= 0 || mc.currentScreen != null) return;
        if (p.getHungerManager().getFoodLevel() > feedBars * 2) { feedDue = 0; return; }
        if (tickNo - lastFeedTick < 1200) return;
        if (feedDue == 0) feedDue = tickNo + 20 + rnd.nextInt(60);
        if (tickNo >= feedDue) {
            feedDue = 0;
            lastFeedTick = tickNo;
            p.networkHandler.sendChatCommand(feedCmd);
            show("/" + feedCmd + " yazıldı", 3000);
        }
    }

    private static void build(MinecraftClient mc, ClientPlayerEntity p) {
        if (!ensureGround(p)) { releaseKeys(mc); return; }
        int n = W() * D();
        if (pauseTicks > 0) {
            pauseTicks--;
            releaseKeys(mc);
            p.setYaw(p.getYaw() + (float) (rnd.nextGaussian() * 0.8));
            p.setPitch(MathHelper.clamp(p.getPitch() + (float) (rnd.nextGaussian() * 0.5), -80f, 80f));
            return;
        }
        advance();
        if (pi >= n) {
            if (level + 1 >= height) { stop("Bitti: alan dolduruldu"); return; }
            level++; pi = 0; ci = -1; skipped.clear(); tries = 0; lastTryIdx = -1;
            save();
            return;
        }
        if (blockItem == null || count(p, blockItem) == 0) { beginFetch(); return; }
        if (cooldown > 0) cooldown--;
        if (!ensureHotbar(p, blockItem)) {
            stop("Bloklar hotbar'da değil: hotbar'da boş yer aç");
            return;
        }

        if (ci >= 0 && p.getY() < surfY + 2 + level - 1.5) { stop("Düştün, durdu"); return; }

        // yürüme hedefi
        Vec3d wp = null;
        boolean atApproach = false;
        int wpIdx = -1;
        if (ci == -1) {
            if (pi > 0) { wp = top(0); wpIdx = 0; } else { wp = approach(); atApproach = true; }
        } else if (ci + 1 < pi) {
            wpIdx = ci + 1;
            // iki hücre düz bir çizgideyse 2'şer hücre ilerle
            if (ci + 2 < pi && straight2(ci, ci + 2)) wpIdx = ci + 2;
            wp = top(wpIdx);
        }
        double moveYaw = Double.NaN;
        if (wp != null) {
            double dx = wp.x - p.getX(), dz = wp.z - p.getZ();
            double hd = Math.hypot(dx, dz);
            if (hd < 0.3) {
                if (!atApproach && wpIdx >= 0) ci = wpIdx;
                releaseKeys(mc);
            } else {
                moveYaw = Math.toDegrees(Math.atan2(-dx, dz));
                drive(mc, p, dx, dz, wp.y - p.getY(), hd);
            }
        } else {
            Vec3d cur = ci >= 0 ? top(ci) : null;
            if (cur != null && Math.hypot(cur.x - p.getX(), cur.z - p.getZ()) > 0.5) {
                double dx = cur.x - p.getX(), dz = cur.z - p.getZ();
                moveYaw = Math.toDegrees(Math.atan2(-dx, dz));
                drive(mc, p, dx, dz, 0, Math.hypot(dx, dz));
            } else releaseKeys(mc);
        }

        // yerleştirme (ya da bakış)
        boolean aimed = tryPlace(mc, p);
        if (!aimed && !Double.isNaN(moveYaw)) smoothLook(p, (float) moveYaw, 18f + (float) Math.sin(tickNo * 0.11) * 4f);
    }

    private static boolean straight2(int a, int b) {
        BlockPos pa = cellPos(level, a), pb = cellPos(level, b);
        int dx = Math.abs(pa.getX() - pb.getX()), dz = Math.abs(pa.getZ() - pb.getZ());
        return (dx == 2 && dz == 0) || (dz == 2 && dx == 0);
    }

    /** Hedef hücreye nişan alır ve uygunsa koyar. true = bakış bu işle meşgul. */
    private static boolean tryPlace(MinecraftClient mc, ClientPlayerEntity p) {
        int idx = pi;
        BlockPos t = cellPos(level, idx);
        if (aimIdx != idx) {
            aimIdx = idx;
            aimJx = (rnd.nextDouble() - 0.5) * 0.5;
            aimJz = (rnd.nextDouble() - 0.5) * 0.5;
            aimJy = (rnd.nextDouble() - 0.5) * 0.5;
        }
        // ilk hücre: yaklaşma noktasında olmalı
        if (idx == 0) {
            Vec3d a = approach();
            if (Math.hypot(a.x - p.getX(), a.z - p.getZ()) > 1.4 || Math.abs(a.y - p.getY()) > 0.8) return false;
        }
        // oyuncunun içine blok koyma
        if (Math.abs(p.getX() - (t.getX() + 0.5)) < 0.9 && Math.abs(p.getZ() - (t.getZ() + 0.5)) < 0.9
                && p.getY() < t.getY() + 1 - 0.05 && p.getY() > t.getY() - 1.8) return false;

        BlockPos support;
        Direction face;
        Vec3d hit;
        BlockPos below = t.down();
        if (solid(mc, below)) {
            support = below;
            face = Direction.UP;
            hit = new Vec3d(below.getX() + 0.5 + aimJx, below.getY() + 1.0, below.getZ() + 0.5 + aimJz);
        } else if (idx > 0) {
            BlockPos prev = cellPos(level, idx - 1);
            int dx = t.getX() - prev.getX(), dz = t.getZ() - prev.getZ();
            if (!solid(mc, prev) || Math.abs(dx) + Math.abs(dz) != 1) { markFail(idx); return false; }
            face = dx == 1 ? Direction.EAST : dx == -1 ? Direction.WEST : dz == 1 ? Direction.SOUTH : Direction.NORTH;
            support = prev;
            double hx = prev.getX() + 0.5 + face.getOffsetX() * 0.5 + (face.getOffsetX() == 0 ? aimJx : 0);
            double hz = prev.getZ() + 0.5 + face.getOffsetZ() * 0.5 + (face.getOffsetZ() == 0 ? aimJz : 0);
            hit = new Vec3d(hx, prev.getY() + 0.5 + aimJy, hz);
        } else { markFail(idx); return false; }

        Vec3d eye = p.getEyePos();
        double dist = eye.distanceTo(hit);
        if (dist > 5.0) return false;
        Vec3d v = hit.subtract(eye);
        float ty = (float) Math.toDegrees(Math.atan2(-v.x, v.z));
        float tp = (float) -Math.toDegrees(Math.atan2(v.y, Math.hypot(v.x, v.z)));
        smoothLook(p, ty, tp, 20f + speed * 16f);
        float ye = Math.abs(MathHelper.wrapDegrees(ty - p.getYaw())), pe = Math.abs(tp - p.getPitch());
        if (dist > 4.2 || ye > 5f || pe > 5f) return true;
        if (cooldown > 0 || (idx == lastTryIdx && tickNo - lastTryTick < 6)) return true;

        mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, new BlockHitResult(hit, face, support, false));
        p.swingHand(Hand.MAIN_HAND);
        if (idx == lastTryIdx) tries++; else { lastTryIdx = idx; tries = 1; }
        lastTryTick = tickNo;
        if (tries > 7) markFail(idx);
        int base = new int[]{7, 5, 4, 3, 2}[speed - 1];   // oyuncunun tıklama hızından hızlı olmasın
        cooldown = base + rnd.nextInt(2);
        if (speed < 5 && ++sincePause >= pauseAt) {
            sincePause = 0;
            pauseAt = 25 + rnd.nextInt(50);
            pauseTicks = (speed <= 2 ? 6 : 3) + rnd.nextInt(speed <= 2 ? 14 : 7);
        }
        return true;
    }

    private static void markFail(int idx) {
        skipped.add(idx);
        fails++;
        tries = 0;
        lastTryIdx = -1;
    }

    // ---------- hareket ve bakış ----------

    /** Hedefe, bakış yönüne göre W/A/S/D tuşlarıyla yürür. */
    private static void drive(MinecraftClient mc, ClientPlayerEntity p, double dx, double dz, double dy, double hd) {
        double my = Math.toRadians(Math.toDegrees(Math.atan2(-dx, dz)) - p.getYaw());
        double fwd = Math.cos(my), right = Math.sin(my);
        mc.options.forwardKey.setPressed(fwd > 0.38);
        mc.options.backKey.setPressed(fwd < -0.38);
        mc.options.rightKey.setPressed(right > 0.38);
        mc.options.leftKey.setPressed(right < -0.38);
        mc.options.sprintKey.setPressed(speed >= 3 && fwd > 0.8 && hd > 1.2);
        mc.options.sneakKey.setPressed(false);
        mc.options.jumpKey.setPressed(dy > 0.45 && p.isOnGround() && hd < 1.7);
    }

    private static void releaseKeys(MinecraftClient mc) {
        if (mc == null || mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
    }

    private static void smoothLook(ClientPlayerEntity p, float yaw, float maxStep) {
        smoothLook(p, yaw, 22f + (float) Math.sin(tickNo * 0.07) * 4f, maxStep);
    }

    private static void smoothLook(ClientPlayerEntity p, float yaw, float pitch, float maxStep) {
        float yd = MathHelper.wrapDegrees(yaw - p.getYaw());
        float pd = pitch - p.getPitch();
        float sy = MathHelper.clamp(yd * 0.5f, -maxStep, maxStep) + (float) (rnd.nextGaussian() * 0.25);
        float sp = MathHelper.clamp(pd * 0.5f, -maxStep, maxStep) + (float) (rnd.nextGaussian() * 0.2);
        if (Math.abs(yd) < 0.3f) sy = yd;
        if (Math.abs(pd) < 0.3f) sp = pd;
        p.setYaw(p.getYaw() + sy);
        p.setPitch(MathHelper.clamp(p.getPitch() + sp, -89f, 89f));
    }

    private static boolean ensureFlying(ClientPlayerEntity p) {
        if (p.getAbilities().flying) return true;
        if (!p.getAbilities().allowFlying) return false;
        p.getAbilities().flying = true;
        p.networkHandler.sendPacket(new UpdatePlayerAbilitiesC2SPacket(p.getAbilities()));
        return true;
    }

    /** Yürürken uçuşu kapatır ve yere inmesini bekler. */
    private static boolean ensureGround(ClientPlayerEntity p) {
        if (p.getAbilities().flying) {
            p.getAbilities().flying = false;
            p.networkHandler.sendPacket(new UpdatePlayerAbilitiesC2SPacket(p.getAbilities()));
        }
        return p.isOnGround();
    }

    private static double maxFly() { return 0.35 + 0.06 * speed; }

    /** Güvenli uçuş: önce yüksel, sonra yatay git, en son dik in. */
    private static boolean flyTo(ClientPlayerEntity p, Vec3d t) {
        Vec3d pp = p.getPos();
        double cruise = Math.max(Math.max(pp.y, t.y), surfY + 1 + level + 3.5);
        double hx = t.x - pp.x, hz = t.z - pp.z;
        double hd = Math.hypot(hx, hz);
        Vec3d v;
        if (hd > 0.3) {
            if (pp.y < cruise - 0.2) v = new Vec3d(0, Math.min(maxFly(), (cruise - pp.y) * 0.6 + 0.05), 0);
            else {
                double sp = Math.min(maxFly() * 1.3, hd * 0.6 + 0.03);
                v = new Vec3d(hx / hd * sp, cruise - pp.y > 0.05 ? 0.05 : 0, hz / hd * sp);
                smoothLook(p, (float) Math.toDegrees(Math.atan2(-hx, hz)), 12f, 14f);
            }
        } else {
            double dy = t.y - pp.y;
            if (Math.abs(dy) < 0.08) { p.setVelocity(Vec3d.ZERO); return true; }
            v = new Vec3d(hx * 0.5, Math.signum(dy) * Math.min(maxFly(), Math.abs(dy) * 0.6 + 0.03), hz * 0.5);
        }
        p.setVelocity(v);
        return false;
    }

    // ---------- envanter ----------

    private static int slotId(int invIndex) { return invIndex < 9 ? 36 + invIndex : invIndex; }

    private static int count(ClientPlayerEntity p, Item item) {
        int c = 0;
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) if (inv.getStack(i).isOf(item)) c += inv.getStack(i).getCount();
        return c;
    }

    private static int freeSlots(ClientPlayerEntity p) {
        int c = 0;
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) if (inv.getStack(i).isEmpty()) c++;
        return c;
    }

    /** Bloğun bulunduğu hotbar yuvasını seçer. Envanter tıklaması yapmaz (sunucu "bad packets" sayabilir). */
    private static boolean ensureHotbar(ClientPlayerEntity p, Item item) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isOf(item)) { inv.setSelectedSlot(i); return true; }
        }
        return false;
    }

    // ---------- kaynaklara uçuş ----------

    private static void beginFetch() {
        MinecraftClient mc = MinecraftClient.getInstance();
        releaseKeys(mc);
        srcCur = mc.player == null ? -1 : pickSource(mc.player);
        if (srcCur < 0) { stop("Tüm kaynaklar boş (yenilemek için /doldur tara)"); return; }
        openTries = 0;
        wantInit = false;
        prepSource();
        mode = Mode.FLY_SRC;
        show("Blok bitti, kaynağa uçuluyor", 3000);
    }

    private static void prepSource() {
        MinecraftClient mc = MinecraftClient.getInstance();
        BlockPos c = sources.get(Math.min(srcCur, sources.size() - 1));
        Direction[] order = {Direction.UP, Direction.EAST, Direction.WEST, Direction.SOUTH, Direction.NORTH};
        srcFace = Direction.UP;
        for (Direction d : order) {
            BlockState s = mc.world.getBlockState(c.offset(d));
            if (s.isAir() || s.isReplaceable()) { srcFace = d; break; }
        }
        BlockPos nb = c.offset(srcFace);
        srcStand = Vec3d.ofBottomCenter(nb).add(0, 0.1, 0);
        srcHit = Vec3d.ofCenter(c).add(srcFace.getOffsetX() * 0.5, srcFace.getOffsetY() * 0.5, srcFace.getOffsetZ() * 0.5);
    }

    private static void flySrc(MinecraftClient mc, ClientPlayerEntity p) {
        releaseKeys(mc);
        if (!ensureFlying(p)) { stop("Uçuş izni yok: /is fly yaz, sonra U"); return; }
        if (!flyTo(p, srcStand)) return;
        BlockPos c = sources.get(Math.min(srcCur, sources.size() - 1));
        Vec3d eye = p.getEyePos();
        Vec3d v = srcHit.subtract(eye);
        p.setYaw((float) Math.toDegrees(Math.atan2(-v.x, v.z)));
        p.setPitch((float) -Math.toDegrees(Math.atan2(v.y, Math.hypot(v.x, v.z))));
        mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, new BlockHitResult(srcHit, srcFace, c, false));
        p.swingHand(Hand.MAIN_HAND);
        mode = Mode.OPEN;
        openWait = 0;
    }

    private static boolean containerOpen(MinecraftClient mc, ClientPlayerEntity p) {
        return mc.currentScreen instanceof HandledScreen<?> hs && hs.getScreenHandler() != p.playerScreenHandler;
    }

    private static void openSrc(MinecraftClient mc, ClientPlayerEntity p) {
        p.setVelocity(Vec3d.ZERO);
        if (containerOpen(mc, p)) { mode = Mode.TAKE; takeSlot = 0; taken = 0; cooldown = 4 + rnd.nextInt(4); return; }
        if (++openWait > 30) {
            if (++openTries >= 4) { stop("Kaynak açılmıyor (üstü kapalı olabilir)"); return; }
            mode = Mode.FLY_SRC;
        }
    }

    private static void takeItems(MinecraftClient mc, ClientPlayerEntity p) {
        if (!containerOpen(mc, p)) { mode = Mode.FLY_SRC; return; }
        if (cooldown > 0) { cooldown--; return; }
        HandledScreen<?> hs = (HandledScreen<?>) mc.currentScreen;
        ScreenHandler h = hs.getScreenHandler();
        int n = h.slots.size() - 36;

        if (blockItem == null) {
            for (int i = 0; i < n; i++) {
                ItemStack st = h.getSlot(i).getStack();
                if (!st.isEmpty() && st.getItem() instanceof BlockItem bi && !(bi.getBlock() instanceof ShulkerBoxBlock)) {
                    blockItem = st.getItem();
                    save();
                    show("Blok türü: " + Registries.ITEM.getId(blockItem).getPath(), 4000);
                    break;
                }
            }
        }
        if (blockItem != null && !wantInit) {
            wantInit = true;
            wantStacks = Integer.MAX_VALUE;      // envanter dolana kadar al
        }
        boolean done = blockItem == null || taken >= wantStacks || freeSlots(p) == 0;
        boolean exhausted = blockItem == null;
        if (!done) {
            while (takeSlot < n && !h.getSlot(takeSlot).getStack().isOf(blockItem)) takeSlot++;
            if (takeSlot >= n) { done = true; exhausted = true; }
            else {
                mc.interactionManager.clickSlot(h.syncId, takeSlot, 0, SlotActionType.QUICK_MOVE, p);
                takeSlot++;
                taken++;
                cooldown = 1 + (speed < 5 ? rnd.nextInt(2) : 0);
                return;
            }
        }
        p.closeHandledScreen();
        cooldown = 5;
        if (exhausted) markEmpty(mc, sources.get(Math.min(srcCur, sources.size() - 1)));
        save();
        boolean full = freeSlots(p) == 0;
        if (blockItem == null || (taken < wantStacks && !full)) {
            int next = pickSource(p);
            if (next >= 0) {
                srcCur = next;
                if (blockItem != null) wantStacks -= taken;
                openTries = 0;
                prepSource();
                mode = Mode.FLY_SRC;
                return;
            }
        }
        if (blockItem == null) { stop("Kaynaklarda blok bulunamadı"); return; }
        if (count(p, blockItem) == 0) { stop("Kaynaklar boş: " + Registries.ITEM.getId(blockItem).getPath()); return; }
        enterBack(p);
    }

    // ---------- geri dönüş ----------

    private static void enterBack(ClientPlayerEntity p) {
        advance();
        mode = Mode.FLY_BACK;
    }

    private static void flyBack(MinecraftClient mc, ClientPlayerEntity p) {
        releaseKeys(mc);
        if (!ensureFlying(p)) { stop("Uçuş izni yok: /is fly yaz, sonra U"); return; }
        advance();
        int n = W() * D();
        if (pi >= n) { mode = Mode.BUILD; return; }
        Vec3d target = pi > 0 ? top(pi - 1) : approach();
        if (!flyTo(p, target.add(0, 0.05, 0))) return;
        ci = pi - 1;
        mode = Mode.BUILD;
        cooldown = 4;
    }

    // ---------- ekran ----------

    private static void show(String msg, long ms) {
        toast = msg;
        toastUntil = System.currentTimeMillis() + ms;
    }

    private static void render(DrawContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        if (toast != null && System.currentTimeMillis() < toastUntil) {
            ctx.drawTextWithShadow(mc.textRenderer, Text.literal(toast), 10, 46, 0xFFFFFFFF);
        }
        if (running) {
            int n = W() * D();
            String s = "DOLDUR · kat " + (level + 1) + "/" + height + " · hücre " + pi + "/" + n
                    + " · " + (blockItem == null ? "?" : Registries.ITEM.getId(blockItem).getPath()) + " " + (blockItem == null ? 0 : count(mc.player, blockItem))
                    + " · hız " + speed + "x" + (fails > 0 ? " · atlanan " + fails : "");
            ctx.drawTextWithShadow(mc.textRenderer, Text.literal(s), 10, 34, 0xFF4CD964);
            if (limitHours > 0) {
                ctx.drawTextWithShadow(mc.textRenderer, Text.literal("Süre: " + fmtHours(Math.max(0, limitHours - runMs / 3600000.0)) + " kaldı · sonra /" + endCmd), 10, 70, 0xFFBBBBBB);
            }
            double el = (System.currentTimeMillis() - startMs) / 1000.0;
            int done = placedTotal - startPlaced;
            if (el > 20 && done > 5) {
                long sec = (long) (Math.max(0, remainAtStart - done) / (done / el));
                ctx.drawTextWithShadow(mc.textRenderer, Text.literal("Kalan süre ≈ " + (sec / 3600) + " sa " + (sec % 3600 / 60) + " dk · "
                        + String.format(Locale.ROOT, "%.1f", done / el) + " blok/sn"), 10, 58, 0xFFBBBBBB);
            }
        } else if (!stopReason.isEmpty()) {
            ctx.drawTextWithShadow(mc.textRenderer, Text.literal(stopReason + " · kat " + (level + 1) + "/" + height), 10, 34, 0xFFE5534B);
        } else if (has1 && has2) {
            ctx.drawTextWithShadow(mc.textRenderer, Text.literal("Doldurma alanı: " + W() + "x" + D() + "x" + height + " · köşeler (" + x1 + "," + z1 + ") ve (" + x2 + "," + z2 + ") · zemin Y=" + surfY), 10, 34, 0xFF888888);
        }
    }

    // ---------- kayıt ----------

    private static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("doldur.txt"); }

    private static void save() {
        try {
            List<String> L = new ArrayList<>();
            L.add("# /doldur komutlarıyla ayarlanır");
            L.add("has1=" + has1); L.add("x1=" + x1); L.add("z1=" + z1); L.add("surfy=" + surfY);
            L.add("has2=" + has2); L.add("x2=" + x2); L.add("z2=" + z2);
            StringBuilder sb = new StringBuilder();
            for (BlockPos b : sources) {
                if (sb.length() > 0) sb.append(';');
                sb.append(b.getX()).append(',').append(b.getY()).append(',').append(b.getZ());
            }
            L.add("kaynak=" + sb);
            StringBuilder eb = new StringBuilder();
            for (BlockPos b : emptied) {
                if (eb.length() > 0) eb.append(';');
                eb.append(b.getX()).append(',').append(b.getY()).append(',').append(b.getZ());
            }
            L.add("bos=" + eb);
            if (sa1 != null) L.add("kalan1=" + sa1.getX() + "," + sa1.getY() + "," + sa1.getZ());
            if (sa2 != null) L.add("kalan2=" + sa2.getX() + "," + sa2.getY() + "," + sa2.getZ());
            L.add("ac=" + feedBars); L.add("yemek=" + feedCmd);
            L.add("saat=" + limitHours); L.add("sonkomut=" + endCmd); L.add("calisti=" + runMs);
            if (blockItem != null) L.add("blok=" + Registries.ITEM.getId(blockItem));
            L.add("yukseklik=" + height); L.add("hiz=" + speed); L.add("kat=" + level);
            Files.write(file(), L);
        } catch (IOException ignored) {
        }
    }

    private static void load() {
        try {
            if (!Files.exists(file())) return;
            for (String l : Files.readAllLines(file())) {
                l = l.trim();
                if (l.isEmpty() || l.startsWith("#") || !l.contains("=")) continue;
                String k = l.substring(0, l.indexOf('=')).trim();
                String v = l.substring(l.indexOf('=') + 1).trim();
                try {
                    switch (k) {
                        case "has1" -> has1 = Boolean.parseBoolean(v);
                        case "has2" -> has2 = Boolean.parseBoolean(v);
                        case "x1" -> x1 = Integer.parseInt(v);
                        case "z1" -> z1 = Integer.parseInt(v);
                        case "x2" -> x2 = Integer.parseInt(v);
                        case "z2" -> z2 = Integer.parseInt(v);
                        case "surfy" -> surfY = Integer.parseInt(v);
                        case "yukseklik" -> height = Integer.parseInt(v);
                        case "hiz" -> speed = Math.max(1, Math.min(5, Integer.parseInt(v)));
                        case "kat" -> level = Integer.parseInt(v);
                        case "blok" -> {
                            Identifier id = Identifier.tryParse(v);
                            if (id != null) { Item it = Registries.ITEM.get(id); if (it != null && it != net.minecraft.item.Items.AIR) blockItem = it; }
                        }
                        case "ac" -> feedBars = Math.max(0, Math.min(10, Integer.parseInt(v)));
                        case "yemek" -> { if (!v.isBlank()) feedCmd = v; }
                        case "saat" -> limitHours = Math.max(0, Double.parseDouble(v));
                        case "sonkomut" -> { if (!v.isBlank()) endCmd = v; }
                        case "calisti" -> runMs = Math.max(0, Long.parseLong(v));
                        case "kalan1", "kalan2" -> {
                            String[] q = v.split(",");
                            BlockPos bp = new BlockPos(Integer.parseInt(q[0].trim()), Integer.parseInt(q[1].trim()), Integer.parseInt(q[2].trim()));
                            if (k.equals("kalan1")) sa1 = bp; else sa2 = bp;
                        }
                        case "bos" -> {
                            for (String one : v.split(";")) {
                                if (one.isBlank()) continue;
                                String[] q = one.split(",");
                                emptied.add(new BlockPos(Integer.parseInt(q[0].trim()), Integer.parseInt(q[1].trim()), Integer.parseInt(q[2].trim())));
                            }
                        }
                        case "kaynak" -> {
                            for (String one : v.split(";")) {
                                if (one.isBlank()) continue;
                                String[] q = one.split(",");
                                sources.add(new BlockPos(Integer.parseInt(q[0].trim()), Integer.parseInt(q[1].trim()), Integer.parseInt(q[2].trim())));
                            }
                        }
                        default -> { }
                    }
                } catch (RuntimeException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }
}
