// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.mixin;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Restores vanilla 1.21 {@code minecraft:max_stack_size} component behavior on
 * LRTactical's {@code ThrowableItem}, whose 1.20.1-style {@code getMaxStackSize}
 * override otherwise ignores {@link DataComponents#MAX_STACK_SIZE}.
 *
 * <p>Note: {@code ThrowableItem} constructs its prototype with {@code stacksTo(1)},
 * so writing {@code minecraft:max_stack_size=1} matches the prototype default and
 * is normalized out of {@code getComponentsPatch()}. Reading the effective
 * {@link DataComponents#MAX_STACK_SIZE} directly honors both explicit {@code =1}
 * and any higher explicit value (e.g. {@code =2}, {@code =3}).</p>
 */
@Pseudo
@Mixin(targets = "me.xjqsh.lrtactical.item.ThrowableItem", remap = false)
public abstract class LrtacticalThrowableItemMixin {

    @Inject(
            method = "getMaxStackSize(Lnet/minecraft/world/item/ItemStack;)I",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void cubedstrike$respectExplicitMaxStackSize(
            final ItemStack stack,
            final CallbackInfoReturnable<Integer> cir
    ) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        cir.setReturnValue(Math.max(1, stack.getOrDefault(DataComponents.MAX_STACK_SIZE, 1)));
    }
}
