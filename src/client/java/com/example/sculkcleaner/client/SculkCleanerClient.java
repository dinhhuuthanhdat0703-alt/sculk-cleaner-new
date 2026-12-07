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
    private static final int RADIUS = 8;
    private static final double MAX_REACH_SQR = 64.0; // Tầm xa 8.0 block tính từ tầm mắt
    private static final int MAX_SCULK_PER_TICK = 12; // Nhanh gấp 1.5 lần trước đây (240 block/giây)
    private static final int MAX_LEAVES_PER_TICK = 8; // Giữ nguyên tốc độ phá lá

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

    private void registerAttempt(BlockPos pos, long now, int threshold) {
        int fails = failCounts.getOrDefault(pos, 0) + 1;
        if (fails >= threshold) {
            ignoredUntil.put(pos, now + 2000L);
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
                    if (isAxe && state.is(BlockTags.LOGS)) {
                        treeTargets.add(pos);
                        if (pos.getY() > highestTreeY) {
                            highestTreeY = pos.getY();
                        }
                    } else if (isHoe && state.is(BlockTags.LEAVES)) {
                        treeTargets.add(pos);
                        if (pos.getY() > highestTreeY) {
                            highestTreeY = pos.getY();
                        }
                    } else if (isHoe && state.is(Blocks.SCULK)) {
                        sculkTargets.add(pos);
                    } else {
                        failCounts.remove(pos);
                    }
                }
            }
        }

        // Sculk đào tỏa tròn xung quanh người chơi; Gỗ và Lá chỉ lấy tầng cao nhất để đào từ trên xuống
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

                registerAttempt(targetPos, now, 5);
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

        // Chế độ đào tuần tự cho các block không vỡ 1 hit (như gỗ hoặc cuốc cấp thấp)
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
            registerAttempt(targetPos, now, 3);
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
