package io.github.brooswitminecraft.couriercraft.dispatcher;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.Villager;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import java.util.List;


/**
 * MINECRAFT-109 AC10: the interception point. A Dispatcher villager has no
 * vanilla trade offers at all (its profession registers none), so vanilla's
 * own {@code Villager#mobInteract} would just mark it "unhappy" and consume
 * the click without ever reaching our logic — we have to intercept and
 * cancel BEFORE that runs, on {@code PlayerInteractEvent.EntityInteract}.
 *
 * <p>This is also AC10's generation trigger: exactly one
 * {@link DispatcherOfferService#generateOffers} call per opened screen
 * (one call per handled interaction, result cached into the menu for the
 * session — never per tick, never for every loaded Dispatcher).
 */
public final class DispatcherInteractionHandler {
    private DispatcherInteractionHandler() {
    }

    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !(event.getTarget() instanceof Villager villager)
                || !(villager.level() instanceof ServerLevel serverLevel) || event.getHand()!=net.minecraft.world.InteractionHand.MAIN_HAND) return;
        if (io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,villager.getUUID(),villager.blockPosition())){
            ProfessionInteraction.consume(event);return;
        }
        var role=io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.role(villager,serverLevel).orElse(null);
        if(role==null)return;
        boolean dispatcher=villager.getVillagerData().getProfession()==DispatcherProfession.DISPATCHER.get();
        // Real vanilla trade screens remain normal right-click. Sneak-click opens Contracts; dispatcher has no vanilla trades.
        if(!dispatcher&&!player.isShiftKeyDown()){player.displayClientMessage(Component.literal("Sneak-right-click for "+role.title()+" contracts"),true);return;}
        boolean active=DeliveryContracts.hasActive(player);
        if(active)player.sendSystemMessage(Component.translatable("message.dynamicvehicles.dispatcher.already_active"));
        var origin=new io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Origin(villager.getUUID(),villager.blockPosition(),role.profession());
        var offers=active?java.util.List.<io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Offer>of():io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.generate(player,serverLevel,origin,role);
        DispatcherMenuAnchor anchor=openingPlayer->villager.isAlive()&&villager.level()==openingPlayer.level()&&villager.distanceToSqr(openingPlayer)<=64
                &&io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.role(villager,serverLevel).map(r->r.id().equals(role.id())).orElse(false);
        io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.open(player,offers,anchor,role);
        ProfessionInteraction.consume(event);
    }
}
