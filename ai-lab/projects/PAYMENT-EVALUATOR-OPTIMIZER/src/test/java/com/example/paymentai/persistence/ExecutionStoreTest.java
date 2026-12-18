package com.example.paymentai.persistence;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"app.mode=demo","spring.datasource.url=jdbc:h2:mem:test_eval_store;DB_CLOSE_DELAY=-1"})
class ExecutionStoreTest {
    @Autowired ExecutionStore store;
    @Autowired JdbcTemplate jdbc;
    @Test void idempotentSubmissionCannotChangeBusinessRequest() {
        String key=UUID.randomUUID().toString();
        String id=store.submit("PAY-1001","cust-a","status?",key);
        assertEquals(id,store.submit("PAY-1001","cust-a","status?",key));
        assertThrows(IllegalStateException.class,()->store.submit("PAY-1002","cust-a","status?",key));
    }
    @Test void duplicateReviewerDecisionDoesNotApply() {
        String id=store.submit("PAY-1003","cust-a","status?",UUID.randomUUID().toString());
        assertTrue(store.claim(id));
        store.complete(id,new com.example.paymentai.domain.Models.Outcome("HUMAN_REVIEW",null,"Conflict",0,1));
        store.openReview(id,"Conflict");
        assertTrue(store.reviewDecision(id,"reviewer1","REJECT","unsupported",null));
        assertFalse(store.reviewDecision(id,"reviewer2","ACCEPT","changed mind","Some text"));
        assertEquals("REVIEW_REJECTED",store.get(id).orElseThrow().state());
    }
}
