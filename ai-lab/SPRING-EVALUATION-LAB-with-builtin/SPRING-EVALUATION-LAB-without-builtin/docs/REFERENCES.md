# Verified API references

The project is pinned to Spring AI **2.0.2** and Spring Boot **4.0.9**. API usage was checked against the dependency classes/source and verified by compilation and tests. These links were checked on 29 October 2026; `/current/` documentation may point to a later release in the future.

| Source | What it supports |
|---|---|
| [Spring AI evaluation overview](https://docs.spring.io/spring-ai/reference/api/testing.html) | Background on model-based judging |
| [Spring AI 2.0.2 client-chat source artifact](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-client-chat/2.0.2/spring-ai-client-chat-2.0.2-sources.jar) | ChatClient used for the custom rubric prompt and response |
| [Spring AI 2.0.2 Ollama source artifact](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-ollama/2.0.2/spring-ai-ollama-2.0.2-sources.jar) | Explicit Ollama model construction and option forwarding |
| [Ollama llama3.2:3b](https://ollama.com/library/llama3.2:3b) | Example generator tag |
| [Ollama qwen2.5:7b](https://ollama.com/library/qwen2.5:7b) | Example judge tag |

This project implements all semantic checks in `CustomRubricJudge` and follows the **2.0.2 API and tested dependency behavior**. Its score contract and strict pass threshold are application choices, not defaults supplied by Spring AI.

The application policy, scenarios, rubric, code guards, architecture and teaching explanations are authored for this exercise. They are not an official Spring or Ollama production reference architecture. The example models have not been benchmarked as judges in this environment.
