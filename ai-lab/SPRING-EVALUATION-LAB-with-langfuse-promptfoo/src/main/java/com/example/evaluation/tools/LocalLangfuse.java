package com.example.evaluation.tools;

import tools.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import static com.example.evaluation.tools.ToolSupport.*;

/** Docker lifecycle and generated local credentials; existing credentials and volumes are preserved. */
public final class LocalLangfuse {
    private final Path root;
    private final Path local;
    public LocalLangfuse() { this(ROOT); }
    public LocalLangfuse(Path root) { this.root=root; this.local=root.resolve(".local"); }
    public Path local() { return local; }
    public JsonNode config() throws Exception { return read(local.resolve("langfuse.json")); }
    public JsonNode init() throws Exception {
        Files.createDirectories(local);
        Path file=local.resolve("langfuse.json");
        if (!Files.exists(file)) {
            var values=new LinkedHashMap<String,Object>();
            values.putAll(Map.of("url","http://localhost:3000","projectId","spring-evaluation-lab","orgId","evaluation-lab",
                    "email","learner@evaluation.local","password","Lab!"+hex(16),"publicKey","pk-lf-"+UUID.randomUUID(),"secretKey","sk-lf-"+UUID.randomUUID()));
            for (String key:List.of("postgresPassword","clickhousePassword","redisPassword","minioPassword","salt","encryptionKey","nextauthSecret")) values.put(key,hex(32));
            values.putAll(Map.of("generatorModel","qwen2.5:1.5b","judgeModel","qwen2.5:1.5b","comparisonModel","qwen2.5:0.5b"));
            save(file,values);
        }
        var c=config();
        var variables=new LinkedHashMap<String,String>();
        variables.putAll(Map.of("LANGFUSE_PORT","3000","MINIO_PORT","9090","OLLAMA_PORT","11434"));
        Map.ofEntries(Map.entry("POSTGRES_PASSWORD","postgresPassword"),Map.entry("CLICKHOUSE_PASSWORD","clickhousePassword"),
                Map.entry("REDIS_PASSWORD","redisPassword"),Map.entry("MINIO_PASSWORD","minioPassword"),Map.entry("LANGFUSE_SALT","salt"),
                Map.entry("LANGFUSE_ENCRYPTION_KEY","encryptionKey"),Map.entry("NEXTAUTH_SECRET","nextauthSecret"),
                Map.entry("LANGFUSE_PUBLIC_KEY","publicKey"),Map.entry("LANGFUSE_SECRET_KEY","secretKey"),
                Map.entry("LANGFUSE_USER_EMAIL","email"),Map.entry("LANGFUSE_USER_PASSWORD","password"))
                .forEach((key,value)->variables.put(key,text(c,value)));
        writeNew(local.resolve("langfuse.env"),variables.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("\n"))+"\n");
        writeNew(local.resolve("LANGFUSE-LOGIN.txt"),"Local Langfuse learning environment\nURL: "+text(c,"url")+"\nEmail: "+text(c,"email")+"\nPassword: "+text(c,"password")+"\nKeep .local/ out of Git.\n");
        writeNew(local.resolve("langfuse-spring.properties"),"# Generated local credentials; never commit.\nlocal.langfuse.public-key="+text(c,"publicKey")+"\nlocal.langfuse.secret-key="+text(c,"secretKey")+"\n");
        return c;
    }
    private static void writeNew(Path file,String content) throws Exception {
        try { Files.writeString(file,content,StandardOpenOption.CREATE_NEW); } catch (FileAlreadyExistsException ignored) {}
    }
    private static String hex(int size) { var bytes=new byte[size]; new SecureRandom().nextBytes(bytes); return HexFormat.of().formatHex(bytes); }
    public JsonNode api(String path) throws Exception { return api("GET",path,null); }
    public JsonNode api(String method,String path,Object body) throws Exception {
        var c=config();
        String auth=Base64.getEncoder().encodeToString((text(c,"publicKey")+":"+text(c,"secretKey")).getBytes(StandardCharsets.UTF_8));
        return request(text(c,"url")+path,method,body,Map.of("Authorization","Basic "+auth),180);
    }
    public List<String> compose(String... args) {
        var command=new ArrayList<>(List.of("docker","compose","--project-name","spring-evaluation-langfuse",
                "--env-file",local.resolve("langfuse.env").toString(),"-f",root.resolve("infra/langfuse/compose.yaml").toString()));
        command.addAll(List.of(args)); return command;
    }
    public void up() throws Exception {
        init(); success(run(compose("config","--quiet"),Map.of()),"Compose validation");
        success(run(compose("up","-d"),Map.of()),"Compose up");
        poll("Langfuse authenticated API",()->api("/api/public/projects"),600,2000);
        System.out.println("Langfuse ready at "+text(config(),"url")+"; login: .local/LANGFUSE-LOGIN.txt");
    }
    public void models() throws Exception {
        var c=init();
        for (String key:List.of("generatorModel","comparisonModel")) success(run(compose("exec","-T","ollama","ollama","pull",text(c,key)),Map.of()),"Model pull");
    }
    public void idle() throws Exception {
        var c=config(); var loaded=request("http://127.0.0.1:11434/api/ps","GET",null,Map.of(),30);
        for (var model:list(loaded.path("models"))) if (Set.of(text(c,"generatorModel"),text(c,"comparisonModel")).contains(text(model,"name")))
            request("http://127.0.0.1:11434/api/generate","POST",Map.of("model",text(model,"name"),"keep_alive",0,"stream",false),Map.of(),30);
        System.out.println("Lab models unloaded; installed weights and Langfuse data remain available.");
    }
}
