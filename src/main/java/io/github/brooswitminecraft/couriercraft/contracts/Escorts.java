package io.github.brooswitminecraft.couriercraft.contracts;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.event.entity.living.LivingConversionEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The villagers whose lives a contract depends on: those who are led somewhere and those who only have to live.
 *
 * <p>A villager walks with the game's own pathfinding, is never teleported, and carries no mark: the contract knows it by
 * UUID, and once the contract is over nothing here speaks to it any more. No land is loaded or kept for one.
 */
public final class Escorts {
    /** How near to a predicted place its villager is looked for. */
    private static final int MEET = 48;
    /** Farther ahead than this is too far. The villager stands until the player is as near as BACK again. */
    private static final int AHEAD = 24, BACK = 12;
    /** Nearer than this there is no need to walk, and farther than HURRY away they run. */
    private static final int BESIDE = 3, HURRY = 8;
    /** Two who arrive are this near to each other, and no farther up or down than a step or two: never on two floors. */
    private static final int TOGETHER = 6, STEP = 2;
    /** How long somebody has to be missing from land that is loaded before the contract gives up on them. */
    public static final int MISSED = 1200;

    private Escorts() {}

    private static Villager find(MinecraftServer server, UUID person) {
        for (ServerLevel level : server.getAllLevels()) if (level.getEntity(person) instanceof Villager villager && villager.isAlive()) return villager;
        return null;
    }
    /** The player of a contract, if they are there and busy with it. */
    private static ServerPlayer player(MinecraftServer server, ContractStorage storage, ContractInstance contract) {
        ServerPlayer player = server.getPlayerList().getPlayer(contract.player());
        return player != null && player.isAlive() && storage.journal().active(contract.player()).filter(contract::equals).isPresent() ? player : null;
    }
    private static boolean near(ServerPlayer player, Villager villager, int range) {
        return player != null && player.level() == villager.level() && villager.distanceToSqr(player) <= range * range;
    }

