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
import java.util.List;

public class SculkCleanerClient implements ClientModInitializer {
    private static KeyMapping toggleKey;
    private static boolean enabled = false;

    private static final int RADIUS = 6;                      // Phạm vi hiện tại cho Lá & Sculk
    private static final int WOOD_RADIUS = 6;                 // Bán kính ngang (X, Z) cho Gỗ (đổi thành 3 nếu muốn đúng ô 6x6)
    private static final double MAX_REACH_SQR = 36.0;         // Tầm xa 6.0 block tính từ tầm mắt
    private static final int MAX_INSTA_BLOCKS_PER_TICK = 16;  // Tốc độ Lá & Sculk (320 block/giây)
    private static final float BREAK_SPEED_MULTIPLIER = 2.0f; // Tốc độ chặt Gỗ nhân đôi

    private static BlockPos currentTarget = null;
    private static float breakProgress = 0.0f;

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

        BlockPos playerPos = client.player.blockPosition();
        Vec3 eyePos = client.player.getEyePosition();
        List<BlockPos> targets;

        if (isAxe) {
            List<BlockPos> upperOrSameLogs = new ArrayList<>();
            List<BlockPos> lowerLogs = new ArrayList<>();

            for (int x = -WOOD_RADIUS; x <= WOOD_RADIUS; x++) {
                for (int y = -RADIUS; y <= RADIUS; y++) {
                    for (int z = -WOOD_RADIUS; z <= WOOD_RADIUS; z++) {
                        BlockPos pos = playerPos.offset(x, y, z);

                        double dx = (pos.getX() + 0.5) - eyePos.x;
                        double dy = (pos.getY() + 0.5) - eyePos.y;
                        double dz = (pos.getZ() + 0.5) - eyePos.z;
                        if (dx * dx + dy * dy + dz * dz > MAX_REACH_SQR) continue;

                        BlockState state = client.level.getBlockState(pos);
                        if (state.is(BlockTags.LOGS)) {
                            if (pos.getY() >= playerPos.getY()) {
                                upperOrSameLogs.add(pos);
                            } else {
                                lowerLogs.add(pos);
                            }
                        }
                    }
                }
            }

            // Đào hết gỗ ngang chân và trên nhân vật trước, hết sạch mới đào xuống dưới
            if (!upperOrSameLogs.isEmpty()) {
                upperOrSameLogs.sort(Comparator.comparingDouble(pos -> pos.distSqr(playerPos)));
                targets = upperOrSameLogs;
            } else {
                lowerLogs.sort(Comparator
                        .comparingInt((BlockPos pos) -> pos.getY()).reversed()
                        .thenComparingDouble(pos -> pos.distSqr(playerPos)));
                targets = lowerLogs;
            }
        } else {
            // Giữ nguyên hoàn toàn khả năng đào Lá và Sculk khi cầm Cuốc
            targets = new ArrayList<>();
            for (int x = -RADIUS; x <= RADIUS; x++) {
                for (int y = -RADIUS; y <= RADIUS; y++) {
                    for (int z = -RADIUS; z <= RADIUS; z++) {
                        BlockPos pos = playerPos.offset(x, y, z);

                        double dx = (pos.getX() + 0.5) - eyePos.x;
                        double dy = (pos.getY() + 0.5) - eyePos.y;
                        double dz = (pos.getZ() + 0.5) - eyePos.z;
                        if (dx * dx + dy * dy + dz * dz > MAX_REACH_SQR) continue;

                        BlockState state = client.level.getBlockState(pos);
                        if (state.is(BlockTags.LEAVES) || state.is(Blocks.SCULK)) {
                            targets.add(pos);
                        }
                    }
                }
            }
            targets.sort(Comparator.comparingDouble(pos -> pos.distSqr(playerPos)));
        }

        if (targets.isEmpty()) {
            resetBreakState();
            return;
        }

        // Phá tức thì tốc độ tối đa (16 block/tick) cho Lá và Sculk
        int instaBroken = 0;
        for (BlockPos targetPos : targets) {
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

        // Chặt gỗ (hoặc đào bằng cuốc cấp thấp) với tốc độ nhân đôi
        BlockPos targetPos = targets.get(0);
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

        breakProgress += speedPerTick * BREAK_SPEED_MULTIPLIER;
        client.player.swing(InteractionHand.MAIN_HAND);

        if (breakProgress >= 1.0f) {
            client.getConnection().send(new ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                    targetPos,
                    Direction.UP
            ));
            resetBreakState();

            if (targets.size() > 1) {
                BlockPos nextPos = targets.get(1);
                currentTarget = nextPos;
                breakProgress = 0.0f;
                client.getConnection().send(new ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                        nextPos,
                        Direction.UP
                ));
            }
        }
    }
}
