package com.example.nfr.core;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.opentracingshim.OpenTracingShim;
import io.temporal.client.WorkflowClient;
import io.temporal.opentracing.*;
import io.temporal.serviceclient.*;
import io.temporal.worker.WorkerFactory;
import io.temporal.worker.WorkerFactoryOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class CoreConfiguration {
  @Bean
  TransactionTemplate transactionTemplate(PlatformTransactionManager manager) {
    return new TransactionTemplate(manager);
  }

  @Bean
  @ConditionalOnMissingBean
  WorkflowServiceStubs temporalService(
      @Value("${nfr.temporal.target:localhost:7233}") String target,
      org.springframework.core.env.Environment environment)
      throws javax.net.ssl.SSLException {
    var options = WorkflowServiceStubsOptions.newBuilder().setTarget(target);
    if (environment.getProperty("nfr.temporal.tls", Boolean.class, false)) {
      var tls = io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts.forClient();
      String ca = environment.getProperty("nfr.temporal.ca", ""),
          cert = environment.getProperty("nfr.temporal.cert", ""),
          key = environment.getProperty("nfr.temporal.key", "");
      if (!ca.isBlank()) tls.trustManager(new java.io.File(ca));
      if (!cert.isBlank() && !key.isBlank())
        tls.keyManager(new java.io.File(cert), new java.io.File(key));
      options.setSslContext(tls.build());
    }
    return WorkflowServiceStubs.newServiceStubs(options.build());
  }

  @Bean
  OpenTracingOptions temporalTracing(OpenTelemetry telemetry) {
    return OpenTracingOptions.newBuilder()
        .setTracer(OpenTracingShim.createTracerShim(telemetry))
        .build();
  }

  @Bean
  @ConditionalOnMissingBean
  WorkflowClient workflowClient(
      WorkflowServiceStubs service,
      @Value("${nfr.temporal.namespace:default}") String namespace,
      OpenTracingOptions tracing) {
    return WorkflowClient.newInstance(
        service,
        io.temporal.client.WorkflowClientOptions.newBuilder()
            .setNamespace(namespace)
            .setInterceptors(new OpenTracingClientInterceptor(tracing))
            .build());
  }

  @Bean(destroyMethod = "shutdown")
  WorkerFactory workerFactory(WorkflowClient client, OpenTracingOptions tracing) {
    return WorkerFactory.newInstance(
        client,
        WorkerFactoryOptions.newBuilder()
            .setWorkerInterceptors(new OpenTracingWorkerInterceptor(tracing))
            .build());
  }
}
