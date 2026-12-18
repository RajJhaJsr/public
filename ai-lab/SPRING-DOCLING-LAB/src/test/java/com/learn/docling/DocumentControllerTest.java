package com.learn.docling;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The real Spring context (AppConfig wiring, mock models, SimpleVectorStore, REST endpoints) with only the
 * DoclingClient replaced by a Mockito mock, so no Docker is needed.
 */
@SpringBootTest
@AutoConfigureMockMvc
class DocumentControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    DoclingClient docling;

    @Test
    void uploadThenAsk_overHttp() throws Exception {
        when(docling.toMarkdown(any(Resource.class))).thenReturn(new DoclingClient.Conversion("policy.docx", """
                ## How to make a claim

                You must report a claim to us within 30 days of the loss.
                """, 0.4));

        mvc.perform(multipart("/documents")
                        .file(new MockMultipartFile("file", "policy.docx", "application/octet-stream", new byte[] {1})))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileName").value("policy.docx"))
                .andExpect(jsonPath("$.chunkIds[0]").value("policy.docx#0"));

        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\": \"How many days do I have to report a claim?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value(
                        "You must report a claim to us within 30 days of the loss. [section: How to make a claim]"))
                .andExpect(jsonPath("$.sources[0].chunkId").value("policy.docx#0"));
    }
}
