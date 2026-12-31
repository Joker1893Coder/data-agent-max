/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import java.util.List;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkflowGraphTest {

    private final List<Long> tasks = List.of(1L, 2L, 3L, 4L, 5L);

    private final List<WorkflowGraph.Edge> edges = List.of(new WorkflowGraph.Edge(1, 2),
            new WorkflowGraph.Edge(1, 3), new WorkflowGraph.Edge(2, 4), new WorkflowGraph.Edge(3, 4));

    @Test
    void topologicalOrderAndDownstreamUseActualTransitiveGraph() {
        assertThat(WorkflowGraph.topologicalOrder(tasks, edges)).containsExactly(1L, 2L, 3L, 4L, 5L);
        assertThat(WorkflowGraph.downstream(1L, tasks, edges)).containsExactly(2L, 3L, 4L);
        assertThat(WorkflowGraph.retrySet(1L, tasks, edges)).containsExactly(1L, 2L, 3L, 4L);
        assertThat(WorkflowGraph.retrySet(2L, tasks, edges)).containsExactly(2L, 4L);
        assertThat(WorkflowGraph.downstream(4L, tasks, edges)).isEmpty();
    }

    @Test
    void rejectsCyclesDuplicateSelfAndCrossWorkflowEdges() {
        List<WorkflowGraph.Edge> cycle = new java.util.ArrayList<>(edges);
        cycle.add(new WorkflowGraph.Edge(4, 1));
        assertThatThrownBy(() -> WorkflowGraph.validate(tasks, cycle)).isInstanceOf(ApiException.class)
                .hasMessageContaining("环");
        List<WorkflowGraph.Edge> duplicate = new java.util.ArrayList<>(edges);
        duplicate.add(new WorkflowGraph.Edge(1, 2));
        assertThatThrownBy(() -> WorkflowGraph.validate(tasks, duplicate)).isInstanceOf(ApiException.class)
                .hasMessageContaining("重复");
        assertThatThrownBy(() -> WorkflowGraph.validate(tasks, List.of(new WorkflowGraph.Edge(1, 1))))
                .isInstanceOf(ApiException.class).hasMessageContaining("自身");
        assertThatThrownBy(() -> WorkflowGraph.validate(tasks, List.of(new WorkflowGraph.Edge(1, 99))))
                .isInstanceOf(ApiException.class).hasMessageContaining("同一工作流");
    }
}
