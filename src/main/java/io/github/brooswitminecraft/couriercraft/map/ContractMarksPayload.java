package io.github.brooswitminecraft.couriercraft.map;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import io.github.brooswitminecraft.couriercraft.contracts.ContractStorage;
import io.github.brooswitminecraft.couriercraft.dispatcher.DeliveryContractStorage;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;

/**
 * Server to client: every place to mark for the player's own accepted contracts, always the whole list, so an empty one
 * removes them all. Sent when a contract changes and at login, never on a timer. It is an optional channel: a client
 * without it can still join, and is simply not sent any.
 */
public record ContractMarksPayload(List<ContractMark> marks) implements CustomPacketPayload {
    private static final int MAX_MARKS = 16;

    public static final CustomPacketPayload.Type<ContractMarksPayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(CourierCraftMod.MODID, "contract_marks"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ContractMarksPayload> STREAM_CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarInt(payload.marks().size());
                for (ContractMark mark : payload.marks()) {
                    buf.writeUtf(mark.id());
                    buf.writeEnum(mark.role());
                    buf.writeBoolean(mark.current());
                    buf.writeUtf(mark.dimension());
                    buf.writeInt(mark.x());
                    buf.writeInt(mark.y());
                    buf.writeInt(mark.z());
                    buf.writeBoolean(mark.exactHeight());
                    buf.writeUtf(mark.name(), ContractMark.MAX_NAME);
                }
            },
            buf -> {
                int size = buf.readVarInt();
                if (size < 0 || size > MAX_MARKS) throw new IllegalArgumentException("Bad number of contract marks: " + size);
                List<ContractMark> marks = new ArrayList<>();
                for (int n = 0; n < size; n++) {
                    marks.add(new ContractMark(buf.readUtf(), buf.readEnum(ContractMark.Role.class), buf.readBoolean(), buf.readUtf(),
                            buf.readInt(), buf.readInt(), buf.readInt(), buf.readBoolean(), buf.readUtf(ContractMark.MAX_NAME)));
                }
                return new ContractMarksPayload(marks);
            });

    public ContractMarksPayload {
        marks = List.copyOf(marks);
    }

    public static ContractMarksPayload of(ServerPlayer player) {
        List<ContractMark> marks = new ArrayList<>();
        ContractStorage.of(player.server).journal().active(player.getUUID()).ifPresent(contract -> marks.addAll(ContractMarkPlan.of(contract)));
        DeliveryContractStorage.of(player.server).book().active(player.getUUID()).ifPresent(contract -> marks.addAll(ContractMarkPlan.of(contract)));
        return new ContractMarksPayload(marks);
    }

    public static void sync(ServerPlayer player) {
        if (player.connection.hasChannel(TYPE)) PacketDistributor.sendToPlayer(player, of(player));
    }

    public static void handle(ContractMarksPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ContractMapMarks.show(payload.marks()));
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
