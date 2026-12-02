package com.alok.memorymcp.mcp;

import com.alok.memorymcp.model.MemoryEdge;
import com.alok.memorymcp.model.MemoryNode;
import com.alok.memorymcp.model.MemoryType;
import com.alok.memorymcp.store.HybridGraphMemoryStore;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

@Component
public class MemoryMcpTools {

    private final HybridGraphMemoryStore store;
    private final JsonMapper jsonMapper;

    public MemoryMcpTools(HybridGraphMemoryStore store, JsonMapper jsonMapper) {
        this.store = store;
        this.jsonMapper = jsonMapper;
    }

    @McpTool(
            name = "store_memory",
            description = "Store or update a WORKING, SEMANTIC, or PROCEDURAL memory node in the shared knowledge graph and vector index."
    )
    public MemoryNode storeMemory(
            @McpToolParam(description = "Unique node ID (e.g., 'task-101', 'fact-rate-limit', 'rule-retry')", required = true) String id,
            @McpToolParam(description = "Memory type: WORKING, SEMANTIC, or PROCEDURAL", required = true) MemoryType memoryType,
            @McpToolParam(description = "Concise human-readable summary or entity name", required = true) String label,
            @McpToolParam(description = "Key-value attributes for this memory", required = false) Map<String, Object> properties,
            @McpToolParam(description = "ID of the agent writing this memory", required = true) String agentId) {
        return store.upsertMemory(id, memoryType, label, properties, agentId);
    }

    @McpTool(
            name = "record_episodic_event",
            description = "Append a timestamped event or observation to Episodic Memory. Automatically links sequentially to prior events in the same session."
    )
    public MemoryNode recordEpisode(
            @McpToolParam(description = "Workflow or session ID", required = true) String sessionId,
            @McpToolParam(description = "Unique event ID", required = true) String eventId,
            @McpToolParam(description = "What happened in this step", required = true) String summary,
            @McpToolParam(description = "Structured payload or outcome metadata", required = false) Map<String, Object> details,
            @McpToolParam(description = "ID of the agent logging the event", required = true) String agentId) {
        return store.recordEpisode(sessionId, eventId, summary, details, agentId);
    }

    @McpTool(
            name = "link_memories",
            description = "Create a directed relationship between two memory nodes (e.g., CAUSED_BY, RESOLVED_BY, DERIVED_FROM, PART_OF)."
    )
    public MemoryEdge linkMemories(
            @McpToolParam(description = "Source node ID", required = true) String fromId,
            @McpToolParam(description = "Target node ID", required = true) String toId,
            @McpToolParam(description = "Relationship label", required = true) String relationship,
            @McpToolParam(description = "ID of the agent creating the edge", required = true) String agentId) {
        return store.addEdge(fromId, toId, relationship, agentId);
    }

    @McpTool(
            name = "hybrid_memory_search",
            description = "Semantic vector search to find matching memory nodes, followed by bidirectional graph traversal to retrieve connected context across memory types."
    )
    public Map<String, Object> hybridSearch(
            @McpToolParam(description = "Natural language query describing what you are looking for", required = true) String query,
            @McpToolParam(description = "Number of initial vector matches (1 to 10)", required = true) int topK,
            @McpToolParam(description = "Graph traversal depth from each match (1 to 4)", required = true) int traversalDepth,
            @McpToolParam(description = "Optional filter for initial anchor memory types", required = false) Set<MemoryType> anchorTypes,
            @McpToolParam(description = "Optional filter for connected neighbor memory types", required = false) Set<MemoryType> traverseTypes) {
        return store.hybridSearch(
                query,
                Math.clamp(topK, 1, 10),
                Math.clamp(traversalDepth, 1, 4),
                anchorTypes,
                traverseTypes
        );
    }

    @McpTool(
            name = "traverse_from_node",
            description = "Traverse connected memories starting from a known node ID."
    )
    public Map<String, Object> traverseFromNode(
            @McpToolParam(description = "Starting node ID", required = true) String rootId,
            @McpToolParam(description = "Traversal depth (1 to 4)", required = true) int maxDepth,
            @McpToolParam(description = "Optional filter of memory types to include", required = false) Set<MemoryType> allowedTypes) {
        return store.getSubgraph(rootId, Math.clamp(maxDepth, 1, 4), allowedTypes);
    }

    @McpTool(
            name = "flush_working_memory",
            description = "Clear ephemeral WORKING memory nodes after a multi-agent workflow completes."
    )
    public Map<String, Object> flushWorkingMemory() {
        int removed = store.clearWorkingMemory();
        return Map.of("removedWorkingNodes", removed);
    }

    @McpTool(
            name = "checkpoint_memory_to_disk",
            description = "Force-persist the current graph and vector store to disk."
    )
    public Map<String, String> checkpoint() throws IOException {
        store.saveToDisk();
        return Map.of("status", "saved");
    }

    @McpResource(
            uri = "memory://procedural/playbooks",
            name = "procedural-playbooks",
            description = "Snapshot of all learned PROCEDURAL rules and workflows"
    )
    public String getProceduralPlaybooks() {
        return jsonMapper.writeValueAsString(store.getByType(MemoryType.PROCEDURAL, 100));
    }
}