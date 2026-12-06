package com.example.sculkcleaner;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.HoeItem;
import net.minecraft.item.Item;
import net.minecraft.item.PickaxeItem;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.lwjgl.glfw.GLFW;

public class SculkCleanerClient implements ClientModInitializer {
    private static KeyBinding toggleKey;
    private static boolean enabled = false;
    private static final int RADIUS = 4;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.sculkcleaner.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_K,
                "category.sculkcleaner"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.wasPressed()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.sendMessage(
                        Text.literal("Sculk Cleaner: " + (enabled ? "§aBAT" : "§cTAT")),
                        true
                    );
                }
            }

            if (enabled && client.player != null && client.world != null) {
                runCleaner(client);
            }
        });
    }

    private void runCleaner(MinecraftClient client) {
        if (client.getNetworkHandler() == null) return;

        Item heldItem = client.player.getMainHandStack().getItem();
        if (!(heldItem instanceof HoeItem || heldItem instanceof PickaxeItem)) {
            return;
        }

        BlockPos playerPos = client.player.getBlockPos();
        int brokenThisTick = 0;
        int maxBlocksPerTick = 3;

        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int y = -RADIUS; y <= RADIUS; y++) {
                for (int z = -RADIUS; z <= RADIUS; z++) {
                    if (brokenThisTick >= maxBlocksPerTick) return;

                    BlockPos targetPos = playerPos.add(x, y, z);
                    Block block = client.world.getBlockState(targetPos).getBlock();

                    if (isSculkBlock(block)) {
                        client.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
                                PlayerActionC2SPacket.Action.START_DESTROY_BLOCK,
                                targetPos,
                                Direction.UP
                        ));
                        client.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
                                PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK,
                                targetPos,
                                Direction.UP
                        ));
                        brokenThisTick++;
                    }
                }
            }
        }
    }

    private boolean isSculkBlock(Block block) {
        return block == Blocks.SCULK ||
               block == Blocks.SCULK_VEIN ||
               block == Blocks.SCULK_CATALYST ||
               block == Blocks.SCULK_SENSOR ||
               block == Blocks.CALIBRATED_SCULK_SENSOR ||
               block == Blocks.SCULK_SHRIEKER;
    }
}