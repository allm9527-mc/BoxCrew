package boxcrew;

import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.gui.GuiTextFieldGeneric;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.render.GuiContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.*;
import net.minecraft.util.FormattedCharSequence;

final class Panel extends GuiBase {
    final Settings c=Client.cfg;
    static final int MINT=0xff69f4c4, TEXT=0xffe3e5e8, FAINT=0xffb6c2ce, GOLD=0xffffcf72;
    static final String[] TABS={"备料任务","仓库坐标","服务接口","模组联动","任务明细"};
    int tab,page,left,w,foot;
    final List<Label> captions=new ArrayList<>();
    record Label(String text,int x,int y,int width,int color){}
    List<String> files=List.of();
    List<BlockPos> nearby=List.of();
    String cached="";
    int cachedWidth;
    List<FormattedCharSequence> lines=List.of();

    Panel(Screen parent){
        setParent(parent);useTitleHierarchy=false;setTitle("BoxCrew   /   投影备料   v0.9.0");
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override protected void closeGui(boolean back){onClose();}
    @Override public void onClose(){
        try{c.save();}catch(Exception e){Client.fail(e);}
        mc.setScreen(getParent());
    }
    void go(int t){tab=t;page=0;initGui();}
    void refresh(){initGui();}
    ButtonGeneric button(int x,int y,int size,String text,String tip,Runnable action){
        var b=new ButtonGeneric(left+x,y,size,18,text);
        if(!tip.isBlank()){b.setHoverStrings(tip);b.setHoverInfoRequiresShift(false);}
        addButton(b,(widget,mouse)->{
            if(mouse!=0)return;
            try{action.run();}
            catch(Exception e){Client.fail(e);}
            catch(LinkageError e){Client.message("缺少兼容的模组接口，请查看联动页");}
        });
        return b;
    }
    void btn(int x,int y,int size,String title,Runnable action){button(x,y,size,title,"",action);}
    void label(String text,int x,int y,int width,int color){captions.add(new Label(text,x,y,width,color));}
    void hint(String text,int y){label(text,1,y,w-2,FAINT);}
    void row(String name,int y){label(name,1,y+5,60,TEXT);}
    GuiTextFieldGeneric edit(int x,int y,int wide,String value,int limit,Consumer<String> setter){
        var field=new GuiTextFieldGeneric(left+x,y,wide,16,font);
        field.setMaxLengthWrapper(limit);
        field.setValueWrapper(value);
        field.setResponder(setter);
        addTextField(field,f->{setter.accept(f.getValueWrapper());return true;});
        return field;
    }
    void selectFiles(){
        try(var list=Files.walk(Settings.root(),12)){
            files=list.filter(Files::isRegularFile).filter(p->p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".litematic"))
                .map(p->Settings.root().relativize(p).toString()).sorted().limit(10000).toList();
            go(5);
        }catch(Exception e){throw new IllegalStateException("未找到 schematics 文件夹");}
    }

