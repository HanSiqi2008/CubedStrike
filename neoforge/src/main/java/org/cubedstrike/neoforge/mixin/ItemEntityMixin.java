// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.mixin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.item.ItemEntity;
import org.cubedstrike.neoforge.ItemDestroyHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Captures dropped {@link ItemEntity} destruction by damage (fire, lava, explosion,
 * cactus, etc.) along with its exact {@link DamageSource}.
 */
@Mixin(ItemEntity.class)
public abstract class ItemEntityMixin {

    @Inject(
            method = "hurt",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/item/ItemEntity;discard()V"
            ),
            require = 1
    )
    private void cubedstrike$onItemDestroyed(
            final DamageSource source,
            final float amount,
            final CallbackInfoReturnable<Boolean> cir
    ) {
        final ItemEntity self = (ItemEntity) (Object) this;
        if (!self.level().isClientSide()) {
            ItemDestroyHook.onDestroyed(self, source);
        }
    }
}
