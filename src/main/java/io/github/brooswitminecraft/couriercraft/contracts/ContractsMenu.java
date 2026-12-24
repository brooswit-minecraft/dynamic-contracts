package io.github.brooswitminecraft.couriercraft.contracts;

import io.github.brooswitminecraft.couriercraft.dispatcher.DispatcherMenuAnchor;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.*;
import java.util.*;

public final class ContractsMenu extends AbstractContainerMenu {
    public static final DeferredRegister<MenuType<?>> MENUS=DeferredRegister.create(Registries.MENU,"dynamiccontracts");
    public static final DeferredHolder<MenuType<?>,MenuType<ContractsMenu>> TYPE=MENUS.register("contracts",()->IMenuTypeExtension.create(ContractsMenu::new));
    public record Row(String title,String description,double distance,double difficulty,int reward,long duration){}
    private final List<ContractOffers.Offer> offers;
    private final List<Row> rows;
    private final DispatcherMenuAnchor anchor;
    private ContractsMenu(int id,Inventory inventory,List<ContractOffers.Offer> offers,DispatcherMenuAnchor anchor){
        super(TYPE.get(),id);this.offers=List.copyOf(offers);this.anchor=anchor;rows=rows(offers);
    }
    public ContractsMenu(int id,Inventory inventory,RegistryFriendlyByteBuf buf){
        super(TYPE.get(),id);offers=List.of();anchor=null;
        int size=buf.readVarInt();if(size<0||size>32)throw new IllegalArgumentException("Invalid contract menu rows");
        List<Row> r=new ArrayList<>(size);for(int n=0;n<size;n++)r.add(new Row(buf.readUtf(60),buf.readUtf(240),buf.readDouble(),buf.readDouble(),buf.readVarInt(),buf.readVarLong()));rows=List.copyOf(r);
    }
    public static List<Row> rows(List<ContractOffers.Offer> offers){return offers.stream().map(o->new Row(o.plan().title(),o.description(),o.distance(),o.plan().difficulty(),o.plan().reward(),o.duration())).toList();}
    public List<Row> rows(){return rows;}
    public static void open(ServerPlayer p,List<ContractOffers.Offer> offers,DispatcherMenuAnchor anchor){open(p,offers,anchor,"Dispatcher");}
    public static void open(ServerPlayer p,List<ContractOffers.Offer> offers,DispatcherMenuAnchor anchor,String roleTitle){
        p.openMenu(new MenuProvider(){
            @Override public Component getDisplayName(){return Component.literal(roleTitle+" Contracts");}
            @Override public AbstractContainerMenu createMenu(int id,Inventory inv,Player player){return new ContractsMenu(id,inv,offers,anchor);}
        },buf->{var rows=rows(offers);buf.writeVarInt(rows.size());for(Row r:rows){buf.writeUtf(r.title(),60);buf.writeUtf(r.description(),240);buf.writeDouble(r.distance());buf.writeDouble(r.difficulty());buf.writeVarInt(r.reward());buf.writeVarLong(r.duration());}});
    }
    public void acceptOffer(ServerPlayer player,int index){
        if(!stillValid(player)){player.closeContainer();return;}
        if(index<0||index>=offers.size())return;
        if(!ContractService.accept(player,offers.get(index)))player.sendSystemMessage(Component.literal("Finish your current contract first."));
        player.closeContainer();
    }
    @Override public ItemStack quickMoveStack(Player player,int i){return ItemStack.EMPTY;}
    @Override public boolean stillValid(Player player){return anchor==null||anchor.isValid(player);}
}
