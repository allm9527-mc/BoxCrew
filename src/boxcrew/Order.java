package boxcrew;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.properties.ChestType;

record Order(String area, String table, String dest, List<String> bots, boolean craft,
             boolean machines, Map<String,Integer> demand) {
    static int[] numbers(String s,int count){
        if(s.contains("_"))throw new IllegalArgumentException("坐标填写不完整，请补全各轴");
        String[] parts=s.trim().split("[,，\\s]+");
        if(parts.length!=count)throw new IllegalArgumentException("坐标需要 "+count+" 个整数");
        int[] result=new int[count];
        for(int i=0;i<count;i++){
            int v=Integer.parseInt(parts[i]);
            if(v< -29999980||v>29999980)throw new IllegalArgumentException("坐标越界");
            result[i]=v;
        }
        return result;
    }
    static BlockPos pos(String s){
        var p=numbers(s,3);
        return new BlockPos(p[0],p[1],p[2]);
    }
    static String coords(BlockPos pos){return pos.getX()+" "+pos.getY()+" "+pos.getZ();}
    BlockPos target(){return dest.isBlank()?null:pos(dest);}
    BlockPos station(){return pos(table);}
    int[] range(){
        int[] a=numbers(area,4);
        if(a[0]>a[2]||a[1]>a[3]||(long)(a[2]-a[0]+1)*(a[3]-a[1]+1)>64
            ||a[0]< -1874999||a[1]< -1874999||a[2]>1874999||a[3]>1874999)
            throw new IllegalArgumentException("区块范围按最小 X Z、最大 X Z 填写，最多 64 区块");
        return a;
    }
    void validateScope(){
        range(); target();
        if(craft||!bots.isEmpty())station();
        if(bots.size()>8)throw new IllegalArgumentException("请选择 1 至 8 名执行者");
        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for(var n:bots)if(!n.matches("[a-zA-Z0-9_]{1,16}")||!names.add(n))throw new IllegalArgumentException("执行者名称错误或重复");
    }
    void validate(boolean bridge){
        validateScope();
        if(bridge&&bots.isEmpty())throw new IllegalArgumentException("请填写执行者");
        validateItems();
    }
    void validateItems(){
        if(demand.isEmpty()||demand.size()>768)throw new IllegalArgumentException("需要 1 至 768 种材料");
        long sum=0;
        for(var e:demand.entrySet()){
            if(e.getKey().equals("minecraft:air")||!Catalog.id(Catalog.item(e.getKey())).equals(e.getKey())||e.getValue()<=0||e.getValue()>100000000)
                throw new IllegalArgumentException("物品编号或数量无效");
            sum+=e.getValue();
        }
        if(sum>100000000)throw new IllegalArgumentException("任务过大，请分批");
    }
    static boolean ordinary(BlockEntity e){
        return e instanceof ChestBlockEntity || e instanceof BarrelBlockEntity || e instanceof ShulkerBoxBlockEntity;
    }
    static BlockPos partner(Level l,BlockPos p){
        var state=l.getBlockState(p);
        if(state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE)!=ChestType.SINGLE)
            return p.relative(ChestBlock.getConnectedDirection(state));
        return p;
    }
    static void loaded(Level l,BlockPos p){
        if(l.getChunkSource().getChunkNow(p.getX()>>4,p.getZ()>>4)==null)
            throw new IllegalArgumentException("区块未加载 "+(p.getX()>>4)+" "+(p.getZ()>>4));
    }
    List<BlockPos> sources(Level l,boolean local){
        int[] r=range();
        var destPos=target();
        if(destPos!=null)loaded(l,destPos);
        BlockPos other=destPos==null?null:partner(l,destPos);
        var result=new ArrayList<BlockPos>();
        for(int x=r[0];x<=r[2];x++)for(int z=r[1];z<=r[3];z++){
            var c=l.getChunkSource().getChunkNow(x,z);
            if(c==null)throw new IllegalArgumentException("仓库区块未加载 "+x+" "+z);
            for(var e:c.getBlockEntities().values()){
                BlockPos p=e.getBlockPos();
                if(e.isRemoved()||p.equals(destPos)||p.equals(other))continue;
                if(!ordinary(e)&&!(machines && e instanceof BaseContainerBlockEntity))continue;
                if(local){
                    BlockPos half=partner(l,p);
                    if((half.getX()>>4)<r[0]||(half.getX()>>4)>r[2]||(half.getZ()>>4)<r[1]||(half.getZ()>>4)>r[3])
                        throw new IllegalArgumentException("双箱跨越仓库边界 "+coords(p));
                    if(result.contains(half))continue;
                }
                result.add(p);
                if(result.size()>2048)throw new IllegalArgumentException("容器超过 2048 个，请缩小范围");
            }
        }
        result.sort(Comparator.naturalOrder());
        return result;
    }
}
