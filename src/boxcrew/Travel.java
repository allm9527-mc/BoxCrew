package boxcrew;

import carpet.patches.EntityPlayerMPFake;
import java.util.UUID;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/** The only command submitted by BoxCrew. Always use the job owner's own command source. */
final class Travel {
    private Travel(){}
    static boolean allowed(ServerPlayer owner,EntityPlayerMPFake bot){
        if(!Bridge.teleport()||owner instanceof EntityPlayerMPFake||owner.isSpectator()||
            !owner.isAlive()||owner.isRemoved()||owner.level()!=bot.level()||
            bot.isRemoved()||!bot.isAlive()||!bot.gameMode.isSurvival()||bot.isPassenger()||bot.isVehicle())return false;
        var job=Bridge.assigned(bot.getUUID());
        if(job==null||job.owner!=owner||job.level!=bot.level()||
            job.team.stream().noneMatch(w->w.player==bot&&w.started&&!w.done&&w.member==null))return false;
        var server=owner.level().getServer();
        var online=server.getPlayerList();
        if(online.getPlayer(owner.getUUID())!=owner||online.getPlayer(bot.getUUID())!=bot)return false;
        var src=owner.createCommandSourceStack();
        var node=server.getCommands().getDispatcher().getRoot().getChild("teleport");
        return node!=null&&Commands.LEVEL_GAMEMASTERS.check(src.permissions())&&node.canUse(src);
    }
    static boolean safe(ServerPlayer owner,EntityPlayerMPFake bot,BlockPos pos){
        var level=bot.level();
        if(!BotPath.floor(level,pos)||!owner.mayInteract(level,pos)||!bot.mayInteract(level,pos))return false;
        var bounds=bot.getBoundingBox().move(Vec3.atBottomCenterOf(pos).subtract(bot.position()));
        return level.noCollision(bot,bounds)&&level.getEntities(bot,bounds).isEmpty();
    }
    static String command(UUID actor,BlockPos pos){
        return "teleport "+actor+" "+(pos.getX()+0.5)+" "+pos.getY()+" "+(pos.getZ()+0.5);
    }
    static boolean request(ServerPlayer owner,EntityPlayerMPFake bot,BlockPos pos){
        if(!allowed(owner,bot)||!safe(owner,bot,pos))return false;
        var level=bot.level();
        level.getServer().getCommands().performPrefixedCommand(owner.createCommandSourceStack(),command(bot.getUUID(),pos));
        return bot.level()==level&&bot.position().distanceToSqr(Vec3.atBottomCenterOf(pos))<1.0e-6;
    }
}
