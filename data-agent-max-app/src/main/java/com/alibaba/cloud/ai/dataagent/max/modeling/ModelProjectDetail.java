/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.modeling;

import java.util.List;

public record ModelProjectDetail(ModelProject project, List<ModelEntity> entities, List<ModelRelation> relations,
        List<ModelGeneration> generations) {

    public ModelProjectDetail {
        entities = List.copyOf(entities);
        relations = List.copyOf(relations);
        generations = List.copyOf(generations);
    }
}
