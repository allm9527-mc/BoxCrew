package boxcrew.mcp;

import com.google.gson.*;
import java.util.*;

/** MCP client using an in-process JSON-RPC transport. Supports bounded read-only model tool calls. */
public final class ModelTools {
    private static final Gson G=new Gson();
    private final McpServer endpoint;
    private int seq;
    private final List<Object> functions=new ArrayList<>();
    private final Set<String> names=new HashSet<>();
    private int calls;

    public ModelTools(McpServer endpoint){
        this.endpoint=endpoint;
        rpc("initialize",Map.of("protocolVersion","2025-11-25","capabilities",Map.of(),
            "clientInfo",Map.of("name","boxcrew-model","version","0.10.0")));
        endpoint.handle(G.toJsonTree(Map.of("jsonrpc","2.0","method","notifications/initialized")).getAsJsonObject());
        for(var entry:rpc("tools/list",Map.of()).getAsJsonArray("tools")){
            var t=entry.getAsJsonObject();
            String name=t.get("name").getAsString();
            names.add(name);
            functions.add(Map.of("type","function","function",Map.of("name",name,"description",t.get("description"),
                "parameters",t.get("inputSchema"))));
        }
    }
    private JsonObject rpc(String method,Map<String,?> params){
        var req=G.toJsonTree(Map.of("jsonrpc","2.0","id",++seq,"method",method,"params",params)).getAsJsonObject();
        var reply=endpoint.handle(req);
        if(reply==null||reply.has("error")||reply.get("id").getAsInt()!=seq)throw new IllegalArgumentException("MCP request rejected");
        return reply.getAsJsonObject("result");
    }
    public List<Object> functions(){return List.copyOf(functions);}
    public void append(JsonArray requests,List<Object> history){
        if(requests.isEmpty()||calls+requests.size()>8)throw new IllegalArgumentException("Tool call limit");
        var assistant=new JsonObject();assistant.addProperty("role","assistant");assistant.add("tool_calls",requests);
        history.add(assistant);
        for(var e:requests){
            calls++;
            var call=e.getAsJsonObject();var f=call.getAsJsonObject("function");
            String name=f.get("name").getAsString();
            String body=f.get("arguments").getAsString();
            if(!names.contains(name)||body.length()>2048)throw new IllegalArgumentException("Unexpected call");
            var args=JsonParser.parseString(body).getAsJsonObject();
            var r=rpc("tools/call",Map.of("name",name,"arguments",args));
            var text=r.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
            history.add(Map.of("role","tool","tool_call_id",call.get("id").getAsString(),"content",text));
        }
    }
}
