package io.github.brooswitminecraft.couriercraft.map;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import io.github.brooswitminecraft.couriercraft.contracts.ContractData;
import io.github.brooswitminecraft.couriercraft.contracts.ContractInstance;
import io.github.brooswitminecraft.couriercraft.contracts.ContractOffers;
import io.github.brooswitminecraft.couriercraft.contracts.ContractService;
import io.github.brooswitminecraft.couriercraft.dispatcher.GameTestMockPlayers;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder(CourierCraftMod.MODID)
@PrefixGameTestTemplate(false)
public final class ContractMarksGameTests {
    private static final int FAR = 40_000;

    private ContractMarksGameTests() {}

    /**
     * What the server really sends over a whole delivery, after a new login and when a contract runs out. A client that
     * doesn't know the channel gets nothing, and its contract goes on as before. The far destination is never loaded.
     */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "contractPlacesReachOnlyClientsThatKnowThem")
    public static void contractPlacesReachOnlyClientsThatKnowThem(GameTestHelper helper) {
        BlockPos at = helper.absolutePos(new BlockPos(2, 2, 2));
        ServerPlayer player = courier(helper, at);
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ContractMarksPayload.TYPE.id());

        var job = accept(helper, player, at);
        same(helper, sent(player), List.of(List.of("PICKUP*", "DESTINATION")), "after accepting");
        helper.assertTrue(ContractService.interact(player, issuer(job), at), "pickup rejected");
        same(helper, sent(player), List.of(List.of("DESTINATION*")), "after the pickup");
        ContractService.login(player);
        same(helper, sent(player), List.of(List.of("DESTINATION*")), "after a new login");
        helper.assertTrue(ContractService.interact(player, recipient(job), at), "delivery rejected");
        long now = now(helper);
        ContractService.tick(player, now);
        var end = sent(player);
        helper.assertTrue(!end.isEmpty() && end.stream().allMatch(List::isEmpty), "marks left after the contract: " + end);

        var late = accept(helper, player, at);
        same(helper, sent(player), List.of(List.of("PICKUP*", "DESTINATION")), "after accepting the second");
        ContractService.tick(player, late.deadlineTick() + 1);
        same(helper, sent(player), List.of(List.of()), "after running out");

        ServerPlayer old = courier(helper, at);
        var other = accept(helper, old, at);
        helper.assertTrue(ContractService.interact(old, issuer(other), at), "pickup rejected without the channel");
        helper.assertTrue(ContractMarksPayload.of(old).marks().size() == 1 && sent(old).isEmpty(), "sent to a client that doesn't know it");

        var wire = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            var payload = new ContractMarksPayload(ContractMarkPlan.of(late));
            ContractMarksPayload.STREAM_CODEC.encode(wire, payload);
            helper.assertTrue(ContractMarksPayload.STREAM_CODEC.decode(wire).equals(payload) && !wire.isReadable(), "marks changed on the way");
        } finally {
            wire.release();
        }
        helper.assertTrue(!helper.getLevel().getChunkSource().hasChunk((at.getX() + FAR) >> 4, at.getZ() >> 4), "the destination was loaded");
        helper.succeed();
    }

    private static ServerPlayer courier(GameTestHelper helper, BlockPos at) {
        ServerPlayer player = GameTestMockPlayers.create(helper);
        player.moveTo(at.getCenter());
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles", "delivery_hud"));
        return player;
    }

    private static ContractInstance accept(GameTestHelper helper, ServerPlayer player, BlockPos at) {
        String dimension = helper.getLevel().dimension().location().toString();
        var definition = ContractData.current().contracts().get("dynamiccontracts:local_courier");
        var job = ContractInstance.materialize(UUID.randomUUID(), player.getUUID(), definition, Map.of(
                "source", new ContractInstance.Target(dimension, at.getX(), at.getY(), at.getZ(), UUID.randomUUID(), 0, 0),
                "recipient", new ContractInstance.Target(dimension, at.getX() + FAR, at.getY(), at.getZ(), UUID.randomUUID(), 0, 0)), now(helper), 1);
        helper.assertTrue(ContractService.accept(player, new ContractOffers.Offer(job, FAR, definition.description(), definition.deadlineTicks())), "accept rejected");
        return job;
    }

    private static UUID issuer(ContractInstance job) {
        return job.steps().get(0).target().participant();
    }

    private static UUID recipient(ContractInstance job) {
        return job.steps().get(1).target().participant();
    }

    private static long now(GameTestHelper helper) {
        return helper.getLevel().getServer().overworld().getGameTime();
    }

    /** The marks of every message since the last look, the current ones with a star. */
    private static List<List<String>> sent(ServerPlayer player) {
        var connection = player.connection.getConnection();
        connection.flushChannel();
        EmbeddedChannel channel = (EmbeddedChannel) connection.channel();
        List<List<String>> messages = new ArrayList<>();
        for (Object packet = channel.readOutbound(); packet != null; packet = channel.readOutbound()) {
            if (packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof ContractMarksPayload payload) {
                messages.add(payload.marks().stream().map(mark -> mark.role() + (mark.current() ? "*" : "")).toList());
            }
        }
        return messages;
    }

    private static void same(GameTestHelper helper, List<List<String>> sent, List<List<String>> expected, String when) {
        helper.assertTrue(sent.equals(expected), when + ": sent " + sent + " instead of " + expected);
    }
}
