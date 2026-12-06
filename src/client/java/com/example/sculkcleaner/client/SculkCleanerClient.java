package com.example.sculkcleaner.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

public class SculkCleanerClient implements ClientModInitializer {
    private static KeyMapping toggleKey;
    private static boolean enabled = false;
    private static final int RADIUS = 4;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.sculkcleaner.toggle",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_K,
                "category.sculkcleaner"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.consumeClick()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.displayClientMessage(
                            Component.literal("Sculk Cleaner: " + (enabled ? "§aBAT" : "§cTAT")),
                            true
                    );
                }
            }

            if (enabled && client.player != null && client.level != null) {
                runCleaner(client);
            }
        });
    }

    private void runCleaner(Minecraft client) {
        if (client.getConnection() == null) return;

        Item heldItem = client.player.getMainHandItem().getItem();
        if (!(heldItem instanceof HoeItem || heldItem instanceof PickaxeItem)) {
            return;
        }

        BlockPos playerPos = client.player.blockPosition();
        int brokenThisTick = 0;
        int maxBlocksPerTick = 3;

        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int y = -RADIUS; y <= RADIUS; y++) {
                for (int z = -RADIUS; z <= RADIUS; z++) {
                    if (brokenThisTick >= maxBlocksPerTick) return;

                    BlockPos targetPos = playerPos.offset(x, y, z);
                    Block block = client.level.getBlockState(targetPos).getBlock();

                    if (isSculkBlock(block)) {
                        client.getConnection().send(new ServerboundPlayerActionPacket(
                                ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                                targetPos,
                                Direction.UP
                        ));
                        client.getConnection().send(new ServerboundPlayerActionPacket(
                                ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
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
