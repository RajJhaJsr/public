package com.example.batch.core;

import java.util.List;

import static com.example.batch.core.Domain.*;

/**
 * Provider-specific asynchronous batch lifecycle, independent of ChatModel.
 */
public interface BatchModelClient {
    Status submit(List<Request> requests) throws Exception;

    Status getStatus(String batchId) throws Exception;

    List<Result> getResults(String batchId) throws Exception;

    Status cancel(String batchId) throws Exception;
}
