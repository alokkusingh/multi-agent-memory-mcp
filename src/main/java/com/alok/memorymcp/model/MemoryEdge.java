package com.alok.memorymcp.model;

import java.time.Instant;

public record MemoryEdge(
        String fromId,
        String toId,
        String relationship,
        String agentId,
        Instant timestamp
) {}
