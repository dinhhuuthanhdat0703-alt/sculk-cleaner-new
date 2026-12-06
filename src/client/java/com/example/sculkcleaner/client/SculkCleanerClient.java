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
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SculkCleanerClient implements ClientModInitializer {
    private static KeyMapping toggleKey;
    private static boolean enabled = false;
    private static final int RADIUS = 5;
    private static final double MAX_REACH_SQR = 20.25; // 4.5 block tính từ tầm mắt (chuẩn giới hạn server 1.21.1)
    private static final int MAX_INSTA_BLOCKS_PER_TICK = 3; // 60 block/giây, tránh bị server chặn gói tin

    private static BlockPos currentTarget = null;
    private static float breakProgress = 0.0f;
    private static final Map<BlockPos, Integer> failCounts = new HashMap<>();
    private static final Map<BlockPos, Long> ignoredUntil = new HashMap<>();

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
                resetBreakState();
                failCounts.clear();
                ignoredUntil.clear();
                if (client.player != null) {
                    client.player.displayClientMessage(
                            Component.literal("Auto Miner: " + (enabled ? "§aBAT" : "§cTAT")),
                            true
                    );
                }
            }

            if (enabled && client.player != null && client.level != null) {
                runCleaner(client);
            } else {
                resetBreakState();
            }
        });
    }

    private void resetBreakState() {
        currentTarget = null;
        breakProgress = 0.0f;
    }

    private void runCleaner(Minecraft client) {
        if (client.getConnection() == null || client.player == null || client.level == null) return;

        Item heldItem = client.player.getMainHandItem().getItem();
        boolean isAxe = heldItem instanceof AxeItem;
        boolean isHoe = heldItem instanceof HoeItem;

        if (!isAxe && !isHoe) {
            resetBreakState();
            return;
        }

        long now = System.currentTimeMillis();
        ignoredUntil.entrySet().removeIf(entry -> now > entry.getValue());

        BlockPos playerPos = client.player.blockPosition();
        Vec3 eyePos = client.player.getEyePosition();
        List<BlockPos> allTargets = new ArrayList<>();
        int highestY = Integer.MIN_VALUE;

        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int y = -RADIUS; y <= RADIUS; y++) {
                for (int z = -RADIUS; z <= RADIUS; z++) {
                    BlockPos pos = playerPos.offset(x, y, z);
                    if (ignoredUntil.containsKey(pos)) continue;

                    double dx = (pos.getX() + 0.5) - eyePos.x;
                    double dy = (pos.getY() + 0.5) - eyePos.y;
                    double dz = (pos.getZ() + 0.5) - eyePos.z;
                    if (dx * dx + dy * dy + dz * dz > MAX_REACH_SQR) continue;

                    BlockState state = client.level.getBlockState(pos);
                    if (isValidTarget(state, isAxe, isHoe)) {
                        allTargets.add(pos);
                        if (pos.getY() > highestY) {
                            highestY = pos.getY();
                        }
                    } else {
                        failCounts.remove(pos);
                    }
                }
            }
        }

        if (allTargets.isEmpty()) {
            resetBreakState();
            failCounts.clear();
            return;
        }

        // Đào sạch toàn bộ khối ở tầng ngang cao nhất (highestY) trước khi xuống tầng dưới
        final int targetLayerY = highestY;
        List<BlockPos> layerTargets = new ArrayList<>();
        for (BlockPos pos : allTargets) {
            if (pos.getY() == targetLayerY) {
                layerTargets.add(pos);
            }
        }

        layerTargets.sort(Comparator.comparingDouble(pos -> pos.distSqr(playerPos)));

        int instaBroken = 0;
        for (BlockPos targetPos : layerTargets) {
            BlockState state = client.level.getBlockState(targetPos);
            float speedPerTick = state.getDestroyProgress(client.player, client.level, targetPos);

            if (speedPerTick >= 1.0f) {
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

                int fails = failCounts.getOrDefault(targetPos, 0) + 1;
                if (fails >= 4) {
                    ignoredUntil.put(targetPos, now + 3000L);
                    failCounts.remove(targetPos);
                } else {
                    failCounts.put(targetPos, fails);
                }

                instaBroken++;
                if (instaBroken >= MAX_INSTA_BLOCKS_PER_TICK) {
                    client.player.swing(InteractionHand.MAIN_HAND);
                    resetBreakState();
                    return;
                }
            }
        }

        if (instaBroken > 0) {
            client.player.swing(InteractionHand.MAIN_HAND);
            resetBreakState();
            return;
        }

        BlockPos targetPos = layerTargets.get(0);
        BlockState state = client.level.getBlockState(targetPos);
        float speedPerTick = state.getDestroyProgress(client.player, client.level, targetPos);

        if (speedPerTick <= 0.0f) {
            resetBreakState();
            return;
        }

        if (!targetPos.equals(currentTarget)) {
            currentTarget = targetPos;
            breakProgress = 0.0f;
            client.getConnection().send(new ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                    targetPos,
                    Direction.UP
            ));
        }

        breakProgress += speedPerTick;
        client.player.swing(InteractionHand.MAIN_HAND);

        if (breakProgress >= 1.0f) {
            client.getConnection().send(new ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                    targetPos,
                    Direction.UP
            ));
            resetBreakState();
        }
    }

    private boolean isValidTarget(BlockState state, boolean isAxe, boolean isHoe) {
        if (isAxe) {
            return state.is(BlockTags.LOGS);
        }
        if (isHoe) {
            return state.is(BlockTags.LEAVES) || state.is(Blocks.SCULK);
        }
        return false;
    }
}
