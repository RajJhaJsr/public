package com.example.evaluation.tools;

import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import static com.example.evaluation.tools.ToolSupport.*;

/** Owns exactly the JVM it starts; existing applications are never stopped. */
public final class SpringProcess implements AutoCloseable {
    private final Process process;
    public final String baseUrl;
    public SpringProcess(String mode, boolean langfuse, int port, Path dataDir) throws Exception {
        try (var socket=new java.net.ServerSocket()) { socket.bind(new InetSocketAddress("127.0.0.1",port)); }
        require(Files.isRegularFile(APP_JAR),"Build first: mvnw verify");
        baseUrl="http://127.0.0.1:"+port;
        var command=List.of(javaExecutable(),"-Xms32m","-Xmx256m","-XX:MaxMetaspaceSize=192m","-XX:ReservedCodeCacheSize=64m","-XX:+UseSerialGC","-jar",APP_JAR.toString(),
                "--server.port="+port,"--lab.read-timeout-seconds=240");
        Path log = ROOT.resolve("target/java-" + dataDir.getFileName() + ".log");
        var builder=new ProcessBuilder(command).directory(ROOT.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        var env=builder.environment(); env.put("LAB_MODE",mode); env.put("LANGFUSE_ENABLED",String.valueOf(langfuse));
        env.put("LAB_DATA_DIR", dataDir.toAbsolutePath().toString());
        env.put("LANGFUSE_CAPTURE_CONTENT","true");
        if (langfuse) {
            var c=new LocalLangfuse().init();
            env.put("LANGFUSE_BASE_URL",text(c,"url"));env.put("LANGFUSE_PUBLIC_KEY",text(c,"publicKey"));env.put("LANGFUSE_SECRET_KEY",text(c,"secretKey"));
            env.put("GENERATOR_MODEL",text(c,"generatorModel"));env.put("JUDGE_MODEL",text(c,"judgeModel"));
            env.put("GENERATOR_BASE_URL","http://127.0.0.1:11434");env.put("JUDGE_BASE_URL","http://127.0.0.1:11434");
        }
        process=builder.start();
        try {
            poll("Spring "+mode,()-> {
                require(process.isAlive(), "Spring exited; inspect " + log);
                var status=api("/status");
                return text(status,"mode").equals(mode.equals("demo")?"DEMO_SCRIPTED":"OLLAMA_LIVE") ? status : null;
            },90,1000);
        } catch (Exception e) { close(); throw e; }
    }
    public JsonNode api(String path) throws Exception { return api(path,null); }
    public JsonNode api(String path,Object body) throws Exception { return request(baseUrl+"/api/ops"+path,body==null?"GET":"POST",body,Map.of(),600); }
    public int waitFor() throws InterruptedException { return process.waitFor(); }
    @Override public void close() {
        if (!process.isAlive()) return;
        process.destroy();
        try { if (!process.waitFor(10,TimeUnit.SECONDS)) { process.destroyForcibly(); process.waitFor(10,TimeUnit.SECONDS); } }
        catch (InterruptedException e) { process.destroyForcibly(); Thread.currentThread().interrupt(); }
    }
}
