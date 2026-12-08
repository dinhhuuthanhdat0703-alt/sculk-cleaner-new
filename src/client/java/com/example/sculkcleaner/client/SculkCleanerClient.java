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

    private static final int SCULK_RADIUS = 8;
    private static final double SCULK_REACH_SQR = 64.0; // Tầm xa 8.0 block cho Sculk
    private static final int TREE_RADIUS = 5;
    private static final double TREE_REACH_SQR = 25.0;  // Tầm xa 5.0 block chuẩn server cho Gỗ & Lá

    private static final int MAX_SCULK_PER_TICK = 12;   // 240 khối Sculk/giây
    private static final int MAX_LEAVES_PER_TICK = 8;   // 160 khối Lá/giây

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

    private void registerAttempt(BlockPos pos, long now, int threshold, long cooldownMs) {
        int fails = failCounts.getOrDefault(pos, 0) + 1;
        if (fails >= threshold) {
            ignoredUntil.put(pos, now + cooldownMs);
            failCounts.remove(pos);
        } else {
            failCounts.put(pos, fails);
        }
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

        List<BlockPos> sculkTargets = new ArrayList<>();
        List<BlockPos> treeTargets = new ArrayList<>();
        int highestTreeY = Integer.MIN_VALUE;

        int scanRadius = isHoe ? SCULK_RADIUS : TREE_RADIUS;

        for (int x = -scanRadius; x <= scanRadius; x++) {
            for (int y = -scanRadius; y <= scanRadius; y++) {
                for (int z = -scanRadius; z <= scanRadius; z++) {
                    BlockPos pos = playerPos.offset(x, y, z);
                    if (ignoredUntil.containsKey(pos)) continue;

                    double dx = (pos.getX() + 0.5) - eyePos.x;
                    double dy = (pos.getY() + 0.5) - eyePos.y;
                    double dz = (pos.getZ() + 0.5) - eyePos.z;
                    double distSqr = dx * dx + dy * dy + dz * dz;

                    BlockState state = client.level.getBlockState(pos);

                    if (isAxe && state.is(BlockTags.LOGS)) {
                        if (distSqr <= TREE_REACH_SQR) {
                            treeTargets.add(pos);
                            if (pos.getY() > highestTreeY) {
                                highestTreeY = pos.getY();
                            }
                        }
                    } else if (isHoe && state.is(BlockTags.LEAVES)) {
                        if (distSqr <= TREE_REACH_SQR) {
                            treeTargets.add(pos);
                            if (pos.getY() > highestTreeY) {
                                highestTreeY = pos.getY();
                            }
                        }
                    } else if (isHoe && state.is(Blocks.SCULK)) {
                        if (distSqr <= SCULK_REACH_SQR) {
                            sculkTargets.add(pos);
                        }
                    } else {
                        failCounts.remove(pos);
                    }
                }
            }
        }

        // Sculk đào tỏa tròn xung quanh; Gỗ & Lá lấy tầng cao nhất trong tầm với để dọn từ trên xuống
        List<BlockPos> activeTargets = new ArrayList<>(sculkTargets);
        for (BlockPos pos : treeTargets) {
            if (pos.getY() == highestTreeY) {
                activeTargets.add(pos);
            }
        }

        if (activeTargets.isEmpty()) {
            resetBreakState();
            failCounts.clear();
            return;
        }

        activeTargets.sort(Comparator.comparingDouble(pos -> pos.distSqr(playerPos)));

        int sculkBroken = 0;
        int leavesBroken = 0;

        for (BlockPos targetPos : activeTargets) {
            BlockState state = client.level.getBlockState(targetPos);
            float speedPerTick = state.getDestroyProgress(client.player, client.level, targetPos);

            if (speedPerTick >= 1.0f) {
                boolean isSculk = state.is(Blocks.SCULK);
                if (isSculk && sculkBroken >= MAX_SCULK_PER_TICK) continue;
                if (!isSculk && leavesBroken >= MAX_LEAVES_PER_TICK) continue;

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

                registerAttempt(targetPos, now, 4, 4000L);
                if (isSculk) {
                    sculkBroken++;
                } else {
                    leavesBroken++;
                }

                if (sculkBroken >= MAX_SCULK_PER_TICK && (leavesBroken >= MAX_LEAVES_PER_TICK || treeTargets.isEmpty())) {
                    break;
                }
            }
        }

        if (sculkBroken > 0 || leavesBroken > 0) {
            client.player.swing(InteractionHand.MAIN_HAND);
            resetBreakState();
            return;
        }

        // Đào tuần tự tốc độ tối đa cho Gỗ (hoặc Lá khi dùng cuốc cấp thấp)
        BlockPos targetPos = activeTargets.get(0);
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
            // Nếu sau 1 chu kỳ đào đầy đủ mà khối vẫn không vỡ (ngoài tầm server), bỏ qua ngay 5 giây
            registerAttempt(targetPos, now, 1, 5000L);
            resetBreakState();

            if (activeTargets.size() > 1) {
                BlockPos nextPos = activeTargets.get(1);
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