    static String[] unpack(String raw,int n){
        var fields=new String[n];Arrays.fill(fields,"");
        var tokens=raw.trim().split("[,，\\s]+");
        for(int i=0;i<Math.min(n,tokens.length);i++)if(!tokens[i].equals("_"))fields[i]=tokens[i];
        return fields;
    }
    static String pack(String[] values){
        if(Arrays.stream(values).allMatch(String::isBlank))return "";
        return String.join(" ",Arrays.stream(values).map(v->v.isBlank()?"_":v).toList());
    }
    void axis(int x,int y,int span,String name,String[] fields,int i,Consumer<String> save){
        label(name,x,y+5,10,name.equals("X")?0xffff988a:name.equals("Y")?MINT:0xff92c5ff);
        var input=edit(x+12,y,span-16,fields[i],9,v->{fields[i]=v.matches("-?[0-9]{0,8}")?v:"_";save.accept(pack(fields));});
        input.setHoverTooltip("只填整数，可用负数");
    }
    void point(String name,int y,String value,Consumer<String> save,int mode){
        row(name,y);
        var parts=unpack(value,3);
        int size=(w-62-48)/3;
        for(int i=0;i<3;i++)axis(62+i*size,y,size,"XYZ".substring(i,i+1),parts,i,save);
        button(w-46,y,46,"取准星",mode==2?"选择准星对准方块的相邻空位":"先对准方块，再打开面板取坐标",()->{
            save.accept(Order.coords(Stations.lookedAt(mode==2)));refresh();
        });
    }
    void coords(){
        var values=unpack(c.area,4);
        int span=(w-62-48)/2;
        for(int j=0;j<2;j++){
            int y=46+22*j;row(j==0?"最小区块":"最大区块",y);
            axis(62,y,span,"X",values,j*2,v->c.area=v);
            axis(62+span,y,span,"Z",values,j*2+1,v->c.area=v);
        }
        button(w-46,46,46,"当前","将整个范围设为玩家脚下的一个区块",()->{
            Client.world();var p=mc.player.blockPosition();
            String pair=(p.getX()>>4)+" "+(p.getZ()>>4);
            c.area=pair+" "+pair;refresh();
        });
        button(w-46,68,46,"扩展","把脚下区块加入已有矩形范围",()->{
            Client.world();int[] a=Order.numbers(c.area,4);var p=mc.player.blockPosition();
            int x=p.getX()>>4,z=p.getZ()>>4;
            c.area=Math.min(a[0],x)+" "+Math.min(a[1],z)+" "+Math.max(a[2],x)+" "+Math.max(a[3],z);refresh();
        });
        point("工作台",90,c.table,v->c.table=v,0);
        point("收货箱",112,c.dest,v->c.dest=v,1);
        point("放盒空位",134,c.pad,v->c.pad=v,2);
        int third=w/3;
        button(0,156,third-2,"搜索工作台","水平各 16 格，高度上下 6 格，按距离排序",()->{
            nearby=Stations.find();
            if(nearby.isEmpty())throw new IllegalArgumentException("附近未找到有可站位置的工作台");
            c.table=Order.coords(nearby.getFirst());c.highlight=true;Stations.update(mc);
            Client.message("已选最近工作台 "+c.table+" · 共 "+nearby.size()+" 个");go(6);
        });
        btn(third,156,third-2,"高亮 "+toggle(c.highlight),()->{c.highlight=!c.highlight;Stations.update(mc);refresh();});
        button(2*third,156,w-2*third,"改为自收","清空收货箱的三项坐标",()->{c.dest="";refresh();});
        if(foot>=202)hint("上两行用区块坐标。其余用方块坐标，收货箱留空送本人。",182);
    }
    static String toggle(boolean on){return on?"§a开":"§c关";}
    static String version(String id){
        return FabricLoader.getInstance().getModContainer(id).map(m->m.getMetadata().getVersion().getFriendlyString()).orElse("未安装");
    }
    void links(){
        hint("MaLiLib "+version("malilib")+"   ·   Litematica "+version("litematica"),49);
        hint("Baritone "+version("baritone")+"   ·   Carpet "+version("carpet"),64);
        row("箱子追踪",80);
        button(62,80,w-62,"ChestTracker "+version("chesttracker")+"   "+toggle(c.track),"仅用缓存调整开箱顺序，库存以实际开箱为准",()->{c.track=!c.track;refresh();});
        button(0,102,w,"盒内预览   "+toggle(c.preview)+"   ·   "+BoxView.source(),
            "悬停箱内潜影盒显示 27 格，按住 Shift 查看原提示。Better Shulker HUD "+version("better-shulker-hud"),()->{c.preview=!c.preview;refresh();});
        hint("QuickShulker "+version("quickshulker")+"  ·  "+(BoxView.quick()&&c.preview?"背包悬停 Alt+V 开盒":"只读预览，无快捷开盒"),128);
        button(0,147,w/2-2,"导出 MCP 快照","将当前备料数据保存至本机，供外部 MCP 客户端读取",()->{Client.world();ContextData.export();});
        btn(w/2,147,w-w/2,"清除快照",ContextData::clearExport);
        button(0,169,w,"工作台   ·   Item Scroller "+version("itemscroller")+"   "+(ScrollCraft.available()?toggle(c.scroller):"使用原版"),
            "工作台按订单批量摆料并 Shift 快捷合成。不可堆叠原料逐份处理。关闭后使用原版菜单。",()->{c.scroller=!c.scroller;refresh();});
    }
    void task(){
        row("投影文件",46);
        button(62,46,w-62,font.plainSubstrByWidth(c.file.isEmpty()?"选择 .litematic":c.file,w-78,true),
            c.file.isBlank()?"从 schematics 目录选择投影":c.file,this::selectFiles);
        row("调度偏好",69);edit(62,69,w-62,c.prompt,2048,v->c.prompt=v).setHoverTooltip("可留空。开始运行会保留整张投影数量，按偏好选择执行者和优先级。");
        int third=w/3;
        btn(0,91,third-2,c.bridge?"服务端派单":"当前账号",()->{c.bridge=!c.bridge;refresh();});
        btn(third,91,third-2,c.craft?"允许合成":"只取现货",()->{c.craft=!c.craft;refresh();});
        button(third*2,91,w-third*2,c.machines?"含设备库存":"仅仓储容器","启用设备后可能取走燃料和机器中的物品",()->{c.machines=!c.machines;refresh();});
        if(c.bridge){
            row("执行者",114);edit(62,114,w-116,c.bots,160,v->c.bots=v).setHoverTooltip("自动派单留空选择匹配的接单玩家。假人或手动模式请填写名单，多个名字用逗号隔开。");
            button(w-49,114,49,"查在线","仅核对在线名单。请先手动上线假人或开启真人接单",Client::checkOnline);
        }else{
            row("账号分片",114);edit(62,114,57,c.part,5,v->c.part=v);
            label("仅手动分片   ·   如 1/2",128,119,w-128,FAINT);
        }
        button(0,136,w,"§a开始运行","按整个投影自动调度并执行，忽略手动分片。F8 随时停止。也可直接在聊天框输入 @机器人 和所需物品数量。",()->Client.start(null));
        int q=w/4;
        btn(0,158,q-2,"生成清单",()->{Client.prepare(false);go(4);});
        btn(q,158,q-2,"模型预览",()->{Client.prepare(true);go(4);});
        btn(q*2,158,q-2,"只盘点库存",()->{Client.dispatch(false);if(c.bridge)go(4);});
        btn(q*3,158,w-q*3,"确认执行",()->{Client.dispatch(true);if(c.bridge)go(4);});
        if(foot>=200)hint(c.bridge?"执行者留空自动选接单玩家，假人请填名。":"聊天示例   @机器人 做 500 个发射器   ·   F8 停止",183);
    }
    void api(){
        row("调度服务",46);label(Client.service,62,51,w-65,MINT);
        row("模型状态",69);label(!Client.hub?"不可用":Client.ready?"服务端就绪":"待服主在 Web 管理台配置",62,74,w-65,Client.ready?MINT:GOLD);
        hint(Client.features.contains("auto_dispatch")?"已开放 · @机器人 聊天备料 / 投影一键运行 / 多账号分工":Client.features.contains("agent")?"已开放 · 清单校验 / 模型调度 / 盘点 / 配方 / 配送 / 取消":"进入世界后会自动检测 Fabric 服务端通道。",97);
        button(0,111,w,"允许服务端 LLM 接管本账号   "+(Volunteer.enabled?"§a开":Volunteer.session.isEmpty()?"§c关":"登记中"),
            "仅限本次连接及当前仓区、工作台、收货箱和放盒位。授权后自动取料、合成和配送，F8 立即退出。",()->{Volunteer.toggle();onClose();});
        hint("本次连接内自动执行派单。请用专用账号，F8 退出。",135);
        btn(0,151,w/2-2,"重新检测",()->{Client.scan();refresh();});
        btn(w/2,151,w-w/2,"查询我的权限",()->{Client.world();if(!Client.hub)throw new IllegalArgumentException("服务未连接");Client.send("status",null);onClose();});
    }
    int rows(){return Math.max(1,(foot-72)/21);}
    int logRows(){return Math.max(1,(foot-72)/11);}
    void pages(int pages){
        btn(0,foot-23,55,"上一页",()->{page=Math.max(0,page-1);refresh();});
        btn(58,foot-23,55,"下一页",()->{page=tab==4?page+1:Math.min(pages-1,page+1);refresh();});
        if(tab!=4)label((page+1)+" / "+pages,123,foot-18,80,FAINT);
    }
    void picker(){
        int n=rows(),total=tab==5?files.size():nearby.size();
        if(total==0)hint("没有找到文件，请将投影放进 schematics 目录。",54);
        for(int i=0;i<n&&page*n+i<total;i++){
            int k=page*n+i;
            if(tab==5){
                String f=files.get(k);
                button(0,45+i*21,w,font.plainSubstrByWidth(f,w-16,true),f,()->{c.file=f;go(0);});
            }else{
                var pos=nearby.get(k);
                String label=(Order.coords(pos).equals(c.table)?"§a已选   §r":"")+"X "+pos.getX()+"   Y "+pos.getY()+"   Z "+pos.getZ()+
                    "    ·    "+(int)Math.ceil(Math.sqrt(mc.player.distanceToSqr(pos.getCenter())))+" 格";
                btn(0,45+i*21,w,label,()->{c.table=Order.coords(pos);c.highlight=true;Stations.update(mc);go(1);});
            }
        }
        pages(Math.max(1,(total+n-1)/n));
        btn(w-70,foot-23,70,"返回",()->go(tab==5?0:1));
    }
    @Override public void initGui(){
        super.initGui();captions.clear();
        w=Math.min(640,width-20);left=(width-w)/2;foot=height-41;
        for(int i=0;i<TABS.length;i++){
            int t=i;var button=button(w*i/5,21,w*(i+1)/5-w*i/5-2,TABS[i],"",()->go(t));
            button.setEnabled(tab!=i);
        }
        switch(tab){
            case 0->task();case 1->coords();case 2->api();case 3->links();case 4->pages(1);default->picker();
        }
        btn(w-157,foot+17,69,"停止任务",Client::stop);
        btn(w-84,foot+17,84,"保存并关闭",this::onClose);
    }
    @Override protected void drawScreenBackground(GuiContext ctx,int mx,int my){
        fi.dy.masa.malilib.render.RenderUtils.drawRect(ctx,0,0,width,height,0xf0171e29);
    }
    @Override protected void drawContents(GuiContext ctx,int mx,int my,float partial){
        super.drawContents(ctx,mx,my,partial);
        for(var label:captions)ctx.drawString(font,font.plainSubstrByWidth(label.text,label.width),left+label.x,label.y,label.color);
        if(tab==4){
            var text=Client.details.isEmpty()?"还没有任务":Client.details;
            if(!cached.equals(text)||cachedWidth!=w){
                cachedWidth=w;cached=text;lines=font.split(Component.literal(text),w-4);page=0;
            }
            int n=logRows(),count=Math.max(1,(lines.size()+n-1)/n);
            page=Math.min(count-1,page);
            for(int i=0;i<n&&i+page*n<lines.size();i++)
                ctx.drawString(font,lines.get(page*n+i),left+1,46+i*11,i==0?MINT:TEXT);
            ctx.drawString(font,(page+1)+" / "+count,left+125,foot-18,FAINT);
        }
        ctx.drawString(font,font.plainSubstrByWidth(Client.status,w-2),left,foot+3,GOLD);
        ctx.drawString(font,"F7 面板    F8 停止",left,foot+22,FAINT);
    }
}
