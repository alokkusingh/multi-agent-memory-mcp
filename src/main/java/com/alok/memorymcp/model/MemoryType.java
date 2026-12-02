package com.alok.memorymcp.model;

public enum MemoryType {
    WORKING,    // Ephemeral active task context & scratchpad
    EPISODIC,   // Chronological log of agent actions, tool calls, and observations
    SEMANTIC,   // Persistent domain facts, entities, and relationships
    PROCEDURAL  // Learned workflows, SOPs, and error-recovery rules
}
