package boxcrew;

import java.io.*;
import java.util.*;
import java.util.regex.*;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

/** Use the active Minecraft resource language. Never change game options or translate protocol data. */
final class Lang {
    private Lang(){}
    static String ui(String name,Object... args){
        return Component.translatable("boxcrew.ui."+name,args).getString();
    }
    static String prompt(String original){
        return Settings.DEFAULT_PROMPT.equals(original)?ui("prompt_default"):original;
    }

    // v2 status messages are plain text. Match whole fields against the bundled wire vocabulary,
    // independently of client resource packs. Substitutions are data, never format strings.
    private record Template(String key,String source,Pattern pattern){}
    private static final Map<String,String> fixed=new HashMap<>();
    private static final List<Template> formats=new ArrayList<>();
    static {
        try(var input=Lang.class.getResourceAsStream("/assets/boxcrew/lang/zh_cn.json")){
            if(input!=null)Language.loadFromJson(input,(key,source)->{
                if(!key.startsWith("boxcrew.msg."))return;
                if(!source.contains("%s")){fixed.put(source,key);return;}
                var fields=source.split("%s",-1);
                var regex=new StringJoiner("(.+?)");
                for(String field:fields)regex.add(Pattern.quote(field));
                formats.add(new Template(key,source,Pattern.compile(regex.toString())));
            });
            // Specific formats such as "delivered N boxes" must precede the plain "N boxes".
            formats.sort(Comparator.comparingInt((Template t)->t.source.length()).reversed());
        }catch(IOException ex){throw new UncheckedIOException(ex);}
    }
    static Component field(String raw){
        String key=fixed.get(raw);
        if(key!=null)return Component.translatableWithFallback(key,raw);
        if(raw.chars().noneMatch(c->c>0x2fff))return Component.literal(raw);
        for(var t:formats){
            var match=t.pattern.matcher(raw);
            if(!match.matches())continue;
            Object[] args=new Object[match.groupCount()];
            for(int i=0;i<args.length;i++)args[i]=match.group(i+1);
            if(t.key.equals("boxcrew.msg.recipe")&&args.length==2){
                String alternatives=String.valueOf(args[1]);
                var pieces=alternatives.split(" 等=",-1);
                var ingredient=Component.literal(pieces[0]);
                for(int i=1;i<pieces.length;i++)ingredient.append(Component.translatableWithFallback("boxcrew.recipe.or"," 等")).append("="+pieces[i]);
                args[1]=ingredient;
            }
            return Component.translatableWithFallback(t.key,t.source,args);
        }
        return Component.literal(raw);
    }
    static Component feedback(String raw){
        // Leave any model-generated question intact, including punctuation and user content.
        int revoked=raw.indexOf("。权限变化，任务已停止");
        if(revoked>=0)return Component.empty().append(fields(raw.substring(0,revoked)))
            .append(Component.translatableWithFallback("boxcrew.access.changed","。权限变化，任务已停止"))
            .append(fields(raw.substring(revoked+"。权限变化，任务已停止".length())));
        int ask=raw.indexOf("模型询问 · ");
        if(ask>=0)return Component.empty().append(fields(raw.substring(0,ask)+"模型询问")).append(raw.substring(ask+"模型询问".length()));
        return fields(raw);
    }
    private static Component fields(String raw){
        var result=Component.empty();
        int start=0;
        var parts=SEPARATOR.matcher(raw);
        while(parts.find()){
            result.append(field(raw.substring(start,parts.start()))).append(parts.group());
            start=parts.end();
        }
        return result.append(field(raw.substring(start)));
    }
    private static final Pattern SEPARATOR=Pattern.compile(" · |\\n");
    static Component chat(String status){
        return Component.translatable("boxcrew.ui.chat_prefix",feedback(status));
    }
    static Component admin(String text){
        return Component.literal("[BoxCrew] ").append(feedback(text));
    }
}