package io.github.brooswitminecraft.couriercraft.map;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.List;

/**
 * Client only: shows the contract's places on Xaero's Minimap when that is installed in a version we know. Anything
 * going wrong in there ends the marks with one line in the log, never the game or the contract.
 */
@EventBusSubscriber(modid = CourierCraftMod.MODID, value = Dist.CLIENT)
public final class ContractMapMarks {
    private static final String XAERO = "xaerominimap";
    private static boolean looked;
    private static MarkSync<?> sync;

    private ContractMapMarks() {}

    static void show(List<ContractMark> marks) {
        if (!looked) {
            looked = true;
            sync = find();
        }
        if (sync != null) sync.want(marks);
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        tick();
    }

    /** The server sends its own list after this. */
    @SubscribeEvent
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        show(List.of());
        tick();
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        show(List.of());
        tick();
    }

    private static void tick() {
        if (sync == null) return;
        try {
            sync.tick();
        } catch (RuntimeException | LinkageError problem) {
            CourierCraftMod.LOGGER.warn("Contracts are no longer shown on Xaero's Minimap: it doesn't work as expected", problem);
            MarkSync<?> broken = sync;
            sync = null;
            int left = broken.giveUp();
            if (left > 0) CourierCraftMod.LOGGER.warn("{} contract marks couldn't be taken off Xaero's Minimap; it forgets them when the game is closed", left);
        }
    }

    private static MarkSync<?> find() {
        var mod = ModList.get().getModContainerById(XAERO).orElse(null);
        if (mod == null) return null;
        String version = mod.getModInfo().getVersion().toString();
        if (!XaeroVersion.supported(version)) {
            CourierCraftMod.LOGGER.info("Contracts are not shown on Xaero's Minimap {}: this version hasn't been tried with them", version);
            return null;
        }
        try {
            // The only place that loads a class which needs Xaero's.
            return new MarkSync<>(new XaeroMarkMap());
        } catch (LinkageError problem) {
            CourierCraftMod.LOGGER.warn("Contracts are not shown on Xaero's Minimap {}", version, problem);
            return null;
        }
    }
}
