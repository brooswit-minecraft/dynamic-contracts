package io.github.brooswitminecraft.couriercraft.contracts;

import io.github.brooswitminecraft.couriercraft.dispatcher.DispatcherOfferAcceptPayload;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;

public final class ContractsScreen extends Screen implements MenuAccess<ContractsMenu> {
    private final ContractsMenu menu;private int left,top,panel,visible,scroll;
    public ContractsScreen(ContractsMenu menu,Inventory inv,Component title){super(title);this.menu=menu;}
    @Override public ContractsMenu getMenu(){return menu;}
    @Override protected void init(){panel=Math.min(340,width-16);left=(width-panel)/2;top=28;visible=Math.max(1,(height-top-12)/40);}
    @Override public void renderBackground(GuiGraphics g,int x,int y,float partial){renderTransparentBackground(g);}
    @Override public void render(GuiGraphics g,int x,int y,float partial){
        renderBackground(g,x,y,partial);g.drawCenteredString(font,title,width/2,12,0xffffff);
        if(menu.rows().isEmpty())g.drawCenteredString(font,"No contracts available at your rank.",width/2,top,0xaaaaaa);
        for(int j=0;j<visible&&scroll+j<menu.rows().size();j++){
            var r=menu.rows().get(scroll+j);int y0=top+j*40;boolean hover=x>=left&&x<left+panel&&y>=y0&&y<y0+38;
            g.fill(left,y0,left+panel,y0+38,hover?0x77555555:0x55000000);
            g.drawString(font,r.title(),left+5,y0+4,0xffffff);
            g.drawString(font,font.plainSubstrByWidth(r.description(),panel-10),left+5,y0+14,0xbbbbbb);
            String stats=Math.round(r.distance())+" blocks  |  "+r.reward()+" emeralds  |  "+Math.round(r.difficulty()*100)+"% risk";
            g.drawString(font,font.plainSubstrByWidth(stats,panel-10),left+5,y0+25,0x8fe980);
        }
        super.render(g,x,y,partial);
    }
    @Override public boolean mouseClicked(double x,double y,int button){
        if(button==0&&x>=left&&x<left+panel&&y>=top){int row=(int)(y-top)/40+scroll;if(row>=0&&row<menu.rows().size()&&row-scroll<visible){PacketDistributor.sendToServer(new DispatcherOfferAcceptPayload(row));return true;}}
        return super.mouseClicked(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){scroll=Math.clamp(scroll-(int)Math.signum(vertical),0,Math.max(0,menu.rows().size()-visible));return true;}
    @Override public boolean isPauseScreen(){return false;}
}
