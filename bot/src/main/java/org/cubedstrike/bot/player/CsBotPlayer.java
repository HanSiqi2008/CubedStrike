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
    private float miningProgress;
    private Vec3 lastMovementCheckPos = Vec3.ZERO;
    private Vec3 progressWindowAnchor = Vec3.ZERO;
    private int progressWindowTicks;
    private int stuckTicks;
    private int lastHurtTick = -1000;
    private java.util.UUID lastHurtAttackerId;
    private Vec3 lastHurtSourcePos;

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

    public int lastHurtTick() {
        return this.lastHurtTick;
    }

    public java.util.UUID lastHurtAttackerId() {
        return this.lastHurtAttackerId;
    }

    public Vec3 lastHurtSourcePos() {
        return this.lastHurtSourcePos;
    }

    @Override
    public boolean hurt(
            final net.minecraft.world.damagesource.DamageSource source,
            final float amount
    ) {
        final boolean hurt = super.hurt(source, amount);
        if (hurt && source != null) {
            this.lastHurtTick = this.tickCount;
            final net.minecraft.world.entity.Entity attacker = source.getEntity();
            if (attacker != null && attacker != this) {
                this.lastHurtAttackerId = attacker.getUUID();
                this.lastHurtSourcePos = attacker.position();
            } else if (source.getSourcePosition() != null) {
                this.lastHurtSourcePos = source.getSourcePosition();
            }
        }
        return hurt;
    }

    public void resetStuckTicks() {
        this.stuckTicks = 0;
        this.lastMovementCheckPos = this.position();
        this.progressWindowAnchor = this.position();
        this.progressWindowTicks = 0;
    }

    public boolean isMiningBlock() {
        return this.activeMiningPos != null;
    }

    public float miningProgress() {
        return this.miningProgress;
    }

    public void selectHotbarSlot(final int slot) {
        if (slot >= 0 && slot < 9 && this.getInventory().selected != slot) {
            this.getInventory().selected = slot;
        }
    }

    /**
     * Begins or continues mining a block (used by CT bots to defuse planted C4 obsidian).
     * Mirrors vanilla client mining protocol: sends START_DESTROY_BLOCK, accumulates
     * {@link net.minecraft.world.level.block.state.BlockState#getDestroyProgress} per tick,
     * and sends STOP_DESTROY_BLOCK once progress reaches 1.0f so the server actually breaks it.
     */
    public void tickMineBlock(final BlockPos pos) {
        if (pos == null) {
            this.abortMining();
            return;
        }
        final net.minecraft.world.level.block.state.BlockState state =
                this.level().getBlockState(pos);
        if (state.isAir()) {
            this.activeMiningPos = null;
            this.miningTicks = 0;
            this.miningProgress = 0.0f;
            return;
        }
        if (!pos.equals(this.activeMiningPos)) {
            this.abortMining();
            this.activeMiningPos = pos.immutable();
            this.miningTicks = 0;
            this.miningProgress = 0.0f;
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
            this.miningProgress += state.getDestroyProgress(this, this.level(), this.activeMiningPos);
            if (this.miningTicks % 4 == 0) {
                this.swing(InteractionHand.MAIN_HAND);
            }
            if (this.miningProgress >= 1.0f) {
                this.gameMode.handleBlockBreakAction(
                        this.activeMiningPos,
                        ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                        Direction.UP,
                        this.level().getMaxBuildHeight(),
                        0
                );
                if (this.level().getBlockState(this.activeMiningPos).isAir()) {
                    this.activeMiningPos = null;
                    this.miningTicks = 0;
                    this.miningProgress = 0.0f;
                }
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
            this.miningProgress = 0.0f;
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

    /**
     * Releases the currently used main-hand item (triggering {@code Item#releaseUsing},
     * used for throwing LRTactical grenades/flashes/smokes/molotovs).
     */
    public void releaseMainHandItem() {
        if (this.isUsingItem()) {
            this.releaseUsingItem();
        }
    }

    @Override
    public void tick() {
        if (this.server != null && !this.server.tickRateManager().runsNormally()) {
            return;
        }
        super.tick();
        if (this.isRemoved()) {
            return;
        }
        // Vanilla ServerPlayer sets isChangingDimension=true on cross-dimension teleports
        // and only clears it when the client sends ServerboundMovePlayerPacket. Because
        // ServerPlayer#isInvulnerableTo returns true while isChangingDimension() is set,
        // a fake player without a client would become permanently invulnerable after
        // entering an arena dimension unless we clear it here.
        if (this.isChangingDimension()) {
            this.hasChangedDimension();
        }
        // Apply virtual inputs BEFORE doTick() so LivingEntity#aiStep() (invoked inside doTick())
        // executes travel(), jumpFromGround(), gravity, collisions, and pushEntities() ONCE per tick
        // at exact vanilla player speed.
        final double prevX = this.getX();
        final double prevY = this.getY();
        final double prevZ = this.getZ();
        this.applyBotInputs();
        this.doTick();
        if (!this.isAlive()) {
            return;
        }
        // Vanilla ServerPlayer overrides checkFallDamage() to a no-op and instead relies on
        // ServerGamePacketListenerImpl#handleMovePlayer calling doCheckFallDamage(). Because
        // fake players have no client sending move packets, drive doCheckFallDamage() here.
        if (this.frozen || this.gameMode.getGameModeForPlayer() == GameType.SPECTATOR) {
            this.resetFallDistance();
        } else {
            final double moveDx = this.getX() - prevX;
            final double moveDy = this.getY() - prevY;
            final double moveDz = this.getZ() - prevZ;
            if (Math.abs(moveDy) > 10.0d || Math.abs(moveDx) > 10.0d || Math.abs(moveDz) > 10.0d) {
                this.resetFallDistance();
            } else {
                this.doCheckFallDamage(moveDx, moveDy, moveDz, this.onGround());
            }
        }
        if (!this.isAlive()) {
            return;
        }
        this.postPhysicsUpdate();
    }

    private void applyBotInputs() {
        // Apply rotation from AI controller.
        this.setYRot(Mth.wrapDegrees(this.input.yaw));
        this.setXRot(Mth.clamp(this.input.pitch, -89.0f, 89.0f));
        this.setYHeadRot(this.getYRot());
        this.yBodyRot = this.getYRot();

        // Spectators or frozen bots (PREPARE phase) do not step ground movement.
        if (this.frozen || this.gameMode.getGameModeForPlayer() == GameType.SPECTATOR) {
            this.zza = 0.0f;
            this.xxa = 0.0f;
            this.jumping = false;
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

        if (this.jumpCooldownTicks > 0) {
            this.jumpCooldownTicks--;
        }
        // While on a ladder/vine or in water, vanilla LivingEntity climbs/swims upward whenever
        // jumping is held, even while airborne (not onGround).
        if (this.input.jumping && (this.onClimbable() || this.isInWater() || this.isInLava())) {
            this.jumping = true;
        } else if (this.input.jumping && this.onGround() && this.jumpCooldownTicks == 0) {
            this.jumping = true;
            this.jumpCooldownTicks = 3;
        } else {
            this.jumping = false;
        }
    }

    private void postPhysicsUpdate() {
        if (this.frozen || this.gameMode.getGameModeForPlayer() == GameType.SPECTATOR) {
            return;
        }
        // Break exact-coordinate deadlocks (vanilla Entity#push ignores pairs with delta < 0.01).
        this.separateExactOverlaps();

        // Track stuck state when movement is requested:
        // 1. Only include vertical (Y) progress while climbing a ladder; otherwise jumping in
        //    place against a wall/corner would reset stuckTicks every jump and trap the bot forever.
        // 2. Also track 20-tick net displacement to catch oscillation / corner-rubbing deadlocks.
        final boolean wantsMove = Math.abs(this.zza) > 0.05f || Math.abs(this.xxa) > 0.05f
                || (this.onClimbable() && this.jumping);
        if (wantsMove) {
            final double dx = this.getX() - this.lastMovementCheckPos.x;
            final double dy = this.onClimbable() ? (this.getY() - this.lastMovementCheckPos.y) : 0.0d;
            final double dz = this.getZ() - this.lastMovementCheckPos.z;
            if ((dx * dx + dy * dy + dz * dz) < 0.0025d) {
                this.stuckTicks++;
            } else {
                this.stuckTicks = Math.max(0, this.stuckTicks - 1);
                this.lastMovementCheckPos = this.position();
            }
            this.progressWindowTicks++;
            if (this.progressWindowTicks >= 20) {
                final double wdx = this.getX() - this.progressWindowAnchor.x;
                final double wdy = this.onClimbable() ? (this.getY() - this.progressWindowAnchor.y) : 0.0d;
                final double wdz = this.getZ() - this.progressWindowAnchor.z;
                if ((wdx * wdx + wdy * wdy + wdz * wdz) < 0.30d) {
                    this.stuckTicks = Math.max(this.stuckTicks, 18);
                }
                this.progressWindowAnchor = this.position();
                this.progressWindowTicks = 0;
            }
        } else {
            this.stuckTicks = 0;
            this.lastMovementCheckPos = this.position();
            this.progressWindowAnchor = this.position();
            this.progressWindowTicks = 0;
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
