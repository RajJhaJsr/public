# Dependency versions and upstream references

The lab pins Spring Boot **4.0.9**, Spring AI **2.0.2**, Promptfoo **0.125.1**, and Langfuse **4.75.0 OSS**. Use the project files for version numbers and the running lab's guides for lab-specific behavior. [pom.xml](../pom.xml) · [package.json](../package.json) · [package-lock.json](../package-lock.json) · [compose.yaml](../infra/langfuse/compose.yaml)

## Spring AI and Ollama

| Reference | Use it for |
|---|---|
| [Spring AI evaluation overview](https://docs.spring.io/spring-ai/reference/api/testing.html) | Evaluator concepts. The unversioned page can describe a newer API. |
| [Spring AI 2.0.2 client-chat source artifact](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-client-chat/2.0.2/spring-ai-client-chat-2.0.2-sources.jar) | Exact evaluator builders and prompts for the pinned release |
| [Spring AI 2.0.2 Ollama source artifact](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-ollama/2.0.2/spring-ai-ollama-2.0.2-sources.jar) | Ollama adapter and model options for the pinned release |
| [Ollama llama3.2:3b](https://ollama.com/library/llama3.2:3b), [Qwen 2.5](https://ollama.com/library/qwen2.5) | Model tags used in the standalone and Docker exercises |

The lab's compiled evaluator usage is shown in [BuiltInChecks.java](../src/main/java/com/example/evaluation/BuiltInChecks.java). The [Spring AI learning guide](LEARNING-GUIDE.md) explains the request constructors and builders used here.

## Promptfoo

| Reference | Use it for |
|---|---|
| [HTTP provider](https://www.promptfoo.dev/docs/providers/http/) | Calling the Java provider and keeping response metadata |
| [Webhook assertions](https://www.promptfoo.dev/docs/configuration/expected-outputs/deterministic/#webhook) | Sending assertions to the Java app |
| [LLM rubric](https://www.promptfoo.dev/docs/configuration/expected-outputs/model-graded/llm-rubric/) and [Ollama provider](https://www.promptfoo.dev/docs/providers/ollama/) | Independent local grading in `promptfoo judge` |

## Langfuse and OpenTelemetry

| Reference | Use it for |
|---|---|
| [Docker Compose deployment](https://langfuse.com/self-hosting/deployment/docker-compose) and [headless initialization](https://langfuse.com/self-hosting/administration/headless-initialization) | Upstream deployment and project bootstrap |
| [Langfuse public API](https://langfuse.com/docs/api-and-data-platform/features/public-api) | REST contracts and regional endpoints. The local instance serves its own schema at [/api/openapi.yaml](http://localhost:3000/api/openapi.yaml). |
| [OpenTelemetry export](https://langfuse.com/integrations/native/opentelemetry) and [experiment spans](https://langfuse.com/integrations/native/opentelemetry/experiments) | Ingesting Java spans and linking experiment items |
| [Langfuse datasets](https://langfuse.com/docs/evaluation/experiments/datasets) and [experiment comparison](https://langfuse.com/docs/evaluation/experiments/compare-experiments) | Reading dataset versions and inspecting regressions |
| [Native code evaluators](https://langfuse.com/self-hosting/configuration/code-evaluators) and [LLM-as-a-judge](https://langfuse.com/docs/evaluation/evaluation-methods/llm-as-a-judge) | Worker configuration and scoring |
| [OpenTelemetry Java SDK](https://opentelemetry.io/docs/languages/java/sdk/) | Span context, processors, and exporters |
