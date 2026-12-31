package boxcrew;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.time.Duration;
import java.io.*;
import java.nio.charset.StandardCharsets;
import com.google.gson.*;

/** Dedicated server only. Provider bodies never enter logs, status packets or HTTP errors. */
final class Provider {
    record Config(String base,String model,String key,int parallel,boolean tools,boolean stream,boolean teleport){
        @Override public String toString(){return "Provider[redacted]";}
        boolean ready(){return !model.isBlank()&&(!key.isBlank()||base.startsWith("http://"));}
        Map<String,Object> visible(){
            return Map.of("base",base,"model",model,"hasKey",!key.isBlank(),"parallel",parallel,"tools",tools,"stream",stream,"ready",ready(),"teleport",teleport);
        }
        static Config defaults(){return new Config("https://api.moonshot.cn/v1","","",3,true,true,false);}
        Config update(JsonObject data){
            String url=base(data.get("base").getAsString());
            String id=data.get("model").getAsString().strip();
            String fresh=data.has("key")?data.get("key").getAsString().strip():"";
            int n=data.get("parallel").getAsBigDecimal().intValueExact();
            if(n<1||n>6||!id.matches("[a-zA-Z0-9.:_/@+~-]{0,180}")||!fresh.matches("[!-~]{0,2048}"))
                throw new Problem("模型名称、并发数或密钥格式不正确");
            if(fresh.isEmpty()&&url.equals(base)&&!(data.has("clear")&&data.get("clear").getAsBoolean()))fresh=key;
            return new Config(url,id,fresh,n,data.get("tools").getAsBoolean(),data.get("stream").getAsBoolean(),data.has("teleport")?data.get("teleport").getAsBoolean():teleport);
        }
        private static String base(String raw){
            var uri=Model.endpoint(raw);
            if(uri.getRawPath().contains("%")||!uri.normalize().equals(uri))throw new Problem("接口路径无效");
            return uri.toString().replaceFirst("/+$","").replaceFirst("/(chat/completions|models)$","");
        }
    }
    static final class Problem extends RuntimeException{ Problem(String s){super(s);} }
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER).build();
    static final ScheduledExecutorService CLOCK=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("BoxCrew-deadlines").factory());
    static class Stop {
        volatile boolean cancelled; volatile InputStream stream;
        void stop(){cancelled=true;close();}
        void close(){var in=stream;if(in!=null)try{in.close();}catch(IOException ignored){}}
        void check(){if(cancelled||Thread.currentThread().isInterrupted())throw new CancellationException();}
    }
    interface Tools {
        List<Object> functions();
        void append(JsonArray requests,List<Object> history);
    }
    interface Output {
        void step(String stage);
        void delta(String text);
    }
    private static String text(JsonObject o,String k){return o.has(k)&&!o.get(k).isJsonNull()?o.get(k).getAsString():"";}
    static List<String> models(Config c){
        var reply=request(c,null,new Stop(),null);
        var models=new TreeSet<String>();
        if(!reply.has("data")||!reply.get("data").isJsonArray())throw new Problem("模型列表缺少 data 字段");
        for(var v:reply.getAsJsonArray("data")){
            if(!v.isJsonObject())continue;
            String id=text(v.getAsJsonObject(),"id");
            if(id.matches("[a-zA-Z0-9.:_/@+~-]{1,180}")&&(c.key.isBlank()||!id.contains(c.key)))models.add(id);
            if(models.size()>=1000)break;
        }
        if(models.isEmpty())throw new Problem("接口没有返回可用的模型 ID");
        return List.copyOf(models);
    }
    static JsonObject request(Config cfg,Object payload,Stop stop,Output out){
        stop.check();
        boolean list=payload==null;
        var url=Model.endpoint(cfg.base+(list?"/models":"/chat/completions"));
        var builder=HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(list?20:90)).header("Accept",!list&&cfg.stream?"text/event-stream, application/json":"application/json");
        if(!cfg.key.isEmpty())builder.header("Authorization","Bearer "+cfg.key);
        if(!list)builder.header("Content-Type","application/json")
             .POST(HttpRequest.BodyPublishers.ofString(BoxCrew.JSON.toJson(payload)));
        try{
            var res=HTTP.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
            try(var body=res.body()){
                stop.stream=body;stop.check();
                if(res.statusCode()!=200)throw new Problem("上游接口 HTTP "+res.statusCode()+"，请检查地址、密钥、模型和额度");
                var deadline=CLOCK.schedule(stop::close,list?20:90,TimeUnit.SECONDS);
                try{
                    String mime=res.headers().firstValue("Content-Type").orElse("");
                    if(!list&&mime.toLowerCase(Locale.ROOT).contains("text/event-stream"))return stream(body,stop,out);
                    byte[] data=body.readNBytes(1_000_001);
                    if(data.length>1_000_000)throw new Problem("模型响应过大");
                    var json=JsonParser.parseString(new String(data,StandardCharsets.UTF_8)).getAsJsonObject();
                    if(list)return json;
                    var msg=json.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
                    if(!text(msg,"content").isBlank())out.delta(text(msg,"content"));
                    return msg;
                }finally{deadline.cancel(false);}
            }finally{stop.stream=null;}
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new CancellationException();}
        catch(Problem|CancellationException e){throw e;}
        catch(IOException e){throw new Problem("无法连接模型或请求超时，请检查服务端网络");}
        catch(RuntimeException e){throw new Problem("接口响应格式不兼容");}
    }
    static JsonObject stream(InputStream raw,Stop stop,Output out)throws IOException {
        var input=new BufferedInputStream(raw);
        var bytes=new ByteArrayOutputStream();
        var calls=new TreeMap<Integer,JsonObject>();
        var answer=new StringBuilder();var thought=new StringBuilder();
        boolean ended=false;
        for(int size=0;;){
            stop.check();
            int ch=input.read();
            if(++size>1_000_000||bytes.size()>128000)throw new Problem("流式响应超过限制");
            if(ch>=0&&ch!='\n'){bytes.write(ch);continue;}
            String line=bytes.toString(StandardCharsets.UTF_8).strip();bytes.reset();
            if(ch<0&&line.isEmpty())break;
            if(!line.startsWith("data:"))continue;
            String data=line.substring(5).strip();
            if(data.equals("[DONE]")){ended=true;break;}
            if(data.isBlank())continue;
            var packet=JsonParser.parseString(data).getAsJsonObject();
            if(packet.has("error"))throw new Problem("模型流返回错误");
            var choices=packet.getAsJsonArray("choices");if(choices==null||choices.isEmpty())continue;
            var choice=choices.get(0).getAsJsonObject();var d=choice.getAsJsonObject("delta");
            if(!text(choice,"finish_reason").isBlank())ended=true;
            if(d==null)continue;
            String chunk=text(d,"content");
            if(!chunk.isEmpty()){answer.append(chunk);out.delta(chunk);}
            thought.append(text(d,"reasoning_content"));
            if(d.has("tool_calls")&&d.get("tool_calls").isJsonArray())for(var value:d.getAsJsonArray("tool_calls")){
                var part=value.getAsJsonObject();
                int id=part.has("index")?part.get("index").getAsInt():0;
                if(id<0||id>=8)throw new Problem("工具调用过多");
                var acc=calls.computeIfAbsent(id,i->{var obj=new JsonObject();obj.addProperty("type","function");obj.add("function",new JsonObject());return obj;});
                if(!text(part,"id").isBlank())acc.addProperty("id",text(part,"id"));
                var f=acc.getAsJsonObject("function");
                if(part.has("function"))for(String key:List.of("name","arguments"))f.addProperty(key,text(f,key)+text(part.getAsJsonObject("function"),key));
            }
        }
        if(!ended)throw new Problem("模型流意外中断");
        var msg=new JsonObject();msg.addProperty("role","assistant");msg.addProperty("content",answer.toString());
        if(!thought.isEmpty())msg.addProperty("reasoning_content",thought.toString());
        if(!calls.isEmpty())msg.add("tool_calls",BoxCrew.JSON.toJsonTree(calls.values()));
        return msg;
    }
    static String run(Config cfg,List<Object> messages,Tools tools,Stop stop,Output out){
        if(!cfg.ready())throw new Problem("服主尚未配置模型或密钥");
        int total=0;
        for(int round=0;round<5;round++){
            stop.check();
            out.step("模型推理 · 第 "+(round+1)+" 轮");
            var args=new LinkedHashMap<String,Object>();
            args.put("model",cfg.model);args.put("stream",cfg.stream);args.put("messages",messages);
            if(tools!=null&&cfg.tools&&round<4)args.put("tools",tools.functions());
            var result=request(cfg,args,stop,out);
            stop.check();
            if(result.has("tool_calls")&&result.get("tool_calls").isJsonArray()&&!result.getAsJsonArray("tool_calls").isEmpty()){
                var calls=result.getAsJsonArray("tool_calls");
                if(tools==null||!cfg.tools||round==4||(total+=calls.size())>8)throw new Problem("工具调用超出范围");
                int at=messages.size();out.step("读取工具 · "+calls.size()+" 项");
                tools.append(calls,messages);
                if(result.has("reasoning_content")&&messages.get(at) instanceof JsonObject assistant)
                    assistant.add("reasoning_content",result.get("reasoning_content"));
                continue;
            }
            String answer=text(result,"content").strip();
            if(answer.isBlank()||answer.length()>50000)throw new Problem("模型未提供有效答复");
            return answer;
        }
        throw new Problem("调度超出轮次限制");
    }
}
