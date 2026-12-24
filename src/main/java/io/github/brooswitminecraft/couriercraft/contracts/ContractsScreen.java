package io.github.brooswitminecraft.couriercraft.contracts;

import io.github.brooswitminecraft.couriercraft.dispatcher.DispatcherOfferAcceptPayload;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;

public final class ContractsScreen extends Screen implements MenuAccess<ContractsMenu> {
    private final ContractsMenu menu;private int left,top,panel,visible,scroll,boardIndex;private boolean leaderboard;
    public ContractsScreen(ContractsMenu menu,Inventory inv,Component title){super(title);this.menu=menu;}
    @Override public ContractsMenu getMenu(){return menu;}
    @Override protected void init(){panel=Math.min(340,width-16);left=(width-panel)/2;top=44;visible=Math.max(1,(height-top-12)/40);}
    @Override public void renderBackground(GuiGraphics g,int x,int y,float partial){renderTransparentBackground(g);}
    @Override public void render(GuiGraphics g,int x,int y,float partial){
        renderBackground(g,x,y,partial);g.drawCenteredString(font,title,width/2,8,0xffffff);
        g.fill(left,22,left+panel/2-1,40,leaderboard?0x66333333:0xff455d47);g.fill(left+panel/2,22,left+panel,40,leaderboard?0xff455d47:0x66333333);
        g.drawCenteredString(font,"Offers",left+panel/4,27,0xffffff);g.drawCenteredString(font,"Leaderboards",left+3*panel/4,27,0xffffff);
        if(leaderboard){renderBoard(g);super.render(g,x,y,partial);return;}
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
    private void renderBoard(GuiGraphics g){
        if(menu.boards().isEmpty()){g.drawCenteredString(font,"No leaderboards.",width/2,top,0xaaaaaa);return;}
        var b=menu.boards().get(boardIndex);g.fill(left,top,left+panel,top+20,0x77000000);g.drawString(font,"<",left+5,top+6,0xffffff);g.drawString(font,">",left+panel-11,top+6,0xffffff);
        g.drawCenteredString(font,font.plainSubstrByWidth(b.title()+" ("+(boardIndex+1)+"/"+menu.boards().size()+")",panel-32),width/2,top+6,0xffffff);
        int y=top+24;for(var line:font.split(Component.literal(b.rule()),panel-10)){g.drawString(font,line,left+5,y,0xbbbbbb);y+=10;}
        g.drawString(font,"Rank / Player             Score        Time",left+5,y+3,0xe0d9a2);y+=16;
        if(b.standings().isEmpty())g.drawString(font,"No completed runs yet.",left+5,y,0xaaaaaa);
        int shown=Math.max(1,(height-y-7)/14);for(int n=scroll;n<Math.min(b.standings().size(),scroll+shown);n++){
            var s=b.standings().get(n);g.fill(left,y,left+panel,y+13,n%2==0?0x55000000:0x55333333);g.drawString(font,(n+1)+". "+font.plainSubstrByWidth(s.player(),Math.max(35,panel-130)),left+5,y+2,0xffffff);g.drawString(font,Integer.toString(s.score()),left+panel-110,y+2,0x9fe390);g.drawString(font,String.format("%d:%02d",s.elapsedTicks()/1200,(s.elapsedTicks()/20)%60),left+panel-48,y+2,0xbbbbbb);y+=14;
        }
    }
    @Override public boolean mouseClicked(double x,double y,int button){
        if(button==0&&x>=left&&x<left+panel&&y>=22&&y<40){leaderboard=x>=left+panel/2;scroll=0;return true;}
        if(leaderboard){if(button==0&&y>=top&&y<top+20&&!menu.boards().isEmpty()){if(x>=left&&x<left+30)boardIndex=Math.floorMod(boardIndex-1,menu.boards().size());else if(x>=left+panel-30&&x<left+panel)boardIndex=(boardIndex+1)%menu.boards().size();scroll=0;return true;}return super.mouseClicked(x,y,button);}
        if(button==0&&x>=left&&x<left+panel&&y>=top){int row=(int)(y-top)/40+scroll;if(row>=0&&row<menu.rows().size()&&row-scroll<visible){PacketDistributor.sendToServer(new DispatcherOfferAcceptPayload(row));return true;}}
        return super.mouseClicked(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){int max=leaderboard?(menu.boards().isEmpty()?0:Math.max(0,menu.boards().get(boardIndex).standings().size()-1)):Math.max(0,menu.rows().size()-visible);scroll=Math.clamp(scroll-(int)Math.signum(vertical),0,max);return true;}
    @Override public boolean isPauseScreen(){return false;}
}
