package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.contracts.ContractCatalog;
import io.github.brooswitminecraft.couriercraft.contracts.ContractOffers;
import io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu;
import io.github.brooswitminecraft.couriercraft.dispatcher.VillagePlacementService.Ground;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Opens a board's or villager's contracts for a player. When the places its jobs lead to are known to be land, the
 * menu opens in the same moment. Otherwise the server goes on while {@link VillagePlacementService#ask} finds
 * out, and the menu opens with the same jobs once the answers are in. Server thread only.
 *
 * <p>The search takes a limited number of places, for one board and for all of them. What it doesn't take stays with
 * the opening and is asked as places get free, first come, first served; the player goes on seeing that the board looks. An opening
 * that ends, for whatever reason, takes its places out of the search.
 *
 * <p>A place whose look failed is asked once in an opening. No other place takes its turn; the player is told that jobs
 * may be missing, and the next opening asks about the same place again.
 */
public final class BoardOpenings {
    private static final long NOTICE_AFTER = TimeUnit.MILLISECONDS.toNanos(500), NOTICE_EVERY = TimeUnit.SECONDS.toNanos(2);
    /** So many places of one board are in the search at a time, however many players opened it. */
    static final int BOARD_LIMIT = 4;
    /** After this the menu opens with the jobs that are certain by then, and the player is told that it isn't all. */
    static final long LIMIT = TimeUnit.SECONDS.toNanos(10);

    /** One opening per player, in the order they came: a click on another board replaces it. */
    private static final Map<UUID, Opening> WAITING = new LinkedHashMap<>();
    private static long longestPass;

    private BoardOpenings() {
    }

    private static final class Opening {
        final ServerPlayer player;
        final ServerLevel level;
        final ContractOffers.Origin origin;
        final ContractCatalog.Role role;
        final DispatcherMenuAnchor anchor;
        final long since = System.nanoTime();
        long nextNotice = since + NOTICE_AFTER;
        /** The places its jobs hang on that nobody knows about yet, and those of them that are in the search. */
        final Set<ChunkPos> unknown = new LinkedHashSet<>();
        final Map<ChunkPos, VillageSearch.Question> asked = new HashMap<>();
        /** The places nobody could tell anything about for this opening. The next one starts without them. */
        final Set<ChunkPos> failed = new HashSet<>();

        Opening(ServerPlayer player, ServerLevel level, ContractOffers.Origin origin, ContractCatalog.Role role, DispatcherMenuAnchor anchor) {
            this.player = player;
            this.level = level;
            this.origin = origin;
            this.role = role;
            this.anchor = anchor;
        }

        boolean isFor(ServerPlayer player, ServerLevel level, ContractOffers.Origin origin, ContractCatalog.Role role) {
            return this.player == player && this.level == level && this.origin.id().equals(origin.id()) && this.role.id().equals(role.id());
        }

        /** Whether the player still stands there waiting for it. */
        boolean isWanted() {
            return player.isAlive() && !player.isRemoved() && player.containerMenu == player.inventoryMenu
                    && anchor.isValid(player) && !DeliveryContracts.hasActive(player);
        }
    }

    public static void open(ServerPlayer player, ServerLevel level, ContractOffers.Origin origin, ContractCatalog.Role role, DispatcherMenuAnchor anchor) {
        if (DeliveryContracts.hasActive(player)) {
            end(WAITING.get(player.getUUID()));
            player.sendSystemMessage(Component.translatable("message.dynamicvehicles.dispatcher.already_active"));
            ContractsMenu.open(player, List.of(), anchor, role);
            return;
        }
        Opening waiting = WAITING.get(player.getUUID());
        if (waiting != null && waiting.isFor(player, level, origin, role) && waiting.isWanted()) {
            return;
        }
        end(waiting);
        advance(new Opening(player, level, origin, role, anchor), false);
    }

    /**
     * Opens the menu if all is known or can't be told; otherwise the opening waits for the places its jobs hang on.
     *
     * @param late the time is up: it opens with the jobs that are certain
     */
    private static void advance(Opening opening, boolean late) {
        long start = System.nanoTime();
        opening.unknown.clear();
        boolean[] failed = new boolean[1];
        // An unknown place counts as land for the moment, so that one pass finds the next open question of every job.
        // The pass that meets none has asked exactly what a pass that waits for each answer asks. The same goes for each
        // job by itself: one that leads to no unknown place is the one that is offered in the end.
        List<ContractOffers.Offer> offers = ContractOffers.generate(opening.player, opening.level, opening.origin, opening.role, place -> {
            ChunkPos chunk = new ChunkPos(place.targetBlockPos());
            Ground ground = VillagePlacementService.atOnce(opening.level, chunk);
            if (ground == null && opening.failed.contains(chunk)) {
                failed[0] = true;
                return Ground.UNKNOWN;
            }
            if (ground == null) {
                opening.unknown.add(chunk);
                return Ground.LAND;
            }
            return ground;
        });
        if (opening.unknown.isEmpty() && !failed[0]) {
            end(opening);
            ContractsMenu.open(opening.player, offers, opening.anchor, opening.role);
        } else if (opening.unknown.isEmpty() || late) {
            end(opening);
            List<ContractOffers.Offer> certain = offers.stream().filter(offer -> offer.plan().steps().stream()
                    .noneMatch(step -> opening.unknown.contains(new ChunkPos(new BlockPos(step.target().x(), 0, step.target().z()))))).toList();
            opening.player.sendSystemMessage(Component.translatable("message.dynamicvehicles.dispatcher.not_all_known"));
            // An empty menu would say that there are no jobs, and nobody knows that.
            if (!certain.isEmpty()) {
                ContractsMenu.open(opening.player, certain, opening.anchor, opening.role);
            }
        } else {
            WAITING.put(opening.player.getUUID(), opening);
            ask();
        }
        longestPass = Math.max(longestPass, System.nanoTime() - start);
    }

    /** Hands the search as many unknown places as it takes, for whoever came first. */
    private static void ask() {
        Map<UUID, Set<ChunkPos>> boards = new HashMap<>();
        for (Opening opening : WAITING.values()) {
            boards.computeIfAbsent(opening.origin.id(), id -> new HashSet<>()).addAll(opening.asked.keySet());
        }
        for (Opening opening : WAITING.values()) {
            Set<ChunkPos> board = boards.get(opening.origin.id());
            for (ChunkPos chunk : opening.unknown) {
                if (opening.asked.containsKey(chunk)) {
                    continue;
                }
                if (!board.contains(chunk) && board.size() >= BOARD_LIMIT) {
                    continue;
                }
                VillageSearch.Question question = VillagePlacementService.ask(opening, opening.level, chunk);
                if (question == null) {
                    // Full. A place that is in the search for somebody else already can still be shared.
                    continue;
                }
                board.add(chunk);
                opening.asked.put(chunk, question);
                MinecraftServer server = opening.level.getServer();
                question.over().thenRun(() -> server.tell(new TickTask(server.getTickCount(), () -> answered(opening))));
            }
        }
    }

    /** A place of this opening left the search, with an answer or without one; without one it is asked again. */
    private static void answered(Opening opening) {
        if (WAITING.get(opening.player.getUUID()) != opening) {
            return;
        }
        if (!opening.isWanted()) {
            end(opening);
            return;
        }
        opening.asked.entrySet().removeIf(asked -> {
            if (!asked.getValue().over().isDone()) {
                return false;
            }
            if (VillagePlacementService.atOnce(opening.level, asked.getKey()) != null) {
                opening.unknown.remove(asked.getKey());
            } else if (asked.getValue().failed()) {
                opening.failed.add(asked.getKey());
                opening.unknown.remove(asked.getKey());
            }
            return true;
        });
        if (opening.unknown.isEmpty()) {
            advance(opening, false);
        } else {
            ask();
        }
    }

    /** Nobody waits for this opening any more, so neither does the search. */
    private static void end(Opening opening) {
        if (opening == null) {
            return;
        }
        WAITING.remove(opening.player.getUUID(), opening);
        opening.asked.values().forEach(question -> VillagePlacementService.leave(opening, question));
        opening.asked.clear();
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        tick(System.nanoTime());
    }

    static void tick(long now) {
        if (WAITING.isEmpty()) {
            return;
        }
        for (Opening opening : List.copyOf(WAITING.values())) {
            if (!opening.isWanted()) {
                end(opening);
            } else if (now - opening.since >= LIMIT) {
                advance(opening, true);
            } else if (now - opening.nextNotice >= 0) {
                opening.nextNotice = now + NOTICE_EVERY;
                opening.player.displayClientMessage(Component.translatable("message.dynamicvehicles.dispatcher.looking"), true);
            }
        }
        long start = System.nanoTime();
        ask();
        longestPass = Math.max(longestPass, System.nanoTime() - start);
    }

    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        end(WAITING.get(event.getEntity().getUUID()));
    }

    public static void onServerStopping(ServerStoppingEvent event) {
        endAll();
    }

    public static void onServerStopped(ServerStoppedEvent event) {
        endAll();
    }

    private static void endAll() {
        List.copyOf(WAITING.values()).forEach(BoardOpenings::end);
    }

    static boolean isWaiting(ServerPlayer player) {
        return WAITING.containsKey(player.getUUID());
    }

    /** The longest that opening menus has held the server at a time since this was last asked, in nanoseconds. */
    static long takeLongestPass() {
        long longest = longestPass;
        longestPass = 0;
        return longest;
    }
}
