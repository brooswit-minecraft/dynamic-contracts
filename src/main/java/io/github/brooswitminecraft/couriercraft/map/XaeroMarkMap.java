package io.github.brooswitminecraft.couriercraft.map;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import xaero.common.minimap.waypoints.Waypoint;
import xaero.hud.minimap.BuiltInHudModules;
import xaero.hud.minimap.waypoint.WaypointColor;
import xaero.hud.minimap.waypoint.WaypointPurpose;
import xaero.hud.minimap.waypoint.thirdparty.ThirdPartyWaypoints;
import xaero.hud.minimap.world.container.MinimapWorldRootContainer;

import java.util.HashMap;
import java.util.Map;

/**
 * The only class that touches Xaero's; loaded only when Xaero's Minimap is there.
 *
 * <p>Since 26.2 it keeps waypoints of other mods apart from the player's own, one group for each mod, and doesn't save
 * them. Xaero's World Map shows the Minimap's waypoints. This isn't a documented interface, so a new version may change it.
 */
final class XaeroMarkMap implements MarkSync.MarkMap<MinimapWorldRootContainer> {
    private static final ResourceLocation OURS = ResourceLocation.fromNamespaceAndPath(CourierCraftMod.MODID, "contracts");

    /** Where each mark was put. Taking one off mustn't ask Xaero for its dimension again, which would make one that is gone. */
    private final Map<ContractMark, ThirdPartyWaypoints> groups = new HashMap<>();

    /** The world the player is in, not the one they may have picked to look at in Xaero's menus. */
    @Override
    public MinimapWorldRootContainer world() {
        var session = BuiltInHudModules.MINIMAP.getCurrentSession();
        if (session == null) return null;
        var worlds = session.getWorldManager();
        // Null until Xaero has found out which world this is.
        return worlds.getAutoWorld() == null ? null : worlds.getAutoRootContainer();
    }

    @Override
    public void add(MinimapWorldRootContainer world, ContractMark mark) {
        String letter = mark.role().name().substring(0, 1);
        var color = mark.current() ? WaypointColor.GOLD : WaypointColor.AQUA;
        // Neither saved nor removed on arrival by Xaero: the contract decides how long it stays.
        var group = ours(world, mark);
        groups.put(mark, group);
        group.add(mark.id(), new Waypoint(mark.x(), mark.y(), mark.z(), mark.name(), letter, color,
                WaypointPurpose.NORMAL, false, mark.exactHeight()));
    }

    @Override
    public void remove(MinimapWorldRootContainer world, ContractMark mark) {
        var group = groups.get(mark);
        if (group == null) return;
        group.remove(mark.id());
        groups.remove(mark);
    }

    /** Our own group in the mark's own dimension, wherever the player is now. */
    private static ThirdPartyWaypoints ours(MinimapWorldRootContainer world, ContractMark mark) {
        var dimension = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(mark.dimension()));
        String directory = world.getSession().getDimensionHelper().getDimensionDirectoryName(dimension);
        return world.addSubContainer(world.getPath().resolve(directory)).getThirdPartyWaypointManager().get(OURS);
    }
}
