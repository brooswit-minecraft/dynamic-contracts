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
    public record Standing(String player,int score,long elapsedTicks){}
    /** Stable server-only identity. Never truncate or transmit opaque datapack definition IDs. */
    public record Board(String definition,String title,String rule,List<Standing> standings){public Board{standings=List.copyOf(standings);}public BoardView view(){return new BoardView(title,rule,standings);}}
    /** Ordered snapshot for presentation; no client action relies on a leaderboard's definition ID. */
    public record BoardView(String title,String rule,List<Standing> standings){public BoardView{standings=List.copyOf(standings);}}

    private final List<ContractOffers.Offer> offers;
    private final List<Row> rows;
    private final List<BoardView> boards;
    private final DispatcherMenuAnchor anchor;
    private ContractsMenu(int id,Inventory inventory,List<ContractOffers.Offer> offers,DispatcherMenuAnchor anchor,List<Board> boards){
        super(TYPE.get(),id);this.offers=List.copyOf(offers);this.anchor=anchor;rows=rows(offers);this.boards=boards.stream().map(Board::view).toList();
    }
    public ContractsMenu(int id,Inventory inventory,RegistryFriendlyByteBuf buf){
        super(TYPE.get(),id);offers=List.of();anchor=null;
        int size=buf.readVarInt();if(size<0||size>32)throw new IllegalArgumentException("Invalid contract menu rows");
        List<Row> r=new ArrayList<>(size);for(int n=0;n<size;n++)r.add(new Row(buf.readUtf(60),buf.readUtf(240),buf.readDouble(),buf.readDouble(),buf.readVarInt(),buf.readVarLong()));rows=List.copyOf(r);
        boards=readBoardViews(buf);
    }
    public static List<Row> rows(List<ContractOffers.Offer> offers){return offers.stream().map(o->new Row(o.plan().title(),o.description(),o.distance(),o.plan().difficulty(),o.plan().reward(),o.duration())).toList();}
    public List<Row> rows(){return rows;}public List<BoardView> boards(){return boards;}
    public static void writeBoardViews(RegistryFriendlyByteBuf buf,List<Board> boards){
        if(boards.size()>32)throw new IllegalArgumentException("Invalid leaderboard count");
        buf.writeVarInt(boards.size());for(Board server:boards){BoardView b=server.view();if(b.standings().size()>10)throw new IllegalArgumentException("Invalid leaderboard size");buf.writeUtf(b.title(),60);buf.writeUtf(b.rule(),240);buf.writeVarInt(b.standings().size());for(Standing s:b.standings()){buf.writeUtf(s.player(),64);buf.writeVarInt(s.score());buf.writeVarLong(s.elapsedTicks());}}
    }
    public static List<BoardView> readBoardViews(RegistryFriendlyByteBuf buf){
        int count=buf.readVarInt();if(count<0||count>32)throw new IllegalArgumentException("Invalid leaderboard count");List<BoardView> decoded=new ArrayList<>();
        for(int n=0;n<count;n++){String title=buf.readUtf(60),rule=buf.readUtf(240);int entries=buf.readVarInt();if(entries<0||entries>10)throw new IllegalArgumentException("Invalid leaderboard size");List<Standing> standings=new ArrayList<>();for(int e=0;e<entries;e++)standings.add(new Standing(buf.readUtf(64),buf.readVarInt(),buf.readVarLong()));decoded.add(new BoardView(title,rule,standings));}return List.copyOf(decoded);
    }

    public static List<Board> boards(ContractJournal journal,List<String> definitions){
        List<Board> result=new ArrayList<>();for(String id:definitions){var d=ContractData.current().contracts().get(id);if(d==null)continue;
            var standings=journal.leaderboard(id,10).stream().map(s->new Standing(s.playerName(),s.score(),s.elapsedTicks())).toList();result.add(new Board(id,d.title(),d.scoring().rule(),standings));}return List.copyOf(result);
    }
    public static void open(ServerPlayer p,List<ContractOffers.Offer> offers,DispatcherMenuAnchor anchor,ContractCatalog.Role role){
        var boards=boards(ContractStorage.of(p.server).journal(),role.offers());
        p.openMenu(new MenuProvider(){
            @Override public Component getDisplayName(){return Component.literal(role.title()+" Contracts");}
            @Override public AbstractContainerMenu createMenu(int id,Inventory inv,Player player){return new ContractsMenu(id,inv,offers,anchor,boards);}
        },buf->{var rows=rows(offers);buf.writeVarInt(rows.size());for(Row r:rows){buf.writeUtf(r.title(),60);buf.writeUtf(r.description(),240);buf.writeDouble(r.distance());buf.writeDouble(r.difficulty());buf.writeVarInt(r.reward());buf.writeVarLong(r.duration());}
            writeBoardViews(buf,boards);});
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
