// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.player;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

/**
 * Server-side fake {@link ServerPlayer} that participates in CubedStrike matches natively
 * while executing player movement physics directly on the server.
 */
public final class CsBotPlayer extends ServerPlayer {
    private final BotInputState input = new BotInputState();
    private boolean frozen;
    private int jumpCooldownTicks;
    private BlockPos activeMiningPos;
    private int miningTicks;
    private Vec3 lastMovementCheckPos = Vec3.ZERO;
    private int stuckTicks;

    public CsBotPlayer(
            final MinecraftServer server,
            final ServerLevel level,
            final GameProfile profile
    ) {
        super(server, level, profile, ClientInformation.createDefault());
        this.input.yaw = this.getYRot();
        this.input.pitch = this.getXRot();
    }

    public BotInputState input() {
        return this.input;
    }

    public void setFrozen(final boolean frozen) {
        this.frozen = frozen;
        if (frozen) {
            this.input.resetMovement();
        }
    }

    public boolean isFrozen() {
        return this.frozen;
    }

    public int stuckTicks() {
        return this.stuckTicks;
    }

    public void resetStuckTicks() {
        this.stuckTicks = 0;
        this.lastMovementCheckPos = this.position();
    }

    public boolean isMiningBlock() {
        return this.activeMiningPos != null;
    }

    public void selectHotbarSlot(final int slot) {
        if (slot >= 0 && slot < 9 && this.getInventory().selected != slot) {
            this.getInventory().selected = slot;
        }
    }

    /**
     * Begins or continues mining a block (used by CT bots to defuse planted C4 obsidian).
     */
    public void tickMineBlock(final BlockPos pos) {
        if (pos == null) {
            this.abortMining();
            return;
        }
        if (!pos.equals(this.activeMiningPos)) {
            this.abortMining();
            this.activeMiningPos = pos.immutable();
            this.miningTicks = 0;
            this.gameMode.handleBlockBreakAction(
                    this.activeMiningPos,
                    ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                    Direction.UP,
                    this.level().getMaxBuildHeight(),
                    0
            );
            this.swing(InteractionHand.MAIN_HAND);
        } else {
            this.miningTicks++;
            if (this.miningTicks % 4 == 0) {
                this.swing(InteractionHand.MAIN_HAND);
            }
            // Complete break once block is gone or after sufficient progress ticks.
            if (this.level().getBlockState(this.activeMiningPos).isAir()) {
                this.activeMiningPos = null;
                this.miningTicks = 0;
            }
        }
    }

    public void abortMining() {
        if (this.activeMiningPos != null) {
            this.gameMode.handleBlockBreakAction(
                    this.activeMiningPos,
                    ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
                    Direction.UP,
                    this.level().getMaxBuildHeight(),
                    0
            );
            this.activeMiningPos = null;
            this.miningTicks = 0;
        }
    }

    /**
     * Uses the currently held main-hand item (e.g. start eating C4 golden apple or throw utility).
     */
    public void useMainHandItem() {
        final ItemStack stack = this.getMainHandItem();
        if (stack.isEmpty()) {
            return;
        }
        if (!this.isUsingItem()) {
            this.gameMode.useItem(this, this.serverLevel(), stack, InteractionHand.MAIN_HAND);
        }
    }

    public void stopUsingMainHandItem() {
        if (this.isUsingItem()) {
            this.stopUsingItem();
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (this.isRemoved()) {
            return;
        }
        // Drive ServerPlayer#doTick() every server tick (normally called by
        // ServerGamePacketListenerImpl#tick() for real TCP clients). This decrements
        // spawnInvulnerableTime, ticks TaCZ reload/aim/draw timers, item use (C4 eating),
        // hurt invulnerability frames, and potion effects.
        this.doTick();
        if (!this.isAlive()) {
            return;
        }
        this.stepBotPhysics();
    }

    private void stepBotPhysics() {
        // Apply rotation from AI controller.
        this.setYRot(Mth.wrapDegrees(this.input.yaw));
        this.setXRot(Mth.clamp(this.input.pitch, -89.0f, 89.0f));
        this.setYHeadRot(this.getYRot());
        this.yBodyRot = this.getYRot();

        // Spectators or frozen bots (PREPARE phase) do not step ground movement.
        if (this.frozen || this.gameMode.getGameModeForPlayer() == GameType.SPECTATOR) {
            this.zza = 0.0f;
            this.xxa = 0.0f;
            this.setSprinting(false);
            this.setShiftKeyDown(false);
            this.stuckTicks = 0;
            return;
        }

        final boolean sneaking = this.input.sneaking;
        final boolean wantsSprint = this.input.sprinting
                && !sneaking
                && this.input.forwardImpulse > 0.2f
                && !this.isUsingItem();

        this.setShiftKeyDown(sneaking);
        this.setSprinting(wantsSprint);

        float forward = Mth.clamp(this.input.forwardImpulse, -1.0f, 1.0f);
        float strafe = Mth.clamp(this.input.strafeImpulse, -1.0f, 1.0f);
        if (sneaking) {
            forward *= 0.3f;
            strafe *= 0.3f;
        } else if (this.isUsingItem()) {
            forward *= 0.2f;
            strafe *= 0.2f;
        }

        this.zza = forward;
        this.xxa = strafe;

        // Match player base movement speed attribute (0.10 walk, 0.13 sprint).
        final double attrSpeed = this.getAttributeValue(Attributes.MOVEMENT_SPEED);
        this.setSpeed((float) attrSpeed);

        if (this.jumpCooldownTicks > 0) {
            this.jumpCooldownTicks--;
        }
        if (this.input.jumping && this.onGround() && this.jumpCooldownTicks == 0) {
            this.jumpFromGround();
            this.jumpCooldownTicks = 10;
        }

        // Execute vanilla LivingEntity/Player physics (gravity, collisions, step-up, friction).
        this.travel(new Vec3(this.xxa, 0.0d, this.zza));

        // Apply vanilla entity-to-entity pushing and break exact-coordinate deadlocks
        // (vanilla Entity#push ignores pairs with horizontal delta < 0.01).
        this.pushEntities();
        this.separateExactOverlaps();

        // Track stuck state when movement is requested but horizontal progress stalls.
        final boolean wantsMove = Math.abs(forward) > 0.05f || Math.abs(strafe) > 0.05f;
        if (wantsMove) {
            final double dx = this.getX() - this.lastMovementCheckPos.x;
            final double dz = this.getZ() - this.lastMovementCheckPos.z;
            if ((dx * dx + dz * dz) < 0.0025d) {
                this.stuckTicks++;
            } else {
                this.stuckTicks = 0;
                this.lastMovementCheckPos = this.position();
            }
        } else {
            this.stuckTicks = 0;
            this.lastMovementCheckPos = this.position();
        }
    }

    private void separateExactOverlaps() {
        for (final net.minecraft.world.entity.Entity other : this.level().getEntities(
                this, this.getBoundingBox().inflate(0.05d),
                e -> e != this && e.isPushable() && e.isAlive())) {
            final double dx = this.getX() - other.getX();
            final double dz = this.getZ() - other.getZ();
            final double maxDelta = Math.max(Math.abs(dx), Math.abs(dz));
            if (maxDelta < 0.015d) {
                final double angle = (this.getUUID().getLeastSignificantBits() & 0xFF) * (Math.PI * 2.0d / 256.0d);
                this.push(Math.cos(angle) * 0.05d, 0.0d, Math.sin(angle) * 0.05d);
            }
        }
    }
}
