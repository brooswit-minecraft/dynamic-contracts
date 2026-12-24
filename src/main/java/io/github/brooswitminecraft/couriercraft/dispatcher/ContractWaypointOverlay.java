package io.github.brooswitminecraft.couriercraft.dispatcher;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import java.util.List;
/** Independent waypoint: legacy vehicle HUD is no longer a build or runtime dependency. */
public final class ContractWaypointOverlay implements LayeredDraw.Layer {
    @Override public void render(GuiGraphics graphics, DeltaTracker deltaTracker) {
        DeliveryHudPayload hud=ClientContractHud.current();Minecraft minecraft=Minecraft.getInstance();
        if(!hud.active()||minecraft.player==null||minecraft.level==null||!minecraft.level.dimension().location().toString().equals(hud.destinationDimension())){
            MissionWaypointLayout.clear(MissionWaypointLayout.Mission.DISPATCHER);return;
        }
        int color=DangerGauge.colorArgb(hud.danger(),hud.dangerMin(),hud.dangerMax());
        String distance=OfferDistanceFormat.format(Math.hypot(hud.destinationX()-minecraft.player.getX(),hud.destinationZ()-minecraft.player.getZ()));
        MissionWaypointRenderer.renderMarker(graphics,minecraft,MissionWaypointLayout.Mission.DISPATCHER,hud.destinationX(),hud.destinationY(),hud.destinationZ(),color,distance,List.of());
    }
}
