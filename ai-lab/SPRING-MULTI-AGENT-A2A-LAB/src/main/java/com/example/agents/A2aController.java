package com.example.agents;

import org.a2aproject.sdk.jsonrpc.common.wrappers.*;
import org.a2aproject.sdk.spec.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/** Visible Spring transport adapter for A2A 1.0 JSON-RPC polling.
 * Uses official SDK wire types; this is not a complete A2A reference server.
 */
@RestController
@ConditionalOnExpression("'${lab.role}' != 'coordinator'")
public class A2aController {
    private final TaskEngine engine;
    private final LabProperties settings;
    public A2aController(TaskEngine engine, LabProperties settings) { this.engine = engine; this.settings = settings; }
    @GetMapping(value="/.well-known/agent-card.json", produces="application/json")
    public String card() {
        return A2aJson.toJson(AgentCard.builder().name(settings.role() + " specialist")
                .description("Read-only order investigation; learning subset: SendMessage, GetTask, CancelTask.")
                .version("1.0.0").supportedInterfaces(List.of(new AgentInterface("JSONRPC", settings.publicUrl() + "/a2a")))
                .capabilities(AgentCapabilities.builder().streaming(false).pushNotifications(false).build())
                .defaultInputModes(List.of("application/json")).defaultOutputModes(List.of("application/json"))
                .skills(List.of(AgentSkill.builder().id(settings.role().toUpperCase(Locale.ROOT))
                        .name(settings.role() + " investigation").description("Accepts a WorkOrder v1 DataPart")
                        .tags(List.of("read-only", "learning")).build())).build());
    }
    @PostMapping(value="/a2a", consumes="application/json", produces="application/json")
    public String rpc(@RequestBody String body, @RequestHeader(value="A2A-Version", required=false) String version,
            @RequestHeader(value="traceparent", required=false) String traceparent) {
        Object id = null;
        try {
            if (body.length() > 32000) throw new InvalidRequestError();
            var root = Json.MAPPER.readTree(body);
            if (!root.isObject() || !"2.0".equals(root.path("jsonrpc").asString()) || !root.hasNonNull("id"))
                throw new InvalidRequestError();
            var idNode = root.get("id");
            if (!idNode.isString() && !idNode.isIntegralNumber()) throw new InvalidRequestError();
            id = idNode.isString() ? idNode.asString() : idNode.longValue();
            if (version != null && !"1.0".equals(version)) throw new VersionNotSupportedError(null, "Only A2A 1.0 is supported", null);
            String method = root.path("method").asString();
            var params = root.get("params");
            if (params == null || !params.isObject()) throw new InvalidParamsError();
            Object response = switch (method) {
                case "SendMessage" -> {
                    var input = A2aJson.fromJson(params.toString(), MessageSendParams.class);
                    Task task = engine.send(input, traceparent);
                    // Honor non-polling callers too, with a bounded wait; input-required also returns.
                    if (input.configuration() == null || !Boolean.TRUE.equals(input.configuration().returnImmediately())) {
                        long end = System.currentTimeMillis() + Math.min(settings.runTimeoutMs(), 30_000);
                        while (!task.status().state().isFinal() && task.status().state() != TaskState.TASK_STATE_INPUT_REQUIRED
                                && System.currentTimeMillis() < end) {
                            Thread.sleep(settings.pollMs()); task = engine.get(task.id(), 0);
                        }
                    }
                    yield new SendMessageResponse(id, task);
                }
                case "GetTask" -> {
                    var input = A2aJson.fromJson(params.toString(), TaskQueryParams.class);
                    yield new GetTaskResponse(id, engine.get(input.id(), input.historyLength()));
                }
                case "CancelTask" -> {
                    var input = A2aJson.fromJson(params.toString(), CancelTaskParams.class);
                    yield new CancelTaskResponse(id, engine.cancel(input.id()));
                }
                case "SendStreamingMessage", "SubscribeToTask", "ListTasks", "GetExtendedAgentCard" -> throw new UnsupportedOperationError();
                case "CreateTaskPushNotificationConfig", "GetTaskPushNotificationConfig", "ListTaskPushNotificationConfigs", "DeleteTaskPushNotificationConfig" -> throw new PushNotificationNotSupportedError();
                default -> throw new MethodNotFoundError();
            };
            return A2aJson.toJson(response);
        } catch (A2AError e) { return A2aJson.toJson(new A2AErrorResponse(id, e)); }
        catch (tools.jackson.core.JacksonException e) { return A2aJson.toJson(new A2AErrorResponse(id, new JSONParseError())); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt(); return A2aJson.toJson(new A2AErrorResponse(id, new org.a2aproject.sdk.spec.InternalError("Request interrupted")));
        } catch (RuntimeException e) { return A2aJson.toJson(new A2AErrorResponse(id, new InvalidParamsError())); }
    }
}
