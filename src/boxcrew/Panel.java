package boxcrew;

import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.*;
import net.minecraft.util.FormattedCharSequence;

final class Panel extends Screen {
    final Screen parent;
    final Settings c=Client.cfg;
    int tab,left,top,w,h,page;
    final List<RunnableLabel> labels=new ArrayList<>();
    List<String> files=List.of();
    record RunnableLabel(String value,int x,int y,int color){}
    Panel(Screen parent){super(Component.literal("BoxCrew · 投影备料"));this.parent=parent;}
    @Override public boolean isPauseScreen(){return false;}
    @Override public void onClose(){
        try{c.save();}catch(Exception e){Client.fail(e);}
        minecraft.setScreen(parent);
    }
    void go(int target){tab=target;page=0;rebuildWidgets();}
    void button(int x,int y,int size,String text,Runnable action){
        addRenderableWidget(Button.builder(Component.literal(text),b->{
            try{action.run();}catch(Exception e){Client.fail(e);}
        }).bounds(left+x,top+y,size,18).build());
    }
    void label(String value,int x,int y,int color){labels.add(new RunnableLabel(value,x,y,color));}
    EditBox field(int y,String name,String value,int end,Consumer<String> setter){
        label(name,0,y+5,0xFFBED3DB);
        var e=new EditBox(font,left+68,top+y,w-68-end,18,Component.literal(name));
        e.setMaxLength(2048);e.setValue(value);e.setResponder(setter);
        return addRenderableWidget(e);
    }
    void selectFiles(){
        try(var paths=Files.walk(Settings.root(),12)){
            files=paths.filter(Files::isRegularFile).filter(p->p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".litematic"))
                .map(p->Settings.root().relativize(p).toString()).sorted().limit(10000).toList();
            go(4);
        }catch(Exception e){throw new IllegalStateException("未找到 schematics 文件夹");}
    }
    int rows(){return Math.max(1,(h-100)/20);}
    int logRows(){return Math.max(1,(h-98)/11);}
    void pages(int total){
        int y=h-57;
        button(0,y,56,"上一页",()->{page=Math.max(0,page-1);rebuildWidgets();});
        button(60,y,56,"下一页",()->{if(page+1<total||tab==3)page++;rebuildWidgets();});
    }
    @Override protected void init(){
        labels.clear();
        w=Math.min(540,width-24);h=Math.min(330,height-12);
        left=(width-w)/2;top=(height-h)/2;
        String[] tabs={"备料任务","仓库坐标","模型接口","任务明细"};
        for(int i=0;i<4;i++){
            final int t=i;
            button(i*w/4,19,w/4-2,(i==tab?"● ":"")+tabs[i],()->go(t));
        }
        int third=w/3;
        switch(tab){
            case 0 -> {
                button(0,43,w,"选择投影   "+font.plainSubstrByWidth(c.file.isEmpty()?"schematics / *.litematic":c.file,w-74,true),this::selectFiles);
                field(66,"调度指令",c.prompt,0,v->c.prompt=v);
                button(0,90,third-2,c.bridge?"Carpet 假人":"当前账号",()->{c.bridge=!c.bridge;rebuildWidgets();});
                button(third,90,third-2,c.craft?"允许合成":"只取现货",()->{c.craft=!c.craft;rebuildWidgets();});
                button(third*2,90,w-third*2,c.machines?"含设备库存":"仅仓储容器",()->{c.machines=!c.machines;rebuildWidgets();});
                if(c.bridge){
                    field(113,"假人名单",c.bots,55,v->c.bots=v);
                    button(w-51,113,51,"召唤",Client::spawn);
                }else {
                    field(113,"账号分片",c.part,w-124,v->c.part=v);
                    label("单人填 1/1 · 多人如 1/2",132,118,0xFFEFBE78);
                }
                button(0,136,w/2-2,"生成本地清单",()->{Client.prepare(false);go(3);});
                button(w/2,136,w-w/2,"发送给模型",()->{Client.prepare(true);go(3);});
                button(0,159,w/2-2,"只盘点库存",()->{Client.dispatch(false);if(c.bridge)go(3);});
                button(w/2,159,w-w/2,"确认执行",()->{Client.dispatch(true);if(c.bridge)go(3);});
            }
            case 1 -> {
                field(43,"区块范围",c.area,52,v->c.area=v);
                button(w-48,43,48,"当前",()->{
                    Client.world();var p=minecraft.player.blockPosition();
                    String one=(p.getX()>>4)+" "+(p.getZ()>>4);
                    c.area=one+" "+one;rebuildWidgets();
                });
                field(66,"工作台",c.table,0,v->c.table=v);
                field(89,"收货箱",c.dest,0,v->c.dest=v);
                field(112,"空盒放置位",c.pad,0,v->c.pad=v);
                label("区块填最小 X Z 最大 X Z，其余填方块 X Y Z",0,140,0xFFBED3DB);
                label("收货箱留空送自己。放置位仅当前账号使用",0,156,0xFFBED3DB);
                label("工作台与放置位须在可达范围，避免机器区",0,172,0xFFEFBE78);
            }
            case 2 -> {
                field(43,"完整 URL",c.api,0,v->{if(!v.equals(c.api)){c.key="";}c.api=v;});
                field(66,"模型名",c.model,0,v->c.model=v);
                var key=field(89,"会话密钥",c.key,0,v->c.key=v);
                key.addFormatter((s,i)->FormattedCharSequence.forward("*".repeat(s.length()),Style.EMPTY));
                label("使用兼容 Chat Completions 的完整地址",0,116,0xFFBED3DB);
                label("例如 http://127.0.0.1:11434/v1/chat/completions",0,130,0xFFBED3DB);
                label("密钥仅本次游戏使用，更改地址后请重新输入",0,145,0xFFBED3DB);
                label("发送指令、物品 ID 和数量、假人名与合成开关",0,161,0xFFEFBE78);
            }
            case 3 -> pages(1);
            case 4 -> {
                int n=rows();
                if(files.isEmpty())label("schematics 下没有投影文件",0,48,0xFFEFBE78);
                for(int i=0;i<n&&page*n+i<files.size();i++){
                    String f=files.get(page*n+i);
                    button(0,42+i*20,w,font.plainSubstrByWidth(f,w-16,true),()->{c.file=f;go(0);});
                }
                pages((files.size()+n-1)/n);
                label("第 "+(page+1)+" 页 · "+files.size()+" 个投影",124,h-52,0xFFBED3DB);
            }
        }
        button(w-155,h-23,66,"停止任务",Client::stop);
        button(w-85,h-23,85,"保存并关闭",this::onClose);
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float partial){
        super.extractRenderState(g,mx,my,partial);
        g.text(font,"BoxCrew  /  投影备料",left,top+4,0xFF75E6C0);
        String mode=c.bridge?"CARPET":"LOCAL";
        g.text(font,mode,left+w-font.width(mode),top+4,0xFFA5BBC6);
        for(var l:labels)g.text(font,font.plainSubstrByWidth(l.value,w-l.x),left+l.x,top+l.y,l.color);
        if(tab==3){
            var lines=font.split(Component.literal(Client.details.isEmpty()?"还没有任务":Client.details),w-4);
            int n=logRows(),count=Math.max(1,(lines.size()+n-1)/n);
            page=Math.min(count-1,page);
            for(int i=0;i<n && i+page*n<lines.size();i++)
                g.text(font,lines.get(page*n+i),left+1,top+42+i*11,i==0?0xFF75E6C0:0xFFE3EDF1);
            g.text(font,(page+1)+" / "+count,left+125,top+h-52,0xFFBED3DB);
        }
        g.text(font,font.plainSubstrByWidth(Client.status,w-2),left,top+h-35,0xFFEFCE8C);
        g.text(font,"F7 面板   F8 停止",left,top+h-18,0xFFA5BBC6);
    }
}
