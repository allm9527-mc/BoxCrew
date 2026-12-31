package boxcrew;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class Web implements AutoCloseable {
    final Hub hub;
    final Path dir;
    final String secret,bind;
    final int port;
    volatile Provider.Config config;
    HttpsServer http;
    final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
    final Map<String,Long> sessions=new ConcurrentHashMap<>();
    final Map<String,ArrayDeque<Long>> attempts=new ConcurrentHashMap<>();
    final Semaphore clients=new Semaphore(12),pulls=new Semaphore(2);
    static final SecureRandom rng=new SecureRandom();
    static String token(){byte[] b=new byte[32];rng.nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    static void owner(Path p,boolean folder)throws IOException{
        if(p.getFileSystem().supportedFileAttributeViews().contains("posix"))
            Files.setPosixFilePermissions(p,PosixFilePermissions.fromString(folder?"rwx------":"rw-------"));
    }
    void write(String name,String contents)throws IOException{
        var tmp=Files.createTempFile(dir,".tmp-",null);
        try{
            owner(tmp,false);Files.writeString(tmp,contents);
            try{Files.move(tmp,dir.resolve(name),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
            catch(AtomicMoveNotSupportedException e){Files.move(tmp,dir.resolve(name),StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(tmp);}
    }
    String privateValue(String name)throws IOException{
        var file=dir.resolve(name);
        if(Files.notExists(file))write(name,token()+"\n");
        owner(file,false);String value=Files.readString(file).strip();
        if(value.length()<32)throw new IOException("Invalid secret");
        return value;
    }
    Web(Hub hub,Path dir)throws Exception{
        this.hub=hub;this.dir=Files.createDirectories(dir);owner(dir,true);
        String ip=System.getenv().getOrDefault("BOXCREW_WEB_BIND",hub.server.getLocalIp());
        bind=ip==null||ip.isBlank()||ip.equals("0.0.0.0")||ip.equals("::")?"127.0.0.1":ip;
        port=Integer.parseInt(System.getenv().getOrDefault("BOXCREW_WEB_PORT","9529"));
        secret=privateValue("admin-token");
        var file=dir.resolve("provider.json");
        if(Files.notExists(file))write("provider.json",BoxCrew.JSON.toJson(Provider.Config.defaults()));
        owner(file,false);
        config=Provider.Config.defaults().update(JsonParser.parseString(Files.readString(file)).getAsJsonObject());
    }
    SSLContext tls()throws Exception{
        String pass=privateValue("store-password");
        var path=dir.resolve("admin.p12");
        if(Files.notExists(path)){
            String ip=InetAddress.getByName(bind).getHostAddress();
            var tool=Path.of(System.getProperty("java.home"),"bin",File.separatorChar=='\\'?"keytool.exe":"keytool");
            var pb=new ProcessBuilder(tool.toString(),"-genkeypair","-alias","boxcrew","-keyalg","EC","-groupname","secp256r1",
                "-dname","CN=BoxCrew","-validity","730","-ext","SAN=IP:"+ip+",DNS:localhost",
                "-keystore",path.toString(),"-storetype","PKCS12","-storepass:env","BC_STORE_PASS","-noprompt");
            pb.environment().put("BC_STORE_PASS",pass);
            var p=pb.redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if(!p.waitFor(20,TimeUnit.SECONDS)||p.exitValue()!=0){p.destroyForcibly();throw new IOException("keytool");}
        }
        owner(path,false);
        var store=KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(path)){store.load(in,pass.toCharArray());}
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(store,pass.toCharArray());
        var ctx=SSLContext.getInstance("TLS");ctx.init(km.getKeyManagers(),null,rng);
        var cert=store.getCertificate(store.aliases().nextElement());
        write("fingerprint.txt",HexFormat.ofDelimiter(":").withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()))+"\n");
        return ctx;
    }
    void start()throws Exception{
        SSLContext tls=tls();
        http=HttpsServer.create(new InetSocketAddress(bind,port),32);
        http.setHttpsConfigurator(new HttpsConfigurator(tls));
        http.createContext("/",this::handle);http.setExecutor(executor);http.start();
        Hub.LOGGER.info("BoxCrew Web listening on https://{}:{} (config/boxcrew-web)",bind,port);
    }
    public void close(){sessions.clear();if(http!=null)http.stop(0);executor.shutdownNow();}
    static void response(HttpExchange x,int code,Object data)throws IOException{
        byte[] b=BoxCrew.JSON.toJson(data).getBytes(UTF_8);
        x.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        x.sendResponseHeaders(code,b.length);x.getResponseBody().write(b);
    }
    static void error(HttpExchange x,int code,String text)throws IOException{response(x,code,Map.of("error",text));}
    static String session(HttpExchange x){
        for(var line:x.getRequestHeaders().getOrDefault("Cookie",List.of()))
            for(String part:line.split(";"))if(part.trim().startsWith("__Host-bc="))return part.trim().substring(10);
        return "";
    }
    boolean valid(String token){return sessions.getOrDefault(token,0L)>System.currentTimeMillis();}
    void login(HttpExchange x,JsonObject data)throws IOException{
        long now=System.currentTimeMillis();
        String ip=x.getRemoteAddress().getAddress().getHostAddress();
        if(attempts.size()>2048)attempts.clear();
        var list=attempts.computeIfAbsent(ip,k->new ArrayDeque<>());
        synchronized(list){
            while(!list.isEmpty()&&now-list.peekFirst()>60000)list.removeFirst();
            if(list.size()>=8){error(x,429,"尝试次数过多，请稍后再试");return;}
            if(!MessageDigest.isEqual(secret.getBytes(UTF_8),data.get("token").getAsString().strip().getBytes(UTF_8))){
                list.add(now);error(x,401,"管理令牌不正确");return;
            }
            list.clear();
        }
        sessions.values().removeIf(expiry->expiry<now);
        if(sessions.size()>=32){error(x,429,"管理会话过多");return;}
        String id=token();sessions.put(id,now+8*3600000L);
        x.getResponseHeaders().set("Set-Cookie","__Host-bc="+id+"; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=28800");
        response(x,200,Map.of("ok",true));
    }
    Map<String,Object> counters(){
        var data=new LinkedHashMap<String,Object>();
        data.put("version",Hub.VERSION);data.put("config",config.visible());data.put("running",hub.pool.getActiveCount());
        data.put("queued",hub.pool.getQueue().size());
        return data;
    }
    Map<String,Object> state(){
        var data=counters();
        var tasks=new ArrayList<Map<String,Object>>();
        for(var t:hub.log)tasks.add(t.view());
        Collections.reverse(tasks);data.put("tasks",tasks);
        return data;
    }
    void events(HttpExchange x,String id)throws IOException{
        if(!clients.tryAcquire()){error(x,429,"已达到查看会话上限");return;}
        try{
            x.getResponseHeaders().set("Content-Type","text/event-stream; charset=utf-8");
            x.sendResponseHeaders(200,0);
            var out=x.getResponseBody();
            Map<Long,Map<String,Object>> prev=Map.of();
            Map<String,Object> lastCounters=Map.of();
            for(int i=0;valid(id)&&i<2400;i++){
                var info=counters();
                var snapshot=new LinkedHashMap<Long,Map<String,Object>>();
                var changed=new ArrayList<Map<String,Object>>();
                for(var it=hub.log.descendingIterator();it.hasNext();){
                    var t=it.next();var view=t.view();snapshot.put(t.id,view);
                    if(!view.equals(prev.get(t.id)))changed.add(view);
                }
                if(!info.equals(lastCounters)||!changed.isEmpty()||prev.size()!=snapshot.size()){
                    var packet=new LinkedHashMap<>(info);
                    packet.put("ids",snapshot.keySet());packet.put("changed",changed);
                    out.write(("data: "+BoxCrew.JSON.toJson(packet)+"\n\n").getBytes(UTF_8));out.flush();
                    prev=snapshot;lastCounters=info;
                }
                else if(i%40==0){out.write(": ping\n\n".getBytes(UTF_8));out.flush();}
                try{Thread.sleep(350);}catch(InterruptedException e){return;}
            }
        }finally{clients.release();}
    }
    synchronized Object save(JsonObject input)throws Exception{
        var cfg=config.update(input);
        write("provider.json",BoxCrew.JSON.toJson(cfg));
        config=cfg;hub.resize(cfg.parallel());
        return cfg.visible();
    }
    void handle(HttpExchange x)throws IOException{
        try{
            var response=x.getResponseHeaders();
            response.set("Cache-Control","no-store");
            response.set("X-Content-Type-Options","nosniff");
            response.set("Referrer-Policy","no-referrer");
            response.set("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            var path=x.getRequestURI().getPath();var headers=x.getRequestHeaders();
            boolean post=x.getRequestMethod().equals("POST");
            if(!post&&!x.getRequestMethod().equals("GET")){error(x,405,"不支持的请求");return;}
            if(!post&&Set.of("/","/app.js","/app.css","/mark.svg").contains(path)){
                String file=path.equals("/")?"/index.html":path;
                try(var in=Web.class.getResourceAsStream("/web"+file)){
                    byte[] b=Objects.requireNonNull(in).readAllBytes();
                    response.set("Content-Type",(file.endsWith(".js")?"text/javascript":file.endsWith(".css")?"text/css":file.endsWith(".svg")?"image/svg+xml":"text/html")+"; charset=utf-8");
                    x.sendResponseHeaders(200,b.length);x.getResponseBody().write(b);return;
                }
            }
            if(!path.startsWith("/api/")){error(x,404,"接口不存在");return;}
            var origin=headers.getFirst("Origin");
            if(origin!=null&&!origin.equalsIgnoreCase("https://"+headers.getFirst("Host"))){error(x,403,"来源不匹配");return;}
            if(post&&(!"1".equals(headers.getFirst("X-BoxCrew"))||
                !Objects.toString(headers.getFirst("Content-Type"),"").startsWith("application/json"))){error(x,403,"请从管理页提交");return;}
            String id=session(x);boolean login=path.equals("/api/login")&&post;
            if(!login&&!valid(id)){error(x,401,"请登录");return;}
            if(!post){
                switch(path){
                    case "/api/state" -> response(x,200,state());
                    case "/api/fleet" -> response(x,200,hub.game(()->Hub.facts(hub.server)));
                    case "/api/players" -> response(x,200,hub.game(hub::players));
                    case "/api/events" -> events(x,id);
                    default -> error(x,404,"接口不存在");
                }
                return;
            }
            byte[] input=x.getRequestBody().readNBytes(16385);
            if(input.length>16384){error(x,413,"请求过长");return;}
            var data=JsonParser.parseString(new String(input,UTF_8)).getAsJsonObject();
            if(login){login(x,data);return;}
            Object result;
            switch(path){
                case "/api/logout" -> {sessions.remove(id);response.set("Set-Cookie","__Host-bc=; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=0");result=true;}
                case "/api/provider" -> result=save(data);
                case "/api/models" -> {
                    if(!pulls.tryAcquire()){error(x,429,"正在拉取模型，请稍后再试");return;}
                    try{result=Provider.models(config.update(data));}finally{pulls.release();}
                }
                case "/api/ask" -> result=Map.of("id",hub.ask(data.get("prompt").getAsString(),data.has("parent")?data.get("parent").getAsLong():0));
                case "/api/cancel" -> {hub.cancel(data.get("id").getAsLong());result=true;}
                case "/api/permission" -> {
                    String who=data.get("who").getAsString().strip(),mode=data.get("mode").getAsString();
                    if(!Set.of("STORAGE","MACHINES","DENY","DEFAULT").contains(mode))throw new Provider.Problem("权限选项错误");
                    result=hub.game(()->Access.update(hub.server,who,mode));
                }
                default -> {error(x,404,"接口不存在");return;}
            }
            response(x,200,result);
        }catch(Provider.Problem p){if(x.getResponseCode()<0)error(x,400,p.getMessage());}
        catch(Exception e){if(x.getResponseCode()<0)error(x,400,"操作失败，请检查填写的参数或服务端配置");}
        finally{x.close();}
    }
}
