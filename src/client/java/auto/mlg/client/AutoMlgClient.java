package auto.mlg.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.fluid.FluidState;
import net.minecraft.fluid.Fluids;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import org.lwjgl.glfw.GLFW;

public class AutoMlgClient implements ClientModInitializer {
    public static final KeyBinding.Category AUTO_MLG_CATEGORY = KeyBinding.Category.create(Identifier.of("auto-mlg", "main"));
    private static KeyBinding toggleKey;
    private static boolean enabled = true;
    private static int originalSlot = -1;
    private static int swappedSlot = -1;
    private static boolean waitingToRestore = false;
    private static int restoreDelayTicks = 0;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.auto-mlg.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_G,
                AUTO_MLG_CATEGORY
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.wasPressed()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.sendMessage(Text.literal("Auto-MLG: " + (enabled ? "§aON" : "§cOFF")), true);
                }
            }

            if (client.player == null || client.world == null) return;
            if (!enabled) return;

            // 1. Fall Detection
            if (client.player.fallDistance > 3.0f) { 
                client.player.setPitch(90.0f); 

                if (!waitingToRestore) {
                    int ping = 0;
                    if (client.getNetworkHandler() != null) {
                        PlayerListEntry entry = client.getNetworkHandler().getPlayerListEntry(client.player.getUuid());
                        if (entry != null) ping = entry.getLatency();
                    }

                    Vec3d playerPos = new Vec3d(client.player.getX(), client.player.getY(), client.player.getZ());
                    BlockHitResult hit = client.world.raycast(new RaycastContext(
                            playerPos, playerPos.add(0, -6.0, 0),
                            RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, client.player
                    ));
                    
                    if (hit != null && (playerPos.y - hit.getPos().y) <= 2.2 + (Math.abs(client.player.getVelocity().y) * (ping / 1000.0))) {
                        performMlg(client, hit);
                    }
                }
            }

            // 2. Recovery (Scoop at 0.5s)
            if (waitingToRestore) {
                if (client.player.fallDistance == 0.0f || client.player.isTouchingWater()) {
                    restoreDelayTicks++;

                    // At tick 10 (0.5s), perform the scoop
                    if (restoreDelayTicks == 10) {
                        boolean isNether = client.world.getRegistryKey() == World.NETHER;

                        int bucketSlot = -1;
                        if (isNether) {
                            for (int i = 0; i < 9; i++) {
                                var stack = client.player.getInventory().getStack(i);
                                if (stack.isOf(Items.POWDER_SNOW_BUCKET)) {
                                    bucketSlot = i;
                                    break;
                                }
                            }
                        } else {
                            for (int i = 0; i < 9; i++) {
                                var stack = client.player.getInventory().getStack(i);
                                if (stack.isOf(Items.WATER_BUCKET)) {
                                    bucketSlot = i;
                                    break;
                                }
                            }
                            if (bucketSlot == -1) {
                                for (int i = 0; i < 9; i++) {
                                    var stack = client.player.getInventory().getStack(i);
                                    if (stack.isOf(Items.POWDER_SNOW_BUCKET)) {
                                        bucketSlot = i;
                                        break;
                                    }
                                }
                            }
                        }

                        if (bucketSlot != -1) {
                            client.player.getInventory().setSelectedSlot(bucketSlot);
                        }

                        BlockPos pPos = client.player.getBlockPos();
                        BlockPos targetPos = null;

                        // High-precision 3x3x3 scan: Nether picks up Powder Snow only; otherwise prefer still water then Powder Snow.
                        for (BlockPos pos : BlockPos.iterate(pPos.add(-1, -1, -1), pPos.add(1, 1, 1))) {
                            if (!isNether) {
                                FluidState fs = client.world.getFluidState(pos);
                                if (fs.isStill() && fs.getFluid() == Fluids.WATER) {
                                    targetPos = pos.toImmutable();
                                    break;
                                }
                            }

                            if (client.world.getBlockState(pos).isOf(Blocks.POWDER_SNOW)) {
                                targetPos = pos.toImmutable();
                                if (isNether) {
                                    break;
                                }
                                // If not Nether, we only select Powder Snow if no still water was found first.
                            }
                        }

                        if (targetPos != null) {
                            BlockHitResult pickupHit = new BlockHitResult(
                                    new Vec3d(targetPos.getX() + 0.5, targetPos.getY() + 0.5, targetPos.getZ() + 0.5),
                                    Direction.UP,
                                    targetPos,
                                    false
                            );

                            client.interactionManager.interactItem(client.player, Hand.MAIN_HAND);
                            client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, pickupHit);
                            client.player.swingHand(Hand.MAIN_HAND);
                        }
                    }

                    // Reset at tick 25
                    if (restoreDelayTicks > 25) {
                        if (swappedSlot != -1) {
                            client.interactionManager.clickSlot(client.player.playerScreenHandler.syncId, swappedSlot, client.player.getInventory().getSelectedSlot(), SlotActionType.SWAP, client.player);
                            swappedSlot = -1;
                        } else if (originalSlot != -1) {
                            client.player.getInventory().setSelectedSlot(originalSlot);
                        }
                        originalSlot = -1;
                        waitingToRestore = false;
                        restoreDelayTicks = 0;
                    }
                }
            }
        });
    }

    private void performMlg(MinecraftClient client, BlockHitResult hit) {
        ClientPlayerEntity player = client.player;
        int mlgSlot = -1;

        boolean isNether = client.world != null && client.world.getRegistryKey() == World.NETHER;

        if (isNether) {
            for (int i = 0; i < 36; i++) {
                if (player.getInventory().getStack(i).isOf(Items.POWDER_SNOW_BUCKET)) {
                    mlgSlot = i;
                    break;
                }
            }
        } else {
            for (int i = 0; i < 36; i++) {
                if (player.getInventory().getStack(i).isOf(Items.WATER_BUCKET)) {
                    mlgSlot = i;
                    break;
                }
            }
            if (mlgSlot == -1) {
                for (int i = 0; i < 36; i++) {
                    if (player.getInventory().getStack(i).isOf(Items.POWDER_SNOW_BUCKET)) {
                        mlgSlot = i;
                        break;
                    }
                }
            }
        }

        if (mlgSlot != -1) {
            originalSlot = player.getInventory().getSelectedSlot();
            waitingToRestore = true;
            restoreDelayTicks = 0;

            if (mlgSlot > 8) {
                swappedSlot = mlgSlot;
                client.interactionManager.clickSlot(player.playerScreenHandler.syncId, mlgSlot, originalSlot, SlotActionType.SWAP, player);
            } else {
                player.getInventory().setSelectedSlot(mlgSlot);
                swappedSlot = -1;
            }

            // Placement
            client.interactionManager.interactItem(player, Hand.MAIN_HAND);
            client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
            player.swingHand(Hand.MAIN_HAND);
        }
    }
}