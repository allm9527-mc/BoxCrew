package boxcrew;

import carpet.patches.EntityPlayerMPFake;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.*;
import net.minecraft.network.chat.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.LevelResource;
import static net.minecraft.commands.Commands.*;

/** World-local, UUID-based grants. All reads and writes run on the server thread. */
final class Access {
    enum Mode {
        STORAGE("普通仓储"), MACHINES("普通仓储和设备"), DENY("已撤销");
        final String label;
        Mode(String label){this.label=label;}
    }
    record Entry(UUID uuid,String name,Mode mode){}
    record Grant(String uuid,String dimension,String area,String table,String dest,List<String> bots,boolean machines){
        boolean matches(UUID player,String world,Order order){
            return player.toString().equalsIgnoreCase(uuid)&&world.equals(dimension)
                && Arrays.equals(order.range(),Order.numbers(area,4))&&order.station().equals(Order.pos(table))
                && Objects.equals(order.target(),dest.isBlank()?null:Order.pos(dest))
                && bots.containsAll(order.bots())&&(!order.machines()||machines);
        }
    }
    static Path path(MinecraftServer s){
        return s.getWorldPath(LevelResource.ROOT).resolve("boxcrew-access.json");
    }
    static Map<UUID,Entry> read(Path file){
        Map<UUID,Entry> entries=new LinkedHashMap<>();
        if(Files.notExists(file))return entries;
        try{
            for(var row:BoxCrew.JSON.fromJson(Files.readString(file),Entry[].class)){
                if(row.uuid()==null||row.mode()==null||!row.name().matches("[A-Za-z0-9_]{1,16}")
                    ||entries.put(row.uuid(),row)!=null)throw new IllegalArgumentException();
            }
            return entries;
        }catch(Exception e){throw new IllegalStateException("无法读取当前世界的 BoxCrew 授权记录，已拒绝操作，请联系服主");}
    }
    static void save(Path file,Map<UUID,Entry> entries){
        try{
            var tmp=Files.createTempFile(file.getParent(),".boxcrew-access-",".tmp");
            try{
                Files.writeString(tmp,BoxCrew.JSON.toJson(entries.values()));
                try{Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
                catch(AtomicMoveNotSupportedException e){Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING);}
            }finally{Files.deleteIfExists(tmp);}
        }catch(IOException e){throw new IllegalStateException("无法写入世界授权记录，授权未更改");}
    }
    static List<Grant> legacy(UUID uuid){
        Path file=FabricLoader.getInstance().getConfigDir().resolve("boxcrew-allow.json");
        if(Files.notExists(file))return List.of();
        try{
            return Arrays.stream(BoxCrew.JSON.fromJson(Files.readString(file),Grant[].class))
                .filter(g->uuid.toString().equalsIgnoreCase(g.uuid())).toList();
        }catch(Exception e){throw new IllegalStateException("旧版仓区规则无法读取，请联系服主或使用 /boxcrew grant");}
    }
    static boolean operator(MinecraftServer s,NameAndId user){
        return (!s.isDedicatedServer()&&s.isSingleplayerOwner(user))||s.getPlayerList().getOps().get(user)!=null;
    }
    static boolean admin(CommandSourceStack src){
        var server=src.getServer();
        if(server==null)return false;
        var p=src.getPlayer();
        if(p==null)return src.getEntity()==null&&LEVEL_ADMINS.check(src.permissions());
        if(p instanceof EntityPlayerMPFake)return false;
        return (!server.isDedicatedServer()&&server.isSingleplayerOwner(p.nameAndId()))
            ||(operator(server,p.nameAndId())&&LEVEL_ADMINS.check(src.permissions()));
    }
    static boolean permits(Mode mode,boolean machines){
        return mode==Mode.MACHINES||mode==Mode.STORAGE&&!machines;
    }
    static void authorize(ServerPlayer player,Order order){
        if(player instanceof EntityPlayerMPFake)throw new IllegalArgumentException("请使用真实玩家账号发起任务");
        var server=player.level().getServer();
        if(operator(server,player.nameAndId()))return;
        var uuid=player.getUUID();
        var entry=read(path(server)).get(uuid);
        if(entry!=null){
            if(permits(entry.mode(),order.machines()))return;
            if(entry.mode()==Mode.STORAGE)throw new IllegalArgumentException("仅授权普通仓储，请关闭设备容器选项或申请设备权限");
        }else{
            String world=player.level().dimension().identifier().toString();
            for(var grant:legacy(uuid))if(grant.matches(uuid,world,order))return;
        }
        throw new IllegalArgumentException("本次任务未获授权。请让 OP 输入 /boxcrew grant "+player.nameAndId().name());
    }
    static void register(){
        CommandRegistrationCallback.EVENT.register((dispatcher,registry,selection)->{
            var root=literal("boxcrew").executes(ctx->run(ctx,"menu",false,false));
            root.then(literal("list").requires(Access::admin).executes(ctx->run(ctx,"list",false,false)));
            for(String verb:List.of("status","grant","revoke","reset")){
                var cmd=literal(verb);
                if(verb.equals("status"))cmd.executes(ctx->run(ctx,verb,false,false));
                else cmd.requires(Access::admin);
                var name=argument("player",StringArgumentType.word()).requires(Access::admin)
                    .suggests((ctx,b)->{
                        var server=ctx.getSource().getServer();
                        if(!admin(ctx.getSource()))return b.buildFuture();
                        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
                        for(var p:server.getPlayerList().getPlayers())
                            if(!(p instanceof EntityPlayerMPFake))names.add(p.nameAndId().name());
                        for(var e:server.getPlayerList().getWhiteList().getEntries())names.add(e.getUser().name());
                        try{for(var e:read(path(server)).values())names.add(e.name());}
                        catch(IllegalStateException ignored){}
                        return SharedSuggestionProvider.suggest(names,b);
                    }).executes(ctx->run(ctx,verb,true,false));
                if(verb.equals("grant"))name.then(literal("machines").executes(ctx->run(ctx,verb,true,true)));
                root.then(cmd.then(name));
            }
            dispatcher.register(root);
        });
    }
    static NameAndId resolve(MinecraftServer s,Map<UUID,Entry> entries,String input){
        UUID id=null;
        if(input.length()==36)try{id=UUID.fromString(input);}catch(IllegalArgumentException ignored){}
        var list=s.getPlayerList();
        var online=id==null?list.getPlayerByName(input):list.getPlayer(id);
        if(online instanceof EntityPlayerMPFake)throw new IllegalArgumentException("只能授权真实玩家");
        if(online!=null)return online.nameAndId();
        var matches=new LinkedHashMap<UUID,NameAndId>();
        for(var e:list.getWhiteList().getEntries())matches.put(e.getUser().id(),e.getUser());
        for(var e:list.getOps().getEntries())matches.put(e.getUser().id(),e.getUser());
        for(var e:entries.values())matches.putIfAbsent(e.uuid(),new NameAndId(e.uuid(),e.name()));
        if(id!=null&&matches.containsKey(id))return matches.get(id);
        var people=matches.values().stream().filter(u->u.name().equalsIgnoreCase(input)).toList();
        if(people.size()==1)return people.getFirst();
        if(people.size()>1)throw new IllegalArgumentException("有同名历史记录，请指定 UUID");
        throw new IllegalArgumentException("找不到该玩家。请让对方先上线，或选择白名单、已有授权中的名字");
    }
    static String describe(MinecraftServer server,Map<UUID,Entry> entries,NameAndId user){
        if(operator(server,user))return "OP 或存档拥有者，可直接使用";
        var entry=entries.get(user.id());
        if(entry!=null)return entry.mode().label;
        int n=legacy(user.id()).size();
        return n==0?"未授权":"旧版限定仓区（"+n+" 条）";
    }
    static MutableComponent button(String label,String command){
        return Component.literal(" ["+label+"]").withStyle(s->s.withColor(ChatFormatting.AQUA)
            .withClickEvent(new ClickEvent.SuggestCommand("/boxcrew "+command)));
    }
    static void reply(CommandSourceStack src,String text){
        src.sendSuccess(()->Component.literal("[BoxCrew] "+text),false);
    }
    static int run(CommandContext<CommandSourceStack> ctx,String verb,boolean target,boolean machines){
        var src=ctx.getSource();
        var server=src.getServer();
        try{
            boolean manage=admin(src);
            if(!manage&&(target||!Set.of("menu","status").contains(verb)))throw new IllegalArgumentException("需要 OP 管理权限");
            var entries=read(path(server));
            if(verb.equals("list")){
                reply(src,"当前世界的命令记录 "+entries.size()+" 条，OP 权限自动识别。");
                for(var row:entries.values()){
                    var line=Component.literal(row.name()+" · "+row.mode().label+" · "+row.uuid());
                    line.append(row.mode()==Mode.DENY?button("授权","grant "+row.uuid()):button("撤销","revoke "+row.uuid()));
                    src.sendSuccess(()->line,false);
                }
                return 1;
            }
            if(!target){
                if(src.getPlayer()!=null){
                    var self=src.getPlayer().nameAndId();
                    reply(src,self.name()+" · "+describe(server,entries,self));
                }else reply(src,"管理授权请使用 /boxcrew grant 玩家名 或 /boxcrew revoke 玩家名");
                if(verb.equals("menu")&&manage){
                    var menu=Component.literal("点击填入聊天框，按 Tab 补全玩家名，回车确认。")
                        .append(button("授权","grant ")).append(button("撤销","revoke "))
                        .append(button("查询","status ")).append(button("列表","list"));
                    src.sendSuccess(()->menu,false);
                    reply(src,"grant 默认开放全服普通仓储。加 machines 可用设备。reset 恢复旧仓区规则。");
                }
                return 1;
            }
            var user=resolve(server,entries,StringArgumentType.getString(ctx,"player"));
            if(verb.equals("status")){
                reply(src,user.name()+" · "+describe(server,entries,user));
                return 1;
            }
            if(operator(server,user))throw new IllegalArgumentException("该玩家可直接使用。撤销 OP 账号的使用权需先 /deop，再执行 /boxcrew revoke");
            if(!user.name().matches("[A-Za-z0-9_]{1,16}"))throw new IllegalArgumentException("玩家名无效");
            var previous=entries.get(user.id());
            String result;
            if(verb.equals("reset")){
                entries.remove(user.id());
                result="已清除命令记录，当前权限为"+describe(server,entries,user);
            }else{
                Mode mode=verb.equals("revoke")?Mode.DENY:machines?Mode.MACHINES:Mode.STORAGE;
                entries.put(user.id(),new Entry(user.id(),user.name(),mode));
                result=mode==Mode.DENY?"已撤销 BoxCrew 权限，旧仓区规则已停用":"已授权全服"+mode.label+"，不含管理权限";
            }
            if(!Objects.equals(previous,entries.get(user.id()))){
                save(path(server),entries);
                var job=Bridge.jobs.remove(user.id());
                if(job!=null){
                    result+="。权限变化，任务已停止"+job.retained();
                    Bridge.tell(job.owner,result);
                }
            }
            var player=server.getPlayerList().getPlayer(user.id());
            if(player!=null)player.sendSystemMessage(Component.literal("[BoxCrew] "+result));
            var report=Component.literal("[BoxCrew] "+user.name()+" · "+result);
            src.sendSuccess(()->report,true);
            return 1;
        }catch(RuntimeException e){
            src.sendFailure(Component.literal("[BoxCrew] "+Bridge.error(e)));
            return 0;
        }
    }
}
