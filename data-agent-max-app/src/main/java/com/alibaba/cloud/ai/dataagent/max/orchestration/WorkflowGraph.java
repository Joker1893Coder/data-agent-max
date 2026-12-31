/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.orchestration;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;

/** Pure DAG validation and topology calculations shared by API operations and tests. */
public final class WorkflowGraph {

    private WorkflowGraph() {
    }

    public static void validate(Collection<Long> taskIds, Collection<Edge> edges) {
        topologicalOrder(taskIds, edges);
    }

    /** Deterministic topological order; duplicate, orphan, self and cyclic edges are rejected. */
    public static List<Long> topologicalOrder(Collection<Long> taskIds, Collection<Edge> edges) {
        Set<Long> nodes = new LinkedHashSet<>(taskIds);
        if (nodes.size() != taskIds.size()) {
            throw ApiException.badRequest("任务 ID 不能重复");
        }
        Map<Long, Set<Long>> outgoing = new HashMap<>();
        Map<Long, Integer> indegree = new HashMap<>();
        Set<String> uniqueEdges = new HashSet<>();
        for (long node : nodes) {
            outgoing.put(node, new LinkedHashSet<>());
            indegree.put(node, 0);
        }
        for (Edge edge : edges) {
            long upstream = edge.upstreamTaskId();
            long downstream = edge.downstreamTaskId();
            if (!nodes.contains(upstream) || !nodes.contains(downstream)) {
                throw ApiException.badRequest("依赖的上下游任务必须属于同一工作流");
            }
            if (upstream == downstream) {
                throw ApiException.badRequest("任务不能依赖自身");
            }
            if (!uniqueEdges.add(upstream + ":" + downstream)) {
                throw ApiException.badRequest("不能添加重复依赖");
            }
            if (outgoing.get(upstream).add(downstream)) {
                indegree.compute(downstream, (ignored, value) -> value + 1);
            }
        }
        PriorityQueue<Long> ready = new PriorityQueue<>(Comparator.naturalOrder());
        indegree.forEach((node, degree) -> {
            if (degree == 0) {
                ready.add(node);
            }
        });
        List<Long> ordered = new ArrayList<>(nodes.size());
        while (!ready.isEmpty()) {
            long node = ready.remove();
            ordered.add(node);
            for (long next : outgoing.get(node)) {
                int remaining = indegree.compute(next, (ignored, value) -> value - 1);
                if (remaining == 0) {
                    ready.add(next);
                }
            }
        }
        if (ordered.size() != nodes.size()) {
            throw ApiException.badRequest("工作流依赖存在环，无法保存");
        }
        return List.copyOf(ordered);
    }

    /** All transitive descendants, excluding the selected task, in topological order. */
    public static List<Long> downstream(long rootTaskId, Collection<Long> taskIds, Collection<Edge> edges) {
        List<Long> ordered = topologicalOrder(taskIds, edges);
        if (!taskIds.contains(rootTaskId)) {
            throw ApiException.badRequest("重试任务不属于当前工作流");
        }
        Map<Long, List<Long>> outgoing = new HashMap<>();
        for (long taskId : taskIds) {
            outgoing.put(taskId, new ArrayList<>());
        }
        for (Edge edge : edges) {
            outgoing.get(edge.upstreamTaskId()).add(edge.downstreamTaskId());
        }
        Set<Long> affected = new HashSet<>();
        Deque<Long> pending = new ArrayDeque<>();
        pending.add(rootTaskId);
        while (!pending.isEmpty()) {
            for (long next : outgoing.get(pending.removeFirst())) {
                if (affected.add(next)) {
                    pending.add(next);
                }
            }
        }
        return ordered.stream().filter(affected::contains).toList();
    }

    /** The selected task and every transitive descendant, never a guessed or flat list. */
    public static List<Long> retrySet(long rootTaskId, Collection<Long> taskIds, Collection<Edge> edges) {
        List<Long> descendants = downstream(rootTaskId, taskIds, edges);
        Set<Long> selected = new HashSet<>(descendants);
        selected.add(rootTaskId);
        return topologicalOrder(taskIds, edges).stream().filter(selected::contains).toList();
    }

    public record Edge(long upstreamTaskId, long downstreamTaskId) {
    }
}