    /** The villager's own mind makes new plans all the time, so it is told before each of its ticks. */
    public static void onServerTick(ServerTickEvent.Pre event) {
        MinecraftServer server = event.getServer();
        ContractStorage storage = ContractStorage.of(server);
        for (ContractInstance contract : storage.journal().allActive()) if (contract.quest() != null) for (Quest.Ward ward : contract.quest().wards()) {
            if (ward.walk() == Quest.Walk.OWN) continue;
            Villager villager = find(server, ward.person());
            if (villager != null) lead(villager, ward.walk() == Quest.Walk.FOLLOWS ? player(server, storage, contract) : null);
        }
    }
    /** @param after whom to walk after; null to stand */
    private static void lead(Villager villager, ServerPlayer after) {
        if (villager.isSleeping()) villager.stopSleeping();
        var brain = villager.getBrain();
        if (after != null && after.level() == villager.level()) {
            brain.setMemory(MemoryModuleType.LOOK_TARGET, new EntityTracker(after, true));
            if (!near(after, villager, BESIDE)) {
                brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(new EntityTracker(after, false), near(after, villager, HURRY) ? .6F : .75F, BESIDE - 1));
                return;
            }
        }
        // A villager without anywhere to go finds something, so standing is to be on the way to where it is. It may still run for its life.
        if (!brain.isActive(Activity.PANIC)) brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(villager.blockPosition(), .5F, 1));
    }

    /** Remembers where everybody is, once a second, also for players who are away. */
    public static void sweep(MinecraftServer server, long now) {
        ContractStorage storage = ContractStorage.of(server);
        for (ContractInstance contract : storage.journal().allActive()) if (contract.quest() != null && !contract.quest().wards().isEmpty()) look(server, storage, contract, now);
    }
    private static void look(MinecraftServer server, ContractStorage storage, ContractInstance was, long now) {
        ServerPlayer player = player(server, storage, was);
        ContractInstance contract = was;
        int gone = -1;
        for (int w = 0; w < was.quest().wards().size(); w++) {
            Quest.Ward ward = contract.quest().wards().get(w);
            if (ward.person() == null || !contract.quest().matters(w)) continue;
            Villager villager = find(server, ward.person());
            if (villager == null) {
                // Not to be seen is no death: the land may be asleep, and then so is the villager.
                long since = !shouldBeThere(server, ward.at()) ? 0 : ward.missingSince() == 0 ? Math.max(1, now) : ward.missingSince();
                if (since != ward.missingSince()) contract = contract.missing(w, since);
                if (since != 0 && now - since >= MISSED) gone = w;
                continue;
            }
            BlockPos at = villager.blockPosition();
            String dimension = villager.level().dimension().location().toString();
            if (ward.missingSince() != 0 || !dimension.equals(ward.at().dimension()) || at.getX() != ward.at().x() || at.getY() != ward.at().y() || at.getZ() != ward.at().z())
                contract = contract.seen(w, dimension, at.getX(), at.getY(), at.getZ());
            if (ward.walk() == Quest.Walk.FOLLOWS && !near(player, villager, AHEAD)) {
                contract = contract.walk(w, Quest.Walk.BEHIND);
                if (player != null) player.sendSystemMessage(Component.literal("The villager can't keep up and waits at " + at.getX() + ", " + at.getZ() + "."));
            } else if (ward.walk() == Quest.Walk.BEHIND && near(player, villager, BACK)) {
                contract = contract.walk(w, Quest.Walk.FOLLOWS);
                player.sendSystemMessage(Component.literal("The villager follows you again."));
            }
        }
        if (!contract.equals(was)) {
            if (!storage.journal().follow(was, contract)) return;
            storage.setDirty();
            if (player != null && !contract.marker(contract.cursor()).equals(was.marker(was.cursor()))) ContractService.mark(player, contract);
        }
        if (gone >= 0) ContractService.end(server, storage, contract, contract.lose(gone, Quest.Loss.GONE));
    }
    /** Whether the place and everything a step away from it is awake, with whoever lives there. */
    private static boolean shouldBeThere(MinecraftServer server, ContractInstance.Target at) {
        ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(at.dimension())));
        if (level == null || !level.isPositionEntityTicking(new BlockPos(at.x(), at.y(), at.z()))) return false;
        for (int x = (at.x() >> 4) - 1; x <= (at.x() >> 4) + 1; x++) for (int z = (at.z() >> 4) - 1; z <= (at.z() >> 4) + 1; z++)
            if (!level.hasChunk(x, z) || !level.areEntitiesLoaded(ChunkPos.asLong(x, z))) return false;
        return true;
    }

    /** No payout while a required ward is unknown or a death/missing-living-entity check
     * is pending. A previously identified, unloaded villager isn't dead and no chunk is loaded. */
    static boolean readyForReward(MinecraftServer server, ContractInstance contract) {
        Quest quest = contract.quest();
        if (quest == null) return true;
        if (!quest.keptReadyForReward()) return false;
        for (Quest.Ward ward : quest.wards()) if (ward.kept()) {
            if (HEARD.stream().anyMatch(word -> word.villager().getServer() == server
                    && word.villager().getUUID().equals(ward.person()))) return false;
            if (find(server, ward.person()) != null) continue;
            if (ward.missingSince() != 0 || shouldBeThere(server, ward.at())) return false;
        }
        return true;
    }

    /** An open escort: meets the villager if nothing else has yet, and is done when both have arrived. */
    static void tick(ServerPlayer player, ContractStorage storage, ContractInstance contract, int n, long now) {
        Quest.Ward ward = contract.quest().wards().get(contract.quest().ward(n));
        if (ward.person() == null) {
            Villager villager = ContractService.at(player, ward.at(), MEET) ? ContractService.member(player.serverLevel(), ward.at(), MEET) : null;
            if (villager == null) return;
            BlockPos at = villager.blockPosition();
            var met = contract.meet(n, villager.getUUID(), at.getX(), at.getY(), at.getZ());
            if (storage.journal().bind(contract, met)) { storage.setDirty(); ContractService.hud(player, met); }
            return;
        }
        // Somebody who happens to stand there already hasn't been brought.
        if (ward.walk() == Quest.Walk.OWN) return;
        var step = contract.steps().get(n);
        if (!ContractService.at(player, step.target(), step.step().radius())) return;
        Integer floor = floor(player, step.target());
        if (floor == null) return;
        int height = contract.quest().nodes().get(n).height(), above = player.getBlockY() - floor;
        Villager villager = find(player.server, ward.person());
        if (Math.abs(above) > height) player.displayClientMessage(Component.literal("This is the place, but farther " + (above > 0 ? "down." : "up.")), true);
        else if (villager == null || !near(player, villager, TOGETHER) || Math.abs(villager.getY() - player.getY()) > STEP)
            player.displayClientMessage(Component.literal("The villager isn't here with you yet."), true);
        else if (Math.abs(villager.getBlockY() - floor) <= height && step.target().reached(villager.level().dimension().location().toString(),
                villager.blockPosition().getX(), villager.blockPosition().getZ(), step.step().radius()))
            ContractService.next(player, storage, contract, contract.finish(n, now));
    }
    /**
     * How high a destination lies. Where somebody is waiting, that is known. Any other place was picked on the map, so there it is the
     * ground, not the tree on it. Null while its land isn't loaded.
     */
    private static Integer floor(ServerPlayer player, ContractInstance.Target place) {
        if (place.participant() != null) return place.y();
        ServerLevel level = player.serverLevel();
        // Under a ceiling, as in the Nether, the top of the world is no ground. What is left is that both are in one place.
        if (level.dimensionType().hasCeiling()) return player.getBlockY();
        if (!level.hasChunk(place.x() >> 4, place.z() >> 4)) return null;
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, place.x(), place.z()), y = top;
        for (var below = new BlockPos.MutableBlockPos(place.x(), top - 1, place.z()); below.getY() >= level.getMinBuildHeight(); below.move(0, -1, 0), y--) {
            var block = level.getBlockState(below);
            if (!block.is(BlockTags.LOGS) && !block.is(BlockTags.LEAVES) && (y == top || block.blocksMotion() || !block.getFluidState().isEmpty())) break;
        }
        return y;
    }

    /** The first click asks them to come along, the next to wait, and so on. */
    static boolean interact(ServerPlayer player, ContractStorage storage, ContractInstance contract, UUID person) {
        if (contract.quest() != null) for (int n : contract.open()) {
            int w = contract.quest().ward(n);
            if (w < 0 || !person.equals(contract.quest().wards().get(w).person())) continue;
            boolean come = switch (contract.quest().wards().get(w).walk()) { case OWN, WAITS -> true; case FOLLOWS, BEHIND -> false; };
            if (come && storage.journal().allActive().stream().anyMatch(other -> !other.id().equals(contract.id()) && other.quest() != null
                    && other.quest().wards().stream().anyMatch(ward -> person.equals(ward.person()) && ward.walk() != Quest.Walk.OWN))) {
                player.sendSystemMessage(Component.literal("The villager is on the way with somebody else."));
                return true;
            }
            var next = contract.walk(w, come ? Quest.Walk.FOLLOWS : Quest.Walk.WAITS);
            if (!storage.journal().follow(contract, next)) return true;
            storage.setDirty();
            player.sendSystemMessage(Component.literal(come ? "The villager follows you. Interact again to have them wait." : "The villager waits here."));
            ContractService.mark(player, next);
            return true;
        }
        return false;
    }

    /** A villager somebody said has died or turned into something else, and the death if it was one. */
    private record Word(Villager villager, LivingDeathEvent death) {}
    /** What was heard since the last tick, and deaths that were called off but aren't over. Only villagers a contract depends on. */
    private static final List<Word> HEARD = new ArrayList<>();

    /** Also hears of deaths that were called off: what counts is what became of the villager. */
    public static void onDeath(LivingDeathEvent event) { hear(event.getEntity(), event); }
    /** A zombie or a witch isn't the villager any more, even if the zombie could be cured. */
    public static void onConverted(LivingConversionEvent.Post event) { hear(event.getEntity(), null); }
    private static void hear(LivingEntity entity, LivingDeathEvent death) {
        if (!(entity instanceof Villager villager) || !(entity.level() instanceof ServerLevel level)) return;
        if (ContractStorage.of(level.getServer()).journal().allActive().stream().anyMatch(contract -> ward(contract, villager.getUUID()) >= 0)) HEARD.add(new Word(villager, death));
    }
    /** Another mod may still have saved them after the event, or have left them as they were. So a contract fails only once they are really lost. */
    public static void onTickEnd(ServerTickEvent.Post event) {
        if (HEARD.isEmpty()) return;
        MinecraftServer server = event.getServer();
        for (Word word : List.copyOf(HEARD)) {
            Villager villager = word.villager();
            var left = villager.getRemovalReason();
            boolean dying = villager.isDeadOrDying();
            // One whose death was called off with no health left may get it back. Without that the game removes them within a second.
            if (dying && left == null && word.death() != null && word.death().isCanceled() && villager.getServer() == server) continue;
            HEARD.remove(word);
            if (villager.getServer() == server && (dying || left != null && left.shouldDestroy()) && find(server, villager.getUUID()) == null) lost(server, villager.getUUID());
        }
    }
    private static void lost(MinecraftServer server, UUID person) {
        ContractStorage storage = ContractStorage.of(server);
        for (ContractInstance contract : storage.journal().allActive()) {
            int w = ward(contract, person);
            if (w >= 0) ContractService.end(server, storage, contract, contract.lose(w, Quest.Loss.DEAD));
        }
    }
    /** Which of the contract's people this is, if their life still matters to it; otherwise -1. */
    private static int ward(ContractInstance contract, UUID person) {
        if (contract.quest() != null) for (int w = 0; w < contract.quest().wards().size(); w++)
            if (person.equals(contract.quest().wards().get(w).person()) && contract.quest().matters(w)) return w;
        return -1;
    }
}
