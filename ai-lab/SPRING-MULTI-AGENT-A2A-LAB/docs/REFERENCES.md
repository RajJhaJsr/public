# Primary references and version decisions

Verified for this build on 2026-10-30. Dependencies are pinned for reproducibility, not asserted to remain the latest releases.

- [A2A protocol 1.0 specification](https://a2a-protocol.org/v1.0.0/specification/): operation names, message/task/artifact model, protocol version and error semantics.
- [Official A2A Java SDK 1.4.0.Final getting started](https://a2aproject.github.io/a2a-java/1_4_0_Final/getting-started/): Java requirements and SDK modules.
- [Official SDK client guide](https://a2aproject.github.io/a2a-java/1_4_0_Final/client/): client construction and task operations; used for independent interoperability testing.
- [Official SDK server guide](https://a2aproject.github.io/a2a-java/1_4_0_Final/server/): server runtime and integration choices.
- [Official A2A Java SDK source](https://github.com/a2aproject/a2a-java): protocol models, serialization and reference implementations.
- [Spring AI ChatClient reference](https://docs.spring.io/spring-ai/reference/api/chatclient.html): model-facing client.
- [Spring AI Ollama reference](https://docs.spring.io/spring-ai/reference/api/chat/ollama-chat.html): provider configuration and generation options.
- [Spring's A2A integration article](https://spring.io/blog/2026/01/29/spring-ai-agentic-patterns-a2a-integration/): useful earlier Spring integration example, using the older protocol/SDK generation.
- [Spring AI community A2A integration](https://github.com/spring-ai-community/spring-ai-a2a): maintained separately from Spring AI core; inspect its current compatibility matrix before adoption.

Why this project uses a visible adapter: the older Spring examples and current A2A 1.0 APIs differ. This lab uses current pinned official SDK wire types and a deliberately limited Spring polling adapter so students can see exactly which lifecycle operations are implemented. The independent SDK tests verify the demonstrated subset. This choice is for teaching and does not replace the official reference runtime's full feature set.

Project source is original teaching code; Maven dependencies retain their respective licenses. No retailer, banking system or private customer data is used.
