/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import java.util.Map;

import com.alibaba.cloud.ai.dataagent.max.common.ApiResponse;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageRequest;
import com.alibaba.cloud.ai.dataagent.max.common.pagination.PageResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orchestration")
public class OrchestrationController {

    private final OrchestrationService orchestration;

    private final ObjectMapper objectMapper;

    public OrchestrationController(OrchestrationService orchestration, ObjectMapper objectMapper) {
        this.orchestration = orchestration;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/connections")
    public ApiResponse<PageResponse<OrchestrationService.ConnectionView>> connections(
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(orchestration.connections(PageRequest.of(page, size)));
    }

    @PostMapping("/connections")
    public ApiResponse<OrchestrationService.ConnectionView> createConnection(
            @Valid @RequestBody ConnectionBody body) {
        return ApiResponse.ok(orchestration.createConnection(body.input()));
    }

    @PutMapping("/connections/{id}")
    public ApiResponse<OrchestrationService.ConnectionView> updateConnection(@PathVariable long id,
            @Valid @RequestBody ConnectionBody body) {
        return ApiResponse.ok(orchestration.updateConnection(id, body.input()));
    }

    @DeleteMapping("/connections/{id}")
    public ApiResponse<Map<String, Boolean>> deleteConnection(@PathVariable long id) {
        orchestration.deleteConnection(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/connections/{id}/test")
    public ApiResponse<OrchestrationService.ConnectionTestResult> testConnection(@PathVariable long id) {
        return ApiResponse.ok(orchestration.testConnection(id));
    }

    @PostMapping("/connections/{id}/sync")
    public ApiResponse<OrchestrationService.SyncResult> syncConnection(@PathVariable long id) {
        return ApiResponse.ok(orchestration.syncConnection(id));
    }

    @GetMapping("/workflows")
    public ApiResponse<PageResponse<OrchestrationService.WorkflowView>> workflows(
            @RequestParam(defaultValue = "") String q, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(orchestration.workflows(q, PageRequest.of(page, size)));
    }

    @PostMapping("/workflows")
    public ApiResponse<OrchestrationService.WorkflowView> createWorkflow(
            @Valid @RequestBody WorkflowBody body) {
        return ApiResponse.ok(orchestration.createWorkflow(body.input()));
    }

    @GetMapping("/workflows/{id}")
    public ApiResponse<OrchestrationService.WorkflowDetail> workflow(@PathVariable long id) {
        return ApiResponse.ok(orchestration.workflow(id));
    }

    @PutMapping("/workflows/{id}")
    public ApiResponse<OrchestrationService.WorkflowView> updateWorkflow(@PathVariable long id,
            @Valid @RequestBody WorkflowBody body) {
        return ApiResponse.ok(orchestration.updateWorkflow(id, body.input()));
    }

    @DeleteMapping("/workflows/{id}")
    public ApiResponse<Map<String, Boolean>> deleteWorkflow(@PathVariable long id) {
        orchestration.deleteWorkflow(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/workflows/{id}/tasks")
    public ApiResponse<OrchestrationService.TaskView> createTask(@PathVariable long id,
            @Valid @RequestBody TaskBody body) {
        return ApiResponse.ok(orchestration.createTask(id, body.input(objectMapper)));
    }

    @PutMapping("/tasks/{id}")
    public ApiResponse<OrchestrationService.TaskView> updateTask(@PathVariable long id,
            @Valid @RequestBody TaskBody body) {
        return ApiResponse.ok(orchestration.updateTask(id, body.input(objectMapper)));
    }

    @DeleteMapping("/tasks/{id}")
    public ApiResponse<Map<String, Boolean>> deleteTask(@PathVariable long id) {
        orchestration.deleteTask(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/workflows/{id}/dependencies")
    public ApiResponse<OrchestrationService.DependencyView> createDependency(@PathVariable long id,
            @RequestBody OrchestrationService.DependencyInput body) {
        return ApiResponse.ok(orchestration.createDependency(id, body));
    }

    @DeleteMapping("/dependencies/{id}")
    public ApiResponse<Map<String, Boolean>> deleteDependency(@PathVariable long id) {
        orchestration.deleteDependency(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/workflows/{id}/publish")
    public ApiResponse<OrchestrationService.OperationResult> publish(@PathVariable long id,
            @RequestBody(required = false) OperationBody body) {
        return lifecycle(id, "PUBLISH", body);
    }

    @PostMapping("/workflows/{id}/enable")
    public ApiResponse<OrchestrationService.OperationResult> enable(@PathVariable long id,
            @RequestBody(required = false) OperationBody body) {
        return lifecycle(id, "ENABLE", body);
    }

    @PostMapping("/workflows/{id}/disable")
    public ApiResponse<OrchestrationService.OperationResult> disable(@PathVariable long id,
            @RequestBody(required = false) OperationBody body) {
        return lifecycle(id, "DISABLE", body);
    }

    @PostMapping("/workflows/{id}/offline")
    public ApiResponse<OrchestrationService.OperationResult> offline(@PathVariable long id,
            @RequestBody(required = false) OperationBody body) {
        return lifecycle(id, "OFFLINE", body);
    }

    @PostMapping("/workflows/{id}/retry")
    public ApiResponse<OrchestrationService.OperationResult> retry(@PathVariable long id,
            @RequestBody(required = false) OperationBody body) {
        OrchestrationService.OperationResult result = orchestration.retryWorkflow(id,
                body == null ? Boolean.TRUE : body.dryRun());
        return operationResponse(result);
    }

    @PostMapping("/tasks/{id}/retry-downstream")
    public ApiResponse<OrchestrationService.OperationResult> retryDownstream(@PathVariable long id,
            @RequestBody(required = false) RetryDownstreamBody body) {
        OrchestrationService.OperationResult result = orchestration.retryDownstream(id,
                body == null ? null : body.sourceRunId(), body == null ? Boolean.TRUE : body.dryRun());
        return operationResponse(result);
    }

    @GetMapping("/workflows/{id}/runs")
    public ApiResponse<PageResponse<OrchestrationService.RunView>> runs(@PathVariable long id,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(orchestration.runs(id, PageRequest.of(page, size)));
    }

    @GetMapping("/workflows/{id}/operations")
    public ApiResponse<PageResponse<OrchestrationService.OperationView>> operations(@PathVariable long id,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(orchestration.operations(id, PageRequest.of(page, size)));
    }

    @GetMapping("/workflows/{id}/lineage")
    public ApiResponse<OrchestrationService.LineageView> lineage(@PathVariable long id) {
        return ApiResponse.ok(orchestration.lineage(id));
    }

    @PostMapping("/workflows/{id}/plan")
    public ApiResponse<OrchestrationService.PlanView> plan(@PathVariable long id,
            @RequestBody(required = false) PlanBody body) {
        return ApiResponse.ok(orchestration.plan(id, body == null ? null : body.resolvedObjective()));
    }

    private ApiResponse<OrchestrationService.OperationResult> lifecycle(long id, String operation,
            OperationBody body) {
        OrchestrationService.OperationResult result = orchestration.lifecycle(id, operation,
                body == null ? Boolean.TRUE : body.dryRun());
        return operationResponse(result);
    }

    private ApiResponse<OrchestrationService.OperationResult> operationResponse(
            OrchestrationService.OperationResult result) {
        if (OrchestrationService.UNSUPPORTED_REMOTE_OPERATION.equals(result.operation().status())) {
            throw orchestration.unsupportedRemoteOperation();
        }
        return ApiResponse.ok(result);
    }

    public record ConnectionBody(@NotBlank @Size(max = 160) String name, @NotBlank @Size(max = 40) String tool,
            @Size(max = 1000) String baseUrl, String authType, @Size(max = 120) String username,
            @Size(max = 1000) String secret, @Size(max = 1000) String password, @Size(max = 1000) String token,
            Boolean enabled) {
        @Override
        public String toString() {
            return "ConnectionBody[name=" + name + ", tool=" + tool + ", authType=" + authType
                    + ", username=***, secret=***, password=***, token=***]";
        }

        OrchestrationService.ConnectionInput input() {
            String effectiveSecret = secret != null ? secret : password != null ? password : token;
            return new OrchestrationService.ConnectionInput(name, tool, baseUrl, authType, username, effectiveSecret,
                    enabled);
        }
    }

    public record WorkflowBody(@NotBlank @Size(max = 120) String code, @NotBlank @Size(max = 160) String name,
            @Size(max = 2000) String description, @Size(max = 80) String domainCode, Long connectionId,
            @Size(max = 120) String scheduleCron) {
        OrchestrationService.WorkflowInput input() {
            return new OrchestrationService.WorkflowInput(code, name, description, domainCode, connectionId, scheduleCron);
        }
    }

    public record TaskBody(@NotBlank @Size(max = 120) String taskKey, @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 40) String taskType, JsonNode definition, String definitionJson) {
        OrchestrationService.TaskInput input(ObjectMapper mapper) {
            String effectiveDefinition = definitionJson;
            if (definition != null) {
                try {
                    effectiveDefinition = mapper.writeValueAsString(definition);
                }
                catch (JsonProcessingException exception) {
                    throw new IllegalArgumentException("任务 definition 无法序列化", exception);
                }
            }
            return new OrchestrationService.TaskInput(taskKey, name, taskType, effectiveDefinition);
        }
    }

    public record OperationBody(Boolean dryRun) {
    }

    public record RetryDownstreamBody(Boolean dryRun, String runId, String dagRunId) {
        String sourceRunId() {
            return dagRunId == null || dagRunId.isBlank() ? runId : dagRunId;
        }
    }

    public record PlanBody(@Size(max = 4000) String objective, @Size(max = 4000) String prompt) {
        String resolvedObjective() {
            return objective == null || objective.isBlank() ? prompt : objective;
        }
    }
}
