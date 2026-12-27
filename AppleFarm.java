package farm.apple;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.CropBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.Monster;
import net.minecraft.item.HoeItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.lwjgl.glfw.GLFW;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

public class AppleFarm implements ClientModInitializer {
    private static final int APPLE = 0, CARROT = 1, TRIGGER = 2;
    private static final String[] NAMES = {"DropDlc", "CarrotFarm", "Triggerbot"};

    private final boolean[] on = new boolean[3];
    private final int[] keys = {GLFW.GLFW_KEY_R, -1, -1};
    private final boolean[] held = new boolean[3];
    private boolean menuHeld;
    private boolean jumping;
    private BlockPos spot;
    private int hoeSlot;
    private int delay;

    @Override
    public void onInitializeClient() {
        loadKeys();
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient mc) {
        if (jumping) {
            mc.options.jumpKey.setPressed(false);
            jumping = false;
        }
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            for (int i = 0; i < on.length; i++) on[i] = false;
            return;
        }
        long window = mc.getWindow().getHandle();
        boolean menu = InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
        if (mc.currentScreen == null) {
            if (menu && !menuHeld) mc.setScreen(new Menu());
            for (int i = 0; i < keys.length; i++) {
                boolean down = keys[i] >= 0 && InputUtil.isKeyPressed(window, keys[i]);
                if (down && !held[i]) toggle(mc, i);
                held[i] = down;
            }
        }
        menuHeld = menu;

        if (mc.currentScreen != null) return;
        if (on[TRIGGER]) triggerbot(mc);
        if (!on[APPLE] && !on[CARROT]) return;
        if (delay > 0) { delay--; return; }

