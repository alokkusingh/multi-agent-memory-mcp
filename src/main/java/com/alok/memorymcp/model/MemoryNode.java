package com.alok.memorymcp.model;

import java.time.Instant;
import java.util.Map;

public record MemoryNode(
        String id,
        MemoryType memoryType,
        String label,
        Map<String, Object> properties,
        String agentId,
        Instant timestamp
) {}
