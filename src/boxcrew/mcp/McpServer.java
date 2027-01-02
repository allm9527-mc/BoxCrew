package boxcrew.mcp;

import com.google.gson.*;
import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.zip.*;

/** MCP JSON-RPC endpoint shared by the in-process model client and a separate stdio host.
 * Reads class files with the JDK parser. No target class is loaded, linked or initialized. */
public final class McpServer {
    private static final Gson G=new GsonBuilder().disableHtmlEscaping().create();
    private static final String VERSION="2025-11-25";
    private final Path mods;
    private final Supplier<String> snapshot;
    private final boolean allowCode;
    private boolean initialized,ready;
    private Map<String,Jar> index;
    private record Jar(Path file,String version){}
    private final List<Map<String,Object>> tools=new ArrayList<>();

    public McpServer(Path mods,Supplier<String> snapshot,boolean allowCode){
        this.mods=mods.toAbsolutePath().normalize();
        this.snapshot=snapshot;this.allowCode=allowCode;
        tool("list_mods","List Fabric mod IDs and versions from top-level JARs. Not all may be loaded.",List.of(),"offset");
        tool("warehouse_state","Read the material list, workbench positions and last real client inventory scan. Cached counts may be stale. section may be materials, lastClientScan, packedPreviewOnly (inside boxes, not available stock), workbenchesNearby or summary.",List.of(),"section","offset");
        if(allowCode){
            tool("find_classes","Find Java class names in a mod JAR by substring. Use the exact mod ID from list_mods.",List.of("mod"),"mod","query","offset");
            tool("read_method","Inspect a class in the selected mod. Omit method for signatures. With method, return JVM instructions, field accesses and calls. String literals omitted. offset counts lines.",List.of("mod","className"),"mod","className","method","offset");
        }
    }
    private void tool(String name,String description,List<String> required,String... fields){
        var props=new LinkedHashMap<String,Object>();
        for(var field:fields)props.put(field,field.equals("offset")?Map.of("type","integer","minimum",0):Map.of("type","string","maxLength",320));
        tools.add(Map.of("name",name,"description",description,"inputSchema",Map.of("type","object","properties",props,
            "required",required,"additionalProperties",false),"annotations",Map.of("readOnlyHint",true,"openWorldHint",false)));
    }
    private static byte[] read(ZipFile z,String name,int limit)throws IOException{
        ZipEntry entry=z.getEntry(name);
        if(entry==null||entry.isDirectory()||entry.getSize()>limit)throw new IOException("Entry missing or too large");
        try(var in=z.getInputStream(entry)){
            byte[] data=in.readNBytes(limit+1);
            if(data.length>limit)throw new IOException("Entry too large");
            return data;
        }
    }
    private Map<String,Jar> index()throws IOException{
        if(index!=null)return index;
        var result=new TreeMap<String,Jar>();
        try(var files=Files.list(mods)){
            for(var file:files.filter(f->f.getFileName().toString().endsWith(".jar")&&Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS)).sorted().limit(2048).toList()){
                try(var jar=new ZipFile(file.toFile())){
                    var metadata=JsonParser.parseString(new String(read(jar,"fabric.mod.json",262144),StandardCharsets.UTF_8)).getAsJsonObject();
                    String id=metadata.get("id").getAsString(),version=metadata.get("version").getAsString();
                    if(id.matches("[a-z0-9_-]{2,64}")&&version.length()<100)result.putIfAbsent(id,new Jar(file,version));
                }catch(IOException|RuntimeException ignored){/* not a top-level Fabric mod */}
            }
        }
        return index=result;
    }
    private static String arg(JsonObject args,String field){
        String v=args.has(field)?args.get(field).getAsString():"";
        if(v.length()>320||v.indexOf('\0')>=0)throw new IllegalArgumentException();
        return v;
    }
    private static String page(List<String> lines,int off){
        StringBuilder b=new StringBuilder();
        int i=off;
        while(i<lines.size()&&i-off<100){
            String line=lines.get(i);
            if(b.length()+line.length()>6500)break;
            b.append(line).append('\n');i++;
        }
        if(i<lines.size())b.append("next offset=").append(i);
        return b.isEmpty()?"No results":b.toString();
    }
    private static String opcode(Instruction ins){
        String detail=switch(ins){
            case InvokeInstruction i -> i.owner().asInternalName()+"."+i.name().stringValue()+i.type().stringValue();
            case FieldInstruction i -> i.owner().asInternalName()+"."+i.name().stringValue()+" "+i.type().stringValue();
            case LoadInstruction i -> Integer.toString(i.slot());
            case StoreInstruction i -> Integer.toString(i.slot());
            case NewObjectInstruction i -> i.className().asInternalName();
            default -> "";
        };
        return "  "+ins.opcode().name()+(detail.isEmpty()?"":" "+detail.substring(0,Math.min(detail.length(),500)));
    }
    private static String code(ZipFile jar,String clazz,String method,int off)throws IOException{
        if(!clazz.matches("[A-Za-z0-9_$]+(\\.[A-Za-z0-9_$]+)*"))throw new IllegalArgumentException();
        var model=ClassFile.of().parse(read(jar,clazz.replace('.','/')+".class",2_097_152));
        var lines=new ArrayList<String>();
        for(var m:model.methods()){
            var name=m.methodName().stringValue();
            if(!method.isBlank()&&!method.equals(name))continue;
            lines.add(name+m.methodType().stringValue());
            if(!method.isBlank()&&m.code().isPresent()){
                for(var e:m.code().get()){
                    if(e instanceof Instruction ins)lines.add(opcode(ins));
                    if(lines.size()>off+100)break;
                }
            }
            if(lines.size()>off+100)break;
        }
        return page(lines,off);
    }
    private String query(String tool,JsonObject args)throws IOException{
        int off=args.has("offset")?args.get("offset").getAsBigDecimal().intValueExact():0;
        if(off<0||off>100000)throw new IllegalArgumentException();
        if(tool.equals("warehouse_state")){
            String contents=snapshot.get();
            if(contents==null||contents.isBlank())return "No current snapshot. Export from the BoxCrew integrations tab.";
            var o=JsonParser.parseString(contents).getAsJsonObject();
            long age=System.currentTimeMillis()-o.get("created").getAsLong();
            if(age< -5000||age>900_000)return "Snapshot expired. Export a new one.";
            String section=arg(args,"section");
            if(section.isBlank()||section.equals("summary")){
                var out=new JsonObject();
                for(String k:List.of("created","dimension","warehouseChunks","workbench","mode","craft","materialKinds","lastScanTime"))
                    if(o.has(k))out.add(k,o.get(k));
                return G.toJson(out);
            }
            if(!Set.of("materials","lastClientScan","packedPreviewOnly","workbenchesNearby").contains(section))throw new IllegalArgumentException();
            if(!o.has(section))return "No scan available for this area";
            var tree=o.get(section);
            if(!tree.isJsonObject())return G.toJson(tree);
            var obj=tree.getAsJsonObject();
            var lines=new ArrayList<String>();
            if(obj.has("stock")){
                for(String k:List.of("time","containers","emptyBoxes"))lines.add(k+"="+obj.get(k));
                obj=obj.getAsJsonObject("stock");
            }
            obj.entrySet().forEach(e->lines.add(e.getKey()+"="+e.getValue()));
            return page(lines,off);
        }
        if(tool.equals("list_mods"))return page(index().entrySet().stream().map(e->e.getKey()+" "+e.getValue().version).toList(),off);
        if(!allowCode)throw new IllegalArgumentException();
        var selected=index().get(arg(args,"mod"));
        if(selected==null||!Files.isRegularFile(selected.file,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException();
        try(var jar=new ZipFile(selected.file.toFile())){
            return switch(tool){
                case "find_classes" -> {
                    var filter=arg(args,"query").toLowerCase(Locale.ROOT);
                    yield page(jar.stream().map(ZipEntry::getName).filter(n->n.endsWith(".class")&&!n.startsWith("META-INF/"))
                        .map(n->n.substring(0,n.length()-6).replace('/','.')).filter(n->n.toLowerCase(Locale.ROOT).contains(filter))
                        .limit(100000).sorted().toList(),off);
                }
                case "read_method" -> code(jar,arg(args,"className"),arg(args,"method"),off);
                default -> throw new IllegalArgumentException();
            };
        }
    }
    private JsonObject response(JsonElement id,Object value,int code){
        var reply=new JsonObject();
        reply.addProperty("jsonrpc","2.0");reply.add("id",id);
        if(code==0)reply.add("result",G.toJsonTree(value));
        else reply.add("error",G.toJsonTree(Map.of("code",code,"message",value)));
        return reply;
    }
    public JsonObject handle(JsonObject req){
        var id=req.get("id");
        try{
            if(!"2.0".equals(arg(req,"jsonrpc"))||!req.has("method"))return response(id,"Invalid request",-32600);
            String method=req.get("method").getAsString();
            JsonObject p=req.has("params")?req.getAsJsonObject("params"):new JsonObject();
            if(id==null){
                if(initialized&&method.equals("notifications/initialized"))ready=true;
                return null;
            }
            if(method.equals("initialize")){
                initialized=true;
                String v=arg(p,"protocolVersion");
                if(!Set.of(VERSION,"2025-06-18","2025-03-26","2024-11-05").contains(v))v=VERSION;
                return response(id,Map.of("protocolVersion",v,"capabilities",Map.of("tools",Map.of("listChanged",false)),
                    "serverInfo",Map.of("name","boxcrew","version","0.10.0")),0);
            }
            if(method.equals("ping"))return response(id,Map.of(),0);
            if(!ready)return response(id,"Initialize first",-32002);
            if(method.equals("tools/list"))return response(id,Map.of("tools",tools),0);
            if(!method.equals("tools/call"))return response(id,"Unknown method",-32601);
            String name=arg(p,"name");
            if(tools.stream().noneMatch(t->t.get("name").equals(name)))return response(id,"Unknown or disabled tool",-32602);
            var args=p.has("arguments")?p.getAsJsonObject("arguments"):new JsonObject();
            boolean error=false;
            String value;
            try{value=query(name,args);}
            catch(Exception ex){error=true;value="Invalid arguments, unsupported class file or missing data";}
            return response(id,Map.of("content",List.of(Map.of("type","text","text",value)),"isError",error),0);
        }catch(Exception e){return response(id,"Invalid parameters",-32602);}
    }
    private static String readState(Path file){
        try{
            if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>2_000_000)return null;
            return Files.readString(file);
        }catch(IOException e){return null;}
    }
    public static void main(String[] args)throws Exception{
        if(args.length<1)throw new IllegalArgumentException("Usage: McpServer INSTANCE [--code]");
        Path dir=Path.of(args[0]).toRealPath();
        var server=new McpServer(dir.resolve("mods"),()->readState(dir.resolve("config/boxcrew-mcp-state.json")),
            args.length==2&&args[1].equals("--code"));
        var reader=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        var writer=new PrintWriter(new OutputStreamWriter(System.out,StandardCharsets.UTF_8),true);
        for(String line;(line=reader.readLine())!=null;){
            try{
                if(line.length()>262144)throw new IllegalArgumentException();
                JsonObject reply=server.handle(JsonParser.parseString(line).getAsJsonObject());
                if(reply!=null)writer.println(G.toJson(reply));
            }catch(RuntimeException e){writer.println(G.toJson(server.response(null,"Parse error",-32700)));}
        }
    }
}
