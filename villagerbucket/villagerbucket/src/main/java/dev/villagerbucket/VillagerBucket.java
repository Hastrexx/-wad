package dev.villagerbucket;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

public class VillagerBucket implements ModInitializer {
    private static final String KEY = "villager_bucket";

    @Override
    public void onInitialize() {
        // Right-click a villager with an empty bucket: pick it up
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            if (!(player instanceof ServerPlayer sp) || !(level instanceof ServerLevel world)
                    || !(entity instanceof Villager villager) || sp.isSpectator()) {
                return InteractionResult.PASS;
            }
            ItemStack held = sp.getItemInHand(hand);
            if (!held.is(Items.BUCKET)) return InteractionResult.PASS;
            return pickUp(sp, world, hand, held, villager);
        });

        // Right-click a block with a full bucket: let the villager out
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            ItemStack held = player.getItemInHand(hand);
            if (!(player instanceof ServerPlayer sp) || !(level instanceof ServerLevel world)
                    || sp.isSpectator() || stored(held) == null) {
                return InteractionResult.PASS;
            }
            BlockPos pos = hit.getBlockPos().relative(hit.getDirection());
            InteractionResult result = release(sp, world, hand, held, pos);
            sp.containerMenu.sendAllDataToRemote();
            return result;
        });

        // Stop the underlying item doing anything when used in the air
        UseItemCallback.EVENT.register((player, level, hand) ->
                stored(player.getItemInHand(hand)) != null ? InteractionResult.FAIL : InteractionResult.PASS);
    }

    private static InteractionResult pickUp(ServerPlayer player, ServerLevel world, InteractionHand hand,
                                            ItemStack held, Villager villager) {
        if (!villager.isAlive() || !player.mayBuild() || !world.mayInteract(player, villager.blockPosition())) {
            return InteractionResult.FAIL;
        }
        if (villager.isTrading()) {
            return fail(player, "That villager is busy trading.");
        }
        if (held.getCount() > 1 && player.getInventory().getFreeSlot() == -1) {
            return fail(player, "Your inventory is full.");
        }

        if (villager.isSleeping()) villager.stopSleeping();
        villager.stopRiding();
        if (villager.isLeashed()) villager.dropLeash();

        // Free the bed, workstation and bell so they aren't stuck as "claimed"
        forget(villager, MemoryModuleType.HOME);
        forget(villager, MemoryModuleType.JOB_SITE);
        forget(villager, MemoryModuleType.POTENTIAL_JOB_SITE);
        forget(villager, MemoryModuleType.MEETING_POINT);

        TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, world.registryAccess());
        villager.saveWithoutId(out);
        CompoundTag root = new CompoundTag();
        root.put(KEY, out.buildResult());

        // A stick item with a bucket model: no recipes, stacks to 1, safe for vanilla clients
        ItemStack filled = new ItemStack(Items.WARPED_FUNGUS_ON_A_STICK);
        filled.remove(DataComponents.MAX_DAMAGE);
        filled.remove(DataComponents.DAMAGE);
        filled.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        filled.set(DataComponents.ITEM_MODEL, Identifier.withDefaultNamespace("bucket"));
        filled.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        Component name = villager.getCustomName();
        filled.set(DataComponents.CUSTOM_NAME, Component.literal("Bucket of ")
                .append(name != null ? name : Component.literal("Villager")));

        villager.discard();

        if (held.getCount() == 1) {
            player.setItemInHand(hand, filled);
        } else {
            held.shrink(1);
            player.getInventory().add(filled);
        }
        player.containerMenu.sendAllDataToRemote();
        return InteractionResult.SUCCESS_SERVER;
    }

    private static InteractionResult release(ServerPlayer player, ServerLevel world, InteractionHand hand,
                                             ItemStack held, BlockPos pos) {
        if (!player.mayBuild() || !world.mayInteract(player, pos)) {
            return InteractionResult.FAIL;
        }
        Villager villager = new Villager(EntityTypes.VILLAGER, world);
        villager.load(TagValueInput.create(ProblemReporter.DISCARDING, world.registryAccess(), stored(held)));
        villager.snapTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, player.getYRot() + 180.0F, 0.0F);
        villager.setDeltaMovement(0, 0, 0);
        villager.fallDistance = 0;

        if (!world.noCollision(villager)) {
            return fail(player, "Not enough room here.");
        }
        // Fails if this villager already exists, which also blocks copied buckets
        if (!world.addFreshEntity(villager)) {
            return fail(player, "Couldn't release the villager.");
        }
        player.setItemInHand(hand, new ItemStack(Items.BUCKET));
        return InteractionResult.SUCCESS_SERVER;
    }

    private static CompoundTag stored(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? null : data.copyTag().getCompound(KEY).orElse(null);
    }

    private static void forget(Villager villager, MemoryModuleType<net.minecraft.core.GlobalPos> type) {
        villager.releasePoi(type);
        villager.getBrain().eraseMemory(type);
    }

    private static InteractionResult fail(ServerPlayer player, String message) {
        player.sendOverlayMessage(Component.literal(message));
        return InteractionResult.FAIL;
    }
}
