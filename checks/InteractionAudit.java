import java.io.IOException;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.nio.file.*;
import java.lang.constant.*;
import static java.lang.constant.ConstantDescs.*;
import java.util.*;
import java.util.jar.JarFile;

/** Runs outside the mod on JDK 25. Inspect the actual deliverable, including method references. */
public final class InteractionAudit {
    static final Set<String> forbidden=Set.of(
        "setItem","setCount","setCarried","setSelectedSlot","addItem","removeItem","removeItemNoUpdate",
        "clearContent","replaceWith","setChanged","grow","shrink","split","consume","setBlock","setBlockAndUpdate",
        "removeBlock","destroyBlock","setBlockEntity","removeBlockEntity","addFreshEntity","discard","kill",
        "setPos","setPosRaw","moveTo","snapTo","setDeltaMovement","teleportTo","teleportRelative","setJumping",
        "setXRot","setYRot","setHealth","setGameMode","giveExperiencePoints","withPermission","withMaximumPermission");
    static final Set<String> files=Set.of("boxcrew/Web","boxcrew/Access","boxcrew/Settings","boxcrew/ContextData");
    final SortedSet<String> api=new TreeSet<>();
    int classes;

    static void check(boolean ok,String reason){
        if(!ok)throw new IllegalStateException(reason);
    }
    static void field(String caller,FieldRefEntry ref){
        String owner=ref.owner().asInternalName();
        // Temporary Baritone pathfinding settings. Walker restores them in stop().
        if(caller.equals("boxcrew/Walker")&&owner.equals("baritone/api/Settings$Setting")&&
            ref.name().equalsString("value"))return;
        check(owner.startsWith("boxcrew/"),caller+" writes "+owner+"."+ref.name());
    }
    void method(String caller,MemberRefEntry ref){
        String owner=ref.owner().asInternalName(),name=ref.name().stringValue();
        boolean mc=owner.startsWith("net/minecraft/");
        if(mc){
            check(!forbidden.contains(name)||(owner.equals("net/minecraft/client/gui/Font")&&name.equals("split")),caller+" direct mutation "+owner+"."+name);
            if(name.equals("performPrefixedCommand"))
                check(caller.equals("boxcrew/Travel"),caller+" submitted a command");
        }
        boolean reflection=owner.startsWith("java/lang/reflect/")||owner.startsWith("java/lang/invoke/MethodHandles")
            ||owner.equals("java/lang/Class")&&(name.startsWith("getMethod")||name.startsWith("getDeclared")||name.equals("forName"));
        boolean io=owner.equals("java/nio/file/Files")||owner.equals("java/io/File")||owner.startsWith("java/io/FileOutput")
            ||owner.equals("java/io/RandomAccessFile")||owner.equals("java/io/FileWriter")||owner.equals("java/nio/channels/FileChannel");
        if(owner.equals("java/nio/file/Files")&&(name.startsWith("write")||name.startsWith("delete")||
            name.startsWith("create")||name.startsWith("set")||Set.of("move","copy","newOutputStream").contains(name)))
            check(files.contains(caller),caller+" file mutation "+name);
        if(mc||reflection||io||owner.startsWith("com/mojang/")||owner.startsWith("carpet/")||
            owner.startsWith("net/fabricmc/")||owner.startsWith("baritone/")||owner.startsWith("fi/dy/masa/")||
            owner.startsWith("org/spongepowered/")||owner.startsWith("com/anthonyhilyard/")||owner.startsWith("red/jackf/"))
            api.add(caller+" "+owner+"."+name+ref.type().stringValue());
    }
    void inspect(byte[] data){
        var model=ClassFile.of().parse(data);
        var caller=model.thisClass().asInternalName();
        check(caller.startsWith("boxcrew/"),"Unexpected class "+caller);
        classes++;
        for(var entry:model.constantPool()){
            if(entry instanceof MethodHandleEntry h&&(h.kind()==3||h.kind()==4))field(caller,(FieldRefEntry)h.reference());
            if(entry instanceof MemberRefEntry m&&!(m instanceof FieldRefEntry))method(caller,m);
        }
        for(var m:model.methods())m.code().ifPresent(code->{
            for(var el:code)if(el instanceof FieldInstruction f&&(f.opcode()==Opcode.PUTSTATIC||f.opcode()==Opcode.PUTFIELD))
                field(caller,f.field());
        });
    }
    void scan(Path jar) throws IOException {
        try(var j=new JarFile(jar.toFile())){
            for(var e:Collections.list(j.entries())){
                check(!e.getName().endsWith(".jar"),"Unexpected nested jar");
                if(e.getName().endsWith(".class"))try(var in=j.getInputStream(e)){inspect(in.readAllBytes());}
            }
        }
        check(classes>0&&!api.isEmpty(),"Empty mod or missing game references");
    }
    // Negative tests build inert classfile bytes. These classes are never loaded or run.
    static void rejected(String reason,java.util.function.Consumer<ClassBuilder> example){
        var data=ClassFile.of().build(ClassDesc.of("boxcrew.Probe"),example);
        try{new InteractionAudit().inspect(data);}
        catch(IllegalStateException e){if(e.getMessage().contains(reason))return;throw e;}
        throw new AssertionError("Audit missed "+reason);
    }
    static void selfTest(){
        var stack=ClassDesc.of("net.minecraft.world.item.ItemStack");
        var type=MethodTypeDesc.of(CD_void,CD_int);
        rejected("writes",b->b.withMethodBody("write",type,ClassFile.ACC_STATIC,
            code->code.aconst_null().iload(0).putfield(stack,"count",CD_int).return_()));
        rejected("writes",b->{
            var cp=b.constantPool();
            cp.methodHandleEntry(3,cp.fieldRefEntry(stack,"count",CD_int));
        });
        rejected("setCount",b->{
            var cp=b.constantPool();
            cp.methodHandleEntry(5,cp.methodRefEntry(stack,"setCount",type));
        });
        rejected("setSelectedSlot",b->b.constantPool().methodRefEntry(
            ClassDesc.of("net.minecraft.world.entity.player.Inventory"),"setSelectedSlot",type));
        rejected("teleportTo",b->b.constantPool().methodRefEntry(
            ClassDesc.of("net.minecraft.world.entity.Entity"),"teleportTo",MethodTypeDesc.of(CD_void,CD_double,CD_double,CD_double)));
        rejected("submitted a command",b->b.constantPool().methodRefEntry(
            ClassDesc.of("net.minecraft.commands.Commands"),"performPrefixedCommand",
            MethodTypeDesc.of(CD_void,ClassDesc.of("net.minecraft.commands.CommandSourceStack"),CD_String)));
        System.err.println("Interaction audit self-test OK: 6 forbidden patterns rejected");
    }
    public static void main(String[] args) throws IOException {
        selfTest();
        var audit=new InteractionAudit();
        audit.scan(Path.of(args[0]));
        if(args[1].equals("--list")){audit.api.forEach(System.out::println);return;}
        var reviewed=new TreeSet<>(Files.readAllLines(Path.of(args[1])));
        var extra=new TreeSet<>(audit.api);extra.removeAll(reviewed);
        check(extra.isEmpty(),"Unreviewed calls: "+extra);
        reviewed.removeAll(audit.api);
        check(reviewed.isEmpty(),"Remove obsolete approvals: "+reviewed);
        System.out.printf("Interaction audit OK: %d classes, %d reviewed calls%n",audit.classes,audit.api.size());
    }
}
