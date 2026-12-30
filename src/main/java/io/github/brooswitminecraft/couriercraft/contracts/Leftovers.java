package io.github.brooswitminecraft.couriercraft.contracts;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.Saddleable;
import net.minecraft.world.entity.npc.InventoryCarrier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.Unbreakable;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static io.github.brooswitminecraft.couriercraft.contracts.ContractService.KIND;
import static io.github.brooswitminecraft.couriercraft.contracts.ContractService.TOKEN;

/**
 * What becomes of a contract's marked monsters once nobody has the contract any more.
 *
 * <p>One that carries only what the contract gave it is removed. One that carries anything else is not: a command or
 * another mod can equip a monster that picks nothing up, and older versions let theirs pick things up. It loses the contract's mark and lives on as an
 * ordinary monster with all it has. Only the contract's own mark on an item says that the contract gave it, so what an
 * older version gave without that mark counts as somebody else's.
 *
 * <p>Nothing here loads land. Monsters in land that isn't loaded are dealt with when it loads.
 */
public final class Leftovers {
    static final String NAME = "Contract target";
    private static final String GEAR = "gear";
    /** A marked monster isn't taken away in front of somebody else who is this near to it. */
    private static final int BESIDE = 32;
    /** More than this many at once are left to the next time their land loads. */
    private static final int MAX_SPARED = 256;
    /** Monsters spared beside another player, and whose contract it was. They go at a later {@link #sweep}. Not saved: after a restart their land loads anew. */
    private static final Map<UUID, UUID> SPARED = new LinkedHashMap<>();

    private Leftovers() {}

    /** The cap that keeps the undead from burning. It never wears out. */
    private static ItemStack plainCap() {
        ItemStack cap = new ItemStack(Items.LEATHER_HELMET);
        cap.set(DataComponents.UNBREAKABLE, new Unbreakable(false));
        return cap;
    }
    static ItemStack cap(UUID contract) {
        ItemStack cap = plainCap();
        CompoundTag tag = new CompoundTag();
        tag.putUUID(TOKEN, contract);
        tag.putString(KIND, GEAR);
        cap.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return cap;
    }
    private static boolean given(ItemStack stack, UUID contract) {
        var data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null || !data.contains(TOKEN)) return false;
        CompoundTag tag = data.copyTag();
        return tag.hasUUID(TOKEN) && contract.equals(tag.getUUID(TOKEN)) && GEAR.equals(tag.getString(KIND));
    }

    private static boolean leftover(Mob mob, ContractStorage storage) {
        CompoundTag tag = mob.getPersistentData();
        return tag.hasUUID(TOKEN) && !ContractService.running(storage, tag.getUUID(TOKEN));
    }
    /** Whether anything about it may be somebody's: what it wears, holds or carries, a rider, a lead, an owner, a name of its own. */
    private static boolean somebodys(Mob mob) {
        UUID contract = mob.getPersistentData().getUUID(TOKEN);
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack stack = mob.getItemBySlot(slot);
            if (!stack.isEmpty() && !given(stack, contract)) return true;
        }
        return mob instanceof InventoryCarrier carrier && !carrier.getInventory().isEmpty()
                || mob instanceof Saddleable mount && mount.isSaddled()
                || mob instanceof OwnableEntity pet && pet.getOwnerUUID() != null
                || mob.isLeashed() || mob.isVehicle()
                || mob.getCustomName() != null && !mob.getCustomName().getString().equals(NAME);
    }
    /** Takes the contract's mark and name off. What isn't the contract's drops whole however the monster dies; the contract's own cap stays on and never drops. */
    private static void release(Mob mob) {
        UUID contract = mob.getPersistentData().getUUID(TOKEN);
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack stack = mob.getItemBySlot(slot);
            // Appearance and components alone do not prove provenance. Only our own mark can suppress a drop.
            if (!stack.isEmpty()) mob.setDropChance(slot, given(stack, contract) ? 0 : 2);
        }
        if (mob.getCustomName() != null && mob.getCustomName().getString().equals(NAME)) {
            mob.setCustomName(null);
            mob.setCustomNameVisible(false);
        }
        mob.getPersistentData().remove(TOKEN);
    }

    private static boolean beside(Mob mob, UUID owner) {
        return mob.level().players().stream().anyMatch(other -> !other.getUUID().equals(owner) && !other.isSpectator() && other.distanceToSqr(mob) < BESIDE * BESIDE);
    }
    /** Whether it is dealt with. False while another player is beside it. */
    private static boolean settle(Mob mob, UUID owner) {
        if (somebodys(mob)) release(mob);
        else if (beside(mob, owner)) return false;
        else mob.discard();
        return true;
    }
    private static Mob loaded(MinecraftServer server, UUID id) {
        for (ServerLevel level : server.getAllLevels()) if (level.getEntity(id) instanceof Mob mob) return mob;
        return null;
    }

    /** The contract is over: its monsters in loaded land go now, or as soon as no other player is beside them. */
    static void over(MinecraftServer server, ContractStorage storage, ContractInstance contract) {
        for (UUID id : contract.spawned()) {
            Mob mob = loaded(server, id);
            if (mob == null || !leftover(mob, storage) || settle(mob, contract.player())) continue;
            if (SPARED.size() < MAX_SPARED) SPARED.put(id, contract.player());
        }
    }
    /** Once a second. Looks only at monsters spared before; one whose land isn't loaded any more is left to {@link #onJoin}. */
    public static void sweep(MinecraftServer server) {
        if (SPARED.isEmpty()) return;
        ContractStorage storage = ContractStorage.of(server);
        for (Iterator<Map.Entry<UUID, UUID>> all = SPARED.entrySet().iterator(); all.hasNext(); ) {
            var spared = all.next();
            Mob mob = loaded(server, spared.getKey());
            if (mob == null || !leftover(mob, storage) || settle(mob, spared.getValue())) all.remove();
        }
    }
    /** Marked monsters whose contract ended while their land wasn't loaded don't come back with it, unless they carry something of somebody's. */
    public static void onJoin(EntityJoinLevelEvent event) {
        if (!event.loadedFromDisk() || !(event.getLevel() instanceof ServerLevel level) || !(event.getEntity() instanceof Mob mob)
                || !mob.getPersistentData().hasUUID(TOKEN) || !leftover(mob, ContractStorage.of(level.getServer()))) return;
        if (somebodys(mob)) release(mob);
        else event.setCanceled(true);
    }
}
