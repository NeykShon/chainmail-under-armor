package ru.neykshon.chainmailunderarmor.mixin;

import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.gamerules.GameRules;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import ru.neykshon.chainmailunderarmor.ChainmailUnderArmor;
import ru.neykshon.chainmailunderarmor.attachment.ChainmailAttachment;
import ru.neykshon.chainmailunderarmor.attachment.ModAttachments;
import ru.neykshon.chainmailunderarmor.util.ChainmailAttributes;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {

    /*
     * =====================================================================
     * БОНУС ЗАЩИТЫ ОТ КОЛЬЧУГИ — ПОСТ-ОБРАБОТКА УРОНА
     * =====================================================================
     *
     * По декомпилированному actuallyHurt():
     *
     *   protected void actuallyHurt(ServerLevel level, DamageSource source, float dmg) {
     *       if (!this.isInvulnerableTo(level, source)) {
     *           dmg = this.getDamageAfterArmorAbsorb(source, dmg);   // STORE #0
     *           dmg = this.getDamageAfterMagicAbsorb(source, dmg);   // STORE #1  ← наша точка
     *           float originalDamage = dmg;
     *           dmg = Math.max(dmg - this.getAbsorptionAmount(), 0.0F);
     *           ...
     *           this.setHealth(this.getHealth() - dmg);
     *       }
     *   }
     *
     * Именно после второй перезаписи dmg (после брони И зачарований,
     * но до absorption-сердец) урон соответствует формулировке из ТЗ
     * "урон, прошедший сквозь основную броню". Раньше здесь стоял
     * @At("HEAD") — это была ошибка: на HEAD dmg ещё СЫРОЙ, до какой-
     * либо обработки бронёй, поэтому ничего не срабатывало на
     * ожидаемом этапе (и вдобавок сигнатура была 2-параметрической,
     * без ServerLevel, которого тоже не было — отсюда и "не резолвится
     * метод hurt" на предыдущем шаге, когда я пытался цеплять внешний
     * метод по имени).
     *
     * @At(value = "STORE", ordinal = 1) — второе (считая с нуля)
     * присваивание переменной dmg в методе.
     */

    @Unique
    private DamageSource chainmailUnderArmor$currentDamageSource;

    @ModifyVariable(
            method = "actuallyHurt",
            at = @At(value = "STORE", ordinal = 1),
            argsOnly = true
    )
    private DamageSource chainmailUnderArmor$captureDamageSource(DamageSource source) {

        this.chainmailUnderArmor$currentDamageSource = source;

        // ВРЕМЕННО: подтверждает, что эта точка вообще достигается.
        // Уберите после диагностики.
        ChainmailUnderArmor.LOGGER.info(
                "[DEBUG] captureDamageSource fired, source={}", source
        );

        return source;
    }

    @ModifyVariable(
            method = "actuallyHurt",
            at = @At(value = "STORE", ordinal = 1)
    )
    private float chainmailUnderArmor$reduceDamageAfterArmor(float dmg) {

        LivingEntity entity = (LivingEntity) (Object) this;

        // ВРЕМЕННО. Уберите после диагностики.
        ChainmailUnderArmor.LOGGER.info(
                "[DEBUG] reduceDamageAfterArmor fired, entity={}, dmg={}",
                entity, dmg
        );

        if (!(entity instanceof Player player)) {
            ChainmailUnderArmor.LOGGER.info("[DEBUG] not a player, skipping");
            return dmg;
        }

        DamageSource source = this.chainmailUnderArmor$currentDamageSource;

        // ВРЕМЕННО. Уберите после диагностики.
        ChainmailUnderArmor.LOGGER.info(
                "[DEBUG] captured source={}, hasAttached={}",
                source, player.hasAttached(ModAttachments.CHAINMAIL)
        );

        if (source != null && source.is(DamageTypeTags.BYPASSES_ARMOR)) {
            // Если урон в принципе не проходит через броню (голод,
            // /kill, и т.п.), кольчуге тоже нечего снимать.
            ChainmailUnderArmor.LOGGER.info("[DEBUG] bypasses armor, skipping");
            return dmg;
        }

        if (!player.hasAttached(ModAttachments.CHAINMAIL)) {
            ChainmailUnderArmor.LOGGER.info("[DEBUG] no chainmail attached, skipping");
            return dmg;
        }

        double reductionFraction = ChainmailAttributes.getDamageReductionFraction(player);

        // ВРЕМЕННО. Уберите после диагностики.
        ChainmailUnderArmor.LOGGER.info(
                "[DEBUG] reductionFraction={}", reductionFraction
        );

        if (reductionFraction <= 0.0) {
            return dmg;
        }

        float reduced = (float) (dmg * (1.0 - reductionFraction));

        // ТЗ: кольчуга не может опустить урон ниже 1 — но и не
        // поднимает его до 1, если он изначально был меньше
        // (не превращаем царапину в полноценный удар).
        float result = Math.min(dmg, Math.max(1.0F, reduced));

        // ВРЕМЕННО. Уберите после диагностики.
        ChainmailUnderArmor.LOGGER.info(
                "[DEBUG] dmg {} -> {}", dmg, result
        );

        return result;
    }

    @Inject(
            method = "dropAllDeathLoot",
            at = @At("HEAD")
    )
    private void chainmailUnderArmor$dropAttachedChainmail(
            ServerLevel level,
            DamageSource source,
            CallbackInfo ci
    ) {

        LivingEntity entity = (LivingEntity) (Object) this;

        /*
         * Нас интересуют только игроки.
         */
        if (!(entity instanceof Player player)) {
            return;
        }

        ChainmailUnderArmor.LOGGER.debug(
                "Processing death loot for player {}", player.getName().getString()
        );

        /*
         * =========================================================
         * KEEP INVENTORY
         * =========================================================
         *
         * При включённом keepInventory Attachment НЕ трогаем.
         * Кольчуга должна сохраниться у игрока вместе
         * с обычной экипировкой.
         * =========================================================
         */

        if ((Boolean) level.getGameRules().get(GameRules.KEEP_INVENTORY)) {

            ChainmailUnderArmor.LOGGER.debug(
                    "KeepInventory = true, attached chainmail will be preserved"
            );

            return;
        }

        /*
         * =========================================================
         * ПОЛУЧАЕМ ATTACHMENT
         * =========================================================
         */

        if (!player.hasAttached(ModAttachments.CHAINMAIL)) {
            return;
        }

        ChainmailAttachment attachment =
                player.getAttached(ModAttachments.CHAINMAIL);

        ChainmailUnderArmor.LOGGER.debug(
                "Attachment before death drop: helmet={}, chestplate={}, "
                        + "leggings={}, boots={}",
                attachment.helmet(), attachment.chestplate(),
                attachment.leggings(), attachment.boots()
        );

        /*
         * =========================================================
         * ДРОПАЕМ КОЛЬЧУГУ
         * =========================================================
         */

        chainmailUnderArmor$dropChainmail(player, attachment.helmet());
        chainmailUnderArmor$dropChainmail(player, attachment.chestplate());
        chainmailUnderArmor$dropChainmail(player, attachment.leggings());
        chainmailUnderArmor$dropChainmail(player, attachment.boots());

        /*
         * =========================================================
         * ОЧИЩАЕМ ATTACHMENT
         * =========================================================
         */

        player.setAttached(
                ModAttachments.CHAINMAIL,
                ChainmailAttachment.empty()
        );

        ChainmailUnderArmor.LOGGER.debug("Attachment cleared after death");
    }

    /*
     * =========================================================
     * ОБРАБОТКА ОДНОГО ПРЕДМЕТА
     * =========================================================
     */

    private static void chainmailUnderArmor$dropChainmail(
            Player player,
            ItemStack stack
    ) {

        if (stack.isEmpty()) {
            return;
        }

        /*
         * =========================================================
         * CURSE OF VANISHING
         * =========================================================
         *
         * Vanishing должен уничтожить предмет при смерти,
         * поэтому такой предмет НЕ дропаем.
         *
         * ВАЖНО: enchantments.keySet() возвращает
         * Set<Holder<Enchantment>>, а Enchantments.VANISHING_CURSE —
         * это ResourceKey<Enchantment>. Сравнивать их через equals()
         * нельзя (это гарантированно false для любого чара) —
         * нужно Holder#is(ResourceKey). Раньше здесь стояла
         * проверка через equals(), из-за которой Curse of Vanishing
         * никогда не срабатывал и кольчуга дропалась всегда.
         *
         * Curse of Binding здесь намеренно НЕ проверяется — Binding
         * не должен влиять на дроп после смерти.
         * =========================================================
         */

        if (stack.has(DataComponents.ENCHANTMENTS)) {

            ItemEnchantments enchantments = stack.get(DataComponents.ENCHANTMENTS);

            if (enchantments != null
                    && enchantments.keySet().stream()
                    .anyMatch(holder -> holder.is(Enchantments.VANISHING_CURSE))) {

                ChainmailUnderArmor.LOGGER.debug(
                        "Chainmail has Curse of Vanishing, destroying: {}", stack
                );

                return;
            }
        }

        /*
         * =========================================================
         * ОБЫЧНЫЙ ДРОП
         * =========================================================
         */

        ChainmailUnderArmor.LOGGER.debug("Dropping attached chainmail: {}", stack);

        player.drop(stack.copy(), false, false);
    }
}
