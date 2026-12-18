# Spring AI tutorial for Langfuse and Promptfoo

Compare two prompts on two order questions. Promptfoo checks each reply. Langfuse shows the prompt, question and reply for the same request.

The [beginner guide](docs/GUIDE.md) walks through a passing answer and a deliberate failure. Spring AI calls a small Java stub that returns predictable text.

## Run on Windows

Open this folder as a Maven project in IntelliJ, or use PowerShell from this directory. You’ll need JDK 17 or later, Node.js 24, and Docker Desktop. Start Docker Desktop before running the commands below.

Install the pinned Promptfoo CLI once for your Windows user. The Evaluation Lab can use the same global install.

```powershell
npm.cmd install --global --prefix "$env:APPDATA\npm" promptfoo@0.125.1
```

The tutorial’s `.\promptfoo.cmd setup` runs the same npm command.

Run these commands in **Terminal 1** to start Langfuse and the Spring app.

```powershell
.\langfuse.cmd
.\mvnw.cmd package '-DargLine=-Xms32m -Xmx128m -XX:+UseSerialGC'
java -Xms32m -Xmx160m -XX:+UseSerialGC -jar target/tutorial.jar
```

`langfuse.cmd` creates local credentials on the first run. It starts the tutorial’s Docker Compose stack, pulls any missing images, and waits for the Langfuse project to be ready. Spring runs on port `8089` and uses a Java stub for every reply.

The tutorial’s Langfuse dashboard runs on port `3001`. Sign in with `LANGFUSE_USER_EMAIL` and `LANGFUSE_USER_PASSWORD` from `%USERPROFILE%\.spring-langfuse-promptfoo-tutorial\langfuse.properties`. Spring loads its API keys from the same file. [Open Langfuse](http://localhost:3001)

Keep Spring running and use **Terminal 2** for the comparison.

```powershell
.\promptfoo.cmd eval --no-cache --max-concurrency 1 -o target/promptfoo-results.json
$LASTEXITCODE
.\promptfoo.cmd view --no
```

Expect **3 passes, 1 deliberate failure, 0 errors**, and exit code **100**. Open the viewer URL printed by Promptfoo. [Default Promptfoo viewer](http://localhost:15500)

Promptfoo saves evaluations to `%USERPROFILE%\.promptfoo\promptfoo.db` by default, so the viewer can show runs from other projects on the same Windows account. If you kept older runs in a project-local `.promptfoo` folder, open them with `.\promptfoo.cmd view .promptfoo --no`.

When you finish, press Ctrl+C in both terminals and run `.\langfuse.cmd stop` from the tutorial folder.

| Start reading | What you’ll find |
|---|---|
| [docs/GUIDE.md](docs/GUIDE.md) | First request, comparison grid, trace walkthrough and tests |
| [examples/answer.http](examples/answer.http) | One request you can run from IntelliJ |
| [promptfooconfig.yaml](promptfooconfig.yaml) | Two prompts, two questions and the assertions |
| [StubChatModel.java](src/main/java/com/example/tutorial/StubChatModel.java) | The rule that chooses the reply |
| [AnswerController.java](src/main/java/com/example/tutorial/AnswerController.java) | Spring AI call and trace ID returned to Promptfoo |
| [LangfuseTracing.java](src/main/java/com/example/tutorial/LangfuseTracing.java) | Export to the local Langfuse dashboard |
