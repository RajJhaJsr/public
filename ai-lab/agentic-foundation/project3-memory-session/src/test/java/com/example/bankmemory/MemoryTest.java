package com.example.bankmemory;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.session.EventFilter;
import static org.junit.jupiter.api.Assertions.*;

class MemoryTest {
    @TempDir Path dir;
    @Test void coreContracts()throws Exception{new CoreChecks().run(dir);}
    @Test void noMemory(){var c=ChatClient.builder(StubChatModel.banking()).build();c.prompt().user("Remember ORD-100").call().content();assertEquals("Reference UNKNOWN",c.prompt().user("What is my reference?").call().content());}
    @Test void legacyMemory(){var c=MemoryClients.legacy(StubChatModel.banking());MemoryClients.legacyAsk(c,"a","Remember ORD-100");assertEquals("Reference ORD-100",MemoryClients.legacyAsk(c,"a","What is my reference?"));}
    @Test void nativeMemoryIsolation(){var c=MemoryClients.session(StubChatModel.banking(),MemoryClients.inMemory());MemoryClients.ask(c,"a","Remember ORD-100");assertEquals("Reference UNKNOWN",MemoryClients.ask(c,"b","What is my reference?"));assertEquals("Reference ORD-100",MemoryClients.ask(c,"a","What is my reference?"));}
    @Test void compactionPreservesLog(){var svc=MemoryClients.inMemory();var c=MemoryClients.compacting(StubChatModel.banking(),svc);String id=UUID.randomUUID().toString();for(int i=0;i<9;i++)MemoryClients.ask(c,id,"Discussion "+i);assertTrue(svc.getEvents(id,EventFilter.all()).size()>svc.getActiveMessages(id).size());}
    @Test void realToolLoop()throws Exception{new MemoryLab(MemoryClients.inMemory(),new com.example.bankmemory.core.CheckpointStore(dir)).run("3.7");}
    @Test void factsSurviveCompaction()throws Exception{new MemoryLab(MemoryClients.inMemory(),new com.example.bankmemory.core.CheckpointStore(dir)).run("3.8");}
}