        mc.player.getInventory().selectedSlot = hoeSlot;
        ItemStack hoe = mc.player.getMainHandStack();
        int farm = on[APPLE] ? APPLE : CARROT;
        if (!(hoe.getItem() instanceof HoeItem)) { stop(mc, farm, "нет мотыги"); return; }
        if (hoe.getMaxDamage() - hoe.getDamage() <= 5) { stop(mc, farm, "мотыга почти сломана"); return; }
        if (farm == APPLE) appleTick(mc);
        else carrotTick(mc);
    }

    private void toggle(MinecraftClient mc, int module) {
        if (on[module]) { stop(mc, module, "выключено"); return; }
        if (module != TRIGGER && !startFarm(mc, module)) return;
        on[module] = true;
        say(mc, NAMES[module] + ": включено");
    }

    private boolean startFarm(MinecraftClient mc, int module) {
        ClientPlayerEntity player = mc.player;
        if (!(player.getMainHandStack().getItem() instanceof HoeItem)
                || !player.getOffHandStack().isOf(Items.BONE_MEAL)) {
            say(mc, "Мотыгу в первую руку, костную муку во вторую");
            return false;
        }
        if (!(mc.crosshairTarget instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            say(mc, "Посмотри на землю");
            return false;
        }
        BlockPos looked = hit.getBlockPos();
        BlockState state = mc.world.getBlockState(looked);
        boolean soil = state.isIn(BlockTags.DIRT) || state.isOf(Blocks.FARMLAND);
        boolean plant = module == APPLE ? state.isOf(Blocks.OAK_SAPLING) : state.isOf(Blocks.CARROTS);
        if (!soil && !plant) { say(mc, "Посмотри на землю или грядку"); return false; }
        // apple: spot is the sapling; carrot: spot is the soil in the middle of a 3x3 bed
        if (module == APPLE) spot = plant ? looked.toImmutable() : looked.up();
        else spot = plant ? looked.down() : looked.toImmutable();
        hoeSlot = player.getInventory().selectedSlot;
        on[APPLE] = false;
        on[CARROT] = false;
        delay = 0;
        return true;
    }

    private void stop(MinecraftClient mc, int module, String reason) {
        on[module] = false;
        if (module != TRIGGER) mc.interactionManager.cancelBlockBreaking();
        say(mc, NAMES[module] + ": " + reason);
    }

    private void say(MinecraftClient mc, String text) {
        if (mc.player != null) mc.player.sendMessage(Text.literal(text), true);
    }

    // ---------- Combat: hostile mobs only ----------
    private void triggerbot(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        if (!(mc.crosshairTarget instanceof EntityHitResult hit)) return;
        Entity target = hit.getEntity();
        if (!(target instanceof Monster) || !target.isAlive() || player.isUsingItem()) return;

        boolean canCrit = !player.isTouchingWater() && !player.isClimbing()
                && !player.hasVehicle() && !player.hasStatusEffect(StatusEffects.BLINDNESS)
                && !player.getAbilities().flying;
        if (canCrit && player.isOnGround()) {
            mc.options.jumpKey.setPressed(true);
            jumping = true;
            return;
        }
        if (player.getAttackCooldownProgress(0.5f) < 0.95f) return;
        if (canCrit && player.fallDistance <= 0) return; // wait until falling
        if (player.isSprinting()) { player.setSprinting(false); return; }
        mc.interactionManager.attackEntity(player, target);
        player.swingHand(Hand.MAIN_HAND);
    }

    // ---------- PvE: carrots ----------
    private void carrotTick(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        BlockPos till = null, empty = null, young = null;
        for (BlockPos p : BlockPos.iterate(spot.add(-1, 0, -1), spot.add(1, 0, 1))) {
            if (player.getEyePos().distanceTo(Vec3d.ofCenter(p)) > player.getBlockInteractionRange()) continue;
            BlockState soil = mc.world.getBlockState(p);
            BlockState crop = mc.world.getBlockState(p.up());
            if (crop.isOf(Blocks.CARROTS)) {
                if (((CropBlock) crop.getBlock()).isMature(crop)) {
                    lookAt(player, Vec3d.ofBottomCenter(p.up()).add(0, 0.2, 0));
                    mc.interactionManager.attackBlock(p.up(), Direction.UP);
                    player.swingHand(Hand.MAIN_HAND);
                    delay = 4;
                    return;
                }
                young = p.toImmutable();
            } else if (crop.isAir()) {
                if (soil.isOf(Blocks.FARMLAND)) empty = p.toImmutable();
                else if (soil.isIn(BlockTags.DIRT)) till = p.toImmutable();
            }
        }
        if (till != null) {
            use(mc, till, Hand.MAIN_HAND);
        } else if (empty != null) {
            if (!selectItem(player, Items.CARROT)) { stop(mc, CARROT, "нет моркови в хотбаре"); return; }
            use(mc, empty, Hand.MAIN_HAND);
        } else if (young != null) {
            if (!player.getOffHandStack().isOf(Items.BONE_MEAL)) { stop(mc, CARROT, "кончилась костная мука"); return; }
            use(mc, young.up(), Hand.OFF_HAND);
        }
        delay = 5;
    }

    // ---------- PvE: apples ----------
    private void appleTick(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        BlockState state = mc.world.getBlockState(spot);
        if (state.isAir()) {
            if (!selectItem(player, Items.OAK_SAPLING)) { stop(mc, APPLE, "нет саженцев в хотбаре"); return; }
            use(mc, spot.down(), Hand.MAIN_HAND);
            delay = 6;
            return;
        }
        if (state.isOf(Blocks.OAK_SAPLING)) {
            if (!player.getOffHandStack().isOf(Items.BONE_MEAL)) { stop(mc, APPLE, "кончилась костная мука"); return; }
            use(mc, spot, Hand.OFF_HAND);
            delay = 5;
            return;
        }
        Vec3d eye = player.getEyePos();
        List<BlockPos> targets = new ArrayList<>();
        for (BlockPos p : BlockPos.iterate(spot.add(-3, 0, -3), spot.add(3, 8, 3))) {
            if (isTree(mc.world.getBlockState(p))
                    && eye.distanceTo(Vec3d.ofCenter(p)) <= player.getBlockInteractionRange()) {
                targets.add(p.toImmutable());
            }
        }
        targets.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
        for (BlockPos p : targets) {
            BlockHitResult hit = mc.world.raycast(new RaycastContext(eye, Vec3d.ofCenter(p),
                    RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player));
            if (hit.getType() != HitResult.Type.BLOCK) continue;
            if (!isTree(mc.world.getBlockState(hit.getBlockPos()))) continue;
            lookAt(player, hit.getPos());
            mc.interactionManager.updateBlockBreakingProgress(hit.getBlockPos(), hit.getSide());
            player.swingHand(Hand.MAIN_HAND);
            return;
        }
        delay = 20;
    }

    private boolean isTree(BlockState state) {
        return state.isOf(Blocks.OAK_LEAVES) || state.isOf(Blocks.OAK_LOG);
    }

    private boolean selectItem(ClientPlayerEntity player, Item item) {
        for (int slot = 0; slot < 9; slot++) {
            if (player.getInventory().getStack(slot).isOf(item)) {
                player.getInventory().selectedSlot = slot;
                return true;
            }
        }
        return false;
    }

    // right-click the top of a block
    private void use(MinecraftClient mc, BlockPos pos, Hand hand) {
        Vec3d point = Vec3d.ofCenter(pos).add(0, mc.world.getBlockState(pos).isIn(BlockTags.CROPS) ? -0.3 : 0.45, 0);
        lookAt(mc.player, point);
        mc.interactionManager.interactBlock(mc.player, hand,
                new BlockHitResult(point, Direction.UP, pos, false));
        mc.player.swingHand(hand);
    }

    private void lookAt(ClientPlayerEntity player, Vec3d target) {
        Vec3d d = target.subtract(player.getEyePos());
        double flat = Math.sqrt(d.x * d.x + d.z * d.z);
        player.setYaw((float) Math.toDegrees(Math.atan2(d.z, d.x)) - 90f);
        player.setPitch((float) -Math.toDegrees(Math.atan2(d.y, flat)));
    }

    // ---------- Saved key binds ----------
    private Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("applefarm.properties");
    }

    private void loadKeys() {
        if (!Files.exists(configFile())) return;
        try (InputStream in = Files.newInputStream(configFile())) {
            Properties props = new Properties();
            props.load(in);
            for (int i = 0; i < keys.length; i++) {
                keys[i] = Integer.parseInt(props.getProperty(NAMES[i], String.valueOf(keys[i])));
            }
        } catch (Exception e) {
            System.err.println("applefarm: cannot read config: " + e);
        }
    }

    private void saveKeys() {
        try (OutputStream out = Files.newOutputStream(configFile())) {
            Properties props = new Properties();
            for (int i = 0; i < keys.length; i++) props.setProperty(NAMES[i], String.valueOf(keys[i]));
            props.store(out, "key binds");
        } catch (Exception e) {
            System.err.println("applefarm: cannot save config: " + e);
        }
    }

    // ---------- GUI ----------
    private class Menu extends Screen {
        private boolean combat;
        private int binding = -1;

        Menu() {
            super(Text.literal("DropDlc"));
        }

        @Override
        protected void init() {
            int x = width / 2 - 110;
            int y = height / 2 - 40;
            addDrawableChild(ButtonWidget.builder(Text.literal(combat ? "PvE" : "[ PvE ]"),
                    b -> { combat = false; binding = -1; clearAndInit(); }).dimensions(x, y, 108, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal(combat ? "[ Combat ]" : "Combat"),
                    b -> { combat = true; binding = -1; clearAndInit(); }).dimensions(x + 112, y, 108, 20).build());

            int[] modules = combat ? new int[]{TRIGGER} : new int[]{APPLE, CARROT};
            int row = y + 30;
            for (int module : modules) {
                String label = NAMES[module] + (on[module] ? ": ВКЛ" : ": ВЫКЛ");
                addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> {
                    AppleFarm.this.toggle(client, module);
                    clearAndInit();
                }).dimensions(x, row, 130, 20).build());

                String key = binding == module ? "нажми..." : keys[module] < 0 ? "нет"
                        : InputUtil.fromKeyCode(keys[module], 0).getLocalizedText().getString();
                addDrawableChild(ButtonWidget.builder(Text.literal("Клавиша: " + key), b -> {
                    binding = module;
                    clearAndInit();
                }).dimensions(x + 134, row, 86, 20).build());
                row += 24;
            }
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (binding >= 0) {
                boolean clear = keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_DELETE
                        || keyCode == GLFW.GLFW_KEY_RIGHT_SHIFT;
                keys[binding] = clear ? -1 : keyCode;
                held[binding] = true; // do not toggle until released
                binding = -1;
                saveKeys();
                clearAndInit();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_RIGHT_SHIFT) { close(); return true; }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public void render(DrawContext context, int mouseX, int mouseY, float delta) {
            super.render(context, mouseX, mouseY, delta);
            context.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2 - 58, 0xFFFFFFFF);
        }

        @Override
        public boolean shouldPause() {
            return false;
        }
    }
}
