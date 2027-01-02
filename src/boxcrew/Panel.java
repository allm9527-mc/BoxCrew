package boxcrew;

import java.nio.file.*;
import static boxcrew.Lang.ui;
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
    static final String[] TABS={"tasks","warehouse","api","mods","details"};
    int tab,page,left,w,foot;
    final List<Label> captions=new ArrayList<>();
    record Label(String text,int x,int y,int width,int color){}
    List<String> files=List.of();
    List<BlockPos> nearby=List.of();
    String cached="",lastStatus,translatedStatus;
    int cachedWidth;
    List<FormattedCharSequence> lines=List.of();

    Panel(Screen parent){
        setParent(parent);useTitleHierarchy=false;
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
        // MaLiLib 0.28.9 shares the STRING length across wrappers. Register the empty field
        // before applying its own limit so a short share or axis cannot truncate a later prompt.
        field.setMaxLengthWrapper(Integer.MAX_VALUE);
        addTextField(field,f->{setter.accept(f.getValueWrapper());return true;});
        field.setMaxLengthWrapper(limit);
        field.setValueWrapper(value);
        field.setResponder(setter);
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
        input.setHoverTooltip(ui("axis"));
    }
    void point(String name,int y,String value,Consumer<String> save,int mode){
        row(name,y);
        var parts=unpack(value,3);
        int size=(w-62-48)/3;
        for(int i=0;i<3;i++)axis(62+i*size,y,size,"XYZ".substring(i,i+1),parts,i,save);
        button(w-46,y,46,ui("aim"),mode==2?ui("aim_pad"):ui("aim_tip"),()->{
            save.accept(Order.coords(Stations.lookedAt(mode==2)));refresh();
        });
    }
    void coords(){
        var values=unpack(c.area,4);
        int span=(w-62-48)/2;
        for(int j=0;j<2;j++){
            int y=46+22*j;row(j==0?ui("min"):ui("max"),y);
            axis(62,y,span,"X",values,j*2,v->c.area=v);
            axis(62+span,y,span,"Z",values,j*2+1,v->c.area=v);
        }
        button(w-46,46,46,ui("here"),ui("here_tip"),()->{
            Client.world();var p=mc.player.blockPosition();
            String pair=(p.getX()>>4)+" "+(p.getZ()>>4);
            c.area=pair+" "+pair;refresh();
        });
        button(w-46,68,46,ui("extend"),ui("extend_tip"),()->{
            Client.world();int[] a=Order.numbers(c.area,4);var p=mc.player.blockPosition();
            int x=p.getX()>>4,z=p.getZ()>>4;
            c.area=Math.min(a[0],x)+" "+Math.min(a[1],z)+" "+Math.max(a[2],x)+" "+Math.max(a[3],z);refresh();
        });
        point(ui("table"),90,c.table,v->c.table=v,0);
        point(ui("dest"),112,c.dest,v->c.dest=v,1);
        point(ui("pad"),134,c.pad,v->c.pad=v,2);
        int third=w/3;
        button(0,156,third-2,ui("find"),ui("find_tip"),()->{
            nearby=Stations.find();
            if(nearby.isEmpty())throw new IllegalArgumentException("附近未找到有可站位置的工作台");
            c.table=Order.coords(nearby.getFirst());c.highlight=true;Stations.update(mc);
            Client.message("已选最近工作台 "+c.table+" · 共 "+nearby.size()+" 个");go(6);
        });
        btn(third,156,third-2,ui("highlight")+toggle(c.highlight),()->{c.highlight=!c.highlight;Stations.update(mc);refresh();});
        button(2*third,156,w-2*third,ui("self"),ui("self_tip"),()->{c.dest="";refresh();});
        if(foot>=202)hint(ui("coord_tip"),182);
    }
    static String toggle(boolean on){return on?ui("on"):ui("off");}
    static String version(String id){
        return FabricLoader.getInstance().getModContainer(id).map(m->m.getMetadata().getVersion().getFriendlyString()).orElse(ui("missing"));
    }
    void links(){
        hint("MaLiLib "+version("malilib")+"   ·   Litematica "+version("litematica"),49);
        hint("Baritone "+version("baritone")+"   ·   Carpet "+version("carpet"),64);
        row(ui("tracker"),80);
        button(62,80,w-62,"ChestTracker "+version("chesttracker")+"   "+toggle(c.track),ui("tracker_tip"),()->{c.track=!c.track;refresh();});
        button(0,102,w,ui("preview")+toggle(c.preview)+"   ·   "+BoxView.source(),
            ui("preview_tip")+version("better-shulker-hud"),()->{c.preview=!c.preview;refresh();});
        hint("QuickShulker "+version("quickshulker")+"  ·  "+(BoxView.quick()&&c.preview?ui("quick"):ui("readonly")),128);
        button(0,147,w/2-2,ui("export"),ui("export_tip"),()->{Client.world();ContextData.export();});
        btn(w/2,147,w-w/2,ui("clear"),ContextData::clearExport);
        button(0,169,w,ui("scroller")+version("itemscroller")+"   "+(ScrollCraft.available()?toggle(c.scroller):ui("vanilla")),
            ui("scroller_tip"),()->{c.scroller=!c.scroller;refresh();});
    }
    void task(){
        row(ui("file"),46);
        button(62,46,w-62,font.plainSubstrByWidth(c.file.isEmpty()?ui("select"):c.file,w-78,true),
            c.file.isBlank()?ui("file_tip"):c.file,this::selectFiles);
        // Display the translated default without persisting it over the original setting.
        String stored=c.prompt,displayed=Lang.prompt(stored);
        row(ui("prompt"),69);
        edit(62,69,w-62,displayed,2048,v->c.prompt=v.equals(displayed)?stored:v).setHoverTooltip(ui("prompt_tip"));
        int third=w/3;
        btn(0,91,third-2,c.bridge?ui("team"):ui("local"),()->{c.bridge=!c.bridge;refresh();});
        btn(third,91,third-2,c.craft?ui("craft"):ui("stock"),()->{c.craft=!c.craft;refresh();});
        button(third*2,91,w-third*2,c.machines?ui("machines"):ui("storage"),ui("machines_tip"),()->{c.machines=!c.machines;refresh();});
        if(c.bridge){
            row(ui("workers"),114);edit(62,114,w-116,c.bots,160,v->c.bots=v).setHoverTooltip(ui("workers_tip"));
            button(w-49,114,49,ui("online"),ui("online_tip"),Client::checkOnline);
        }else{
            row(ui("share"),114);edit(62,114,57,c.part,5,v->c.part=v);
            label(ui("share_tip"),128,119,w-128,FAINT);
        }
        button(0,136,w,ui("start"),ui("start_tip"),()->Client.start(null));
        int q=w/4;
        btn(0,158,q-2,ui("list"),()->{Client.prepare(false);go(4);});
        btn(q,158,q-2,ui("plan"),()->{Client.prepare(true);go(4);});
        btn(q*2,158,q-2,ui("scan"),()->{Client.dispatch(false);if(c.bridge)go(4);});
        btn(q*3,158,w-q*3,ui("run"),()->{Client.dispatch(true);if(c.bridge)go(4);});
        if(foot>=200)hint(c.bridge?ui("team_tip"):ui("chat_tip"),183);
    }
    void api(){
        row(ui("service"),46);label(Lang.feedback(Client.service).getString(),62,51,w-65,MINT);
        row(ui("model"),69);label(!Client.hub?ui("unavailable"):Client.ready?ui("ready"):ui("setup"),62,74,w-65,Client.ready?MINT:GOLD);
        hint(Client.features.contains("auto_dispatch")?ui("features"):Client.features.contains("agent")?ui("features_old"):ui("detect_tip"),97);
        button(0,111,w,ui("volunteer")+(Volunteer.enabled?ui("on"):Volunteer.session.isEmpty()?ui("off"):ui("joining")),
            ui("volunteer_tip"),()->{Volunteer.toggle();onClose();});
        hint(ui("volunteer_note"),135);
        btn(0,151,w/2-2,ui("refresh"),()->{Client.scan();refresh();});
        btn(w/2,151,w-w/2,ui("access"),()->{Client.world();if(!Client.hub)throw new IllegalArgumentException("服务未连接");Client.send("status",null);onClose();});
    }
    int rows(){return Math.max(1,(foot-72)/21);}
    int logRows(){return Math.max(1,(foot-72)/11);}
    void pages(int pages){
        btn(0,foot-23,55,ui("prev"),()->{page=Math.max(0,page-1);refresh();});
        btn(58,foot-23,55,ui("next"),()->{page=tab==4?page+1:Math.min(pages-1,page+1);refresh();});
        if(tab!=4)label((page+1)+" / "+pages,123,foot-18,80,FAINT);
    }
    void picker(){
        int n=rows(),total=tab==5?files.size():nearby.size();
        if(total==0)hint(ui("no_files"),54);
        for(int i=0;i<n&&page*n+i<total;i++){
            int k=page*n+i;
            if(tab==5){
                String f=files.get(k);
                button(0,45+i*21,w,font.plainSubstrByWidth(f,w-16,true),f,()->{c.file=f;go(0);});
            }else{
                var pos=nearby.get(k);
                String label=(Order.coords(pos).equals(c.table)?ui("selected"):"")+"X "+pos.getX()+"   Y "+pos.getY()+"   Z "+pos.getZ()+
                    "    ·    "+(int)Math.ceil(Math.sqrt(mc.player.distanceToSqr(pos.getCenter())))+ui("blocks");
                btn(0,45+i*21,w,label,()->{c.table=Order.coords(pos);c.highlight=true;Stations.update(mc);go(1);});
            }
        }
        pages(Math.max(1,(total+n-1)/n));
        btn(w-70,foot-23,70,ui("back"),()->go(tab==5?0:1));
    }
    @Override public void initGui(){
        setTitle(ui("title",Hub.VERSION));
        cached="";lastStatus=null;
        super.initGui();captions.clear();
        w=Math.min(640,width-20);left=(width-w)/2;foot=height-41;
        for(int i=0;i<TABS.length;i++){
            int t=i;var button=button(w*i/5,21,w*(i+1)/5-w*i/5-2,ui(TABS[i]),"",()->go(t));
            button.setEnabled(tab!=i);
        }
        switch(tab){
            case 0->task();case 1->coords();case 2->api();case 3->links();case 4->pages(1);default->picker();
        }
        btn(w-157,foot+17,69,ui("stop"),Client::stop);
        btn(w-84,foot+17,84,ui("close"),this::onClose);
    }
    @Override protected void drawScreenBackground(GuiContext ctx,int mx,int my){
        fi.dy.masa.malilib.render.RenderUtils.drawRect(ctx,0,0,width,height,0xf0171e29);
    }
    @Override protected void drawContents(GuiContext ctx,int mx,int my,float partial){
        super.drawContents(ctx,mx,my,partial);
        for(var label:captions)ctx.drawString(font,font.plainSubstrByWidth(label.text,label.width),left+label.x,label.y,label.color);
        if(tab==4){
            var text=Client.details.isEmpty()?ui("empty"):Client.details;
            if(!cached.equals(text)||cachedWidth!=w){
                cachedWidth=w;cached=text;lines=font.split(Lang.feedback(text),w-4);page=0;
            }
            int n=logRows(),count=Math.max(1,(lines.size()+n-1)/n);
            page=Math.min(count-1,page);
            for(int i=0;i<n&&i+page*n<lines.size();i++)
                ctx.drawString(font,lines.get(page*n+i),left+1,46+i*11,i==0?MINT:TEXT);
            ctx.drawString(font,(page+1)+" / "+count,left+125,foot-18,FAINT);
        }
        if(!Client.status.equals(lastStatus)){
            lastStatus=Client.status;translatedStatus=Lang.feedback(lastStatus).getString();
        }
        ctx.drawString(font,font.plainSubstrByWidth(translatedStatus,w-2),left,foot+3,GOLD);
        ctx.drawString(font,ui("keys"),left,foot+22,FAINT);
    }
}
