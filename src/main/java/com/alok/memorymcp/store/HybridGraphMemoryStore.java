package com.alok.memorymcp.store;

import com.alok.memorymcp.model.MemoryEdge;
import com.alok.memorymcp.model.MemoryNode;
import com.alok.memorymcp.model.MemoryType;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class HybridGraphMemoryStore {

    private final Map<String, MemoryNode> nodes = new ConcurrentHashMap<>();
    private final Map<String, Set<MemoryEdge>> outgoingEdges = new ConcurrentHashMap<>();
    private final Map<String, Set<MemoryEdge>> incomingEdges = new ConcurrentHashMap<>();
    private final Map<String, String> lastEpisodeBySession = new ConcurrentHashMap<>();

    private final VectorStore vectorStore;
    private final JsonMapper jsonMapper;
    private final Path storagePath;

    public record GraphSnapshot(List<MemoryNode> nodes, List<MemoryEdge> edges) {}

    public HybridGraphMemoryStore(
            VectorStore vectorStore,
            JsonMapper jsonMapper,
            @Value("${memory.storage-dir}") String storageDir) {
        this.vectorStore = vectorStore;
        this.jsonMapper = jsonMapper;
        this.storagePath = Path.of(storageDir);
    }

    @PostConstruct
    public void loadFromDisk() throws IOException {
        Files.createDirectories(storagePath);
        File graphFile = storagePath.resolve("graph.json").toFile();
        if (graphFile.exists()) {
            GraphSnapshot snapshot = jsonMapper.readValue(graphFile, new TypeReference<>() {});
            snapshot.nodes().forEach(n -> {
                nodes.put(n.id(), n);
                outgoingEdges.putIfAbsent(n.id(), ConcurrentHashMap.newKeySet());
                incomingEdges.putIfAbsent(n.id(), ConcurrentHashMap.newKeySet());
            });
            snapshot.edges().forEach(e -> {
                outgoingEdges.computeIfAbsent(e.fromId(), _ -> ConcurrentHashMap.newKeySet()).add(e);
                incomingEdges.computeIfAbsent(e.toId(), _ -> ConcurrentHashMap.newKeySet()).add(e);
            });
        }
    }

    @PreDestroy
    public void saveToDisk() throws IOException {
        Files.createDirectories(storagePath);
        List<MemoryEdge> allEdges = outgoingEdges.values().stream()
                .flatMap(Set::stream)
                .toList();
        GraphSnapshot snapshot = new GraphSnapshot(new ArrayList<>(nodes.values()), allEdges);
        jsonMapper.writerWithDefaultPrettyPrinter()
                .writeValue(storagePath.resolve("graph.json").toFile(), snapshot);

        if (vectorStore instanceof SimpleVectorStore simpleStore) {
            simpleStore.save(storagePath.resolve("vectors.json").toFile());
        }
    }

    public MemoryNode upsertMemory(String id, MemoryType memoryType, String label,
                                   Map<String, Object> properties, String agentId) {
        Map<String, Object> safeProps = properties != null ? properties : Map.of();
        MemoryNode node = new MemoryNode(id, memoryType, label, safeProps, agentId, Instant.now());

        nodes.put(id, node);
        outgoingEdges.putIfAbsent(id, ConcurrentHashMap.newKeySet());
        incomingEdges.putIfAbsent(id, ConcurrentHashMap.newKeySet());

        String content = "[" + memoryType.name() + "] " + label + " | " + safeProps;
        Document doc = new Document(
                id,
                content,
                Map.of("nodeId", id, "memoryType", memoryType.name(), "agentId", agentId)
        );
        vectorStore.delete(List.of(id));
        vectorStore.add(List.of(doc));

        return node;
    }

    public MemoryNode recordEpisode(String sessionId, String eventId, String summary,
                                    Map<String, Object> details, String agentId) {
        MemoryNode episode = upsertMemory(eventId, MemoryType.EPISODIC, summary, details, agentId);
        String previousId = lastEpisodeBySession.put(sessionId, eventId);
        if (previousId != null && nodes.containsKey(previousId)) {
            addEdge(previousId, eventId, "FOLLOWED_BY", agentId);
        }
        return episode;
    }

    public MemoryEdge addEdge(String fromId, String toId, String relationship, String agentId) {
        if (!nodes.containsKey(fromId) || !nodes.containsKey(toId)) {
            throw new IllegalArgumentException("Both source (" + fromId + ") and target (" + toId + ") nodes must exist.");
        }
        MemoryEdge edge = new MemoryEdge(fromId, toId, relationship, agentId, Instant.now());
        outgoingEdges.get(fromId).add(edge);
        incomingEdges.get(toId).add(edge);
        return edge;
    }

    public Map<String, Object> hybridSearch(String query, int topK, int traversalDepth,
                                            Set<MemoryType> anchorTypes, Set<MemoryType> traverseTypes) {
        SearchRequest.Builder req = SearchRequest.builder()
                .query(query)
                .topK(topK)
                .similarityThreshold(0.60);

        if (anchorTypes != null && !anchorTypes.isEmpty()) {
            FilterExpressionBuilder b = new FilterExpressionBuilder();
            Object[] allowed = anchorTypes.stream().map(Enum::name).toArray();
            req.filterExpression(b.in("memoryType", allowed).build());
        }

        List<Document> matches = vectorStore.similaritySearch(req.build());
        Set<MemoryNode> visitedNodes = new LinkedHashSet<>();
        Set<MemoryEdge> traversedEdges = new LinkedHashSet<>();
        List<String> anchorIds = new ArrayList<>();

        for (Document doc : matches) {
            String anchorId = doc.getId();
            if (nodes.containsKey(anchorId)) {
                anchorIds.add(anchorId);
                bidirectionalBfs(anchorId, traversalDepth, traverseTypes, visitedNodes, traversedEdges);
            }
        }

        return Map.of(
                "anchorNodeIds", anchorIds,
                "nodes", visitedNodes,
                "edges", traversedEdges
        );
    }

    public Map<String, Object> getSubgraph(String rootId, int maxDepth, Set<MemoryType> allowedTypes) {
        if (!nodes.containsKey(rootId)) {
            return Map.of("error", "Node not found: " + rootId);
        }
        Set<MemoryNode> visitedNodes = new LinkedHashSet<>();
        Set<MemoryEdge> traversedEdges = new LinkedHashSet<>();
        bidirectionalBfs(rootId, maxDepth, allowedTypes, visitedNodes, traversedEdges);
        return Map.of("nodes", visitedNodes, "edges", traversedEdges);
    }

    public List<MemoryNode> getByType(MemoryType type, int limit) {
        return nodes.values().stream()
                .filter(n -> n.memoryType() == type)
                .sorted(Comparator.comparing(MemoryNode::timestamp).reversed())
                .limit(limit)
                .toList();
    }

    public int clearWorkingMemory() {
        List<String> workingIds = nodes.values().stream()
                .filter(n -> n.memoryType() == MemoryType.WORKING)
                .map(MemoryNode::id)
                .toList();

        for (String id : workingIds) {
            nodes.remove(id);
            outgoingEdges.remove(id);
            incomingEdges.remove(id);
        }
        if (!workingIds.isEmpty()) {
            vectorStore.delete(workingIds);
        }
        return workingIds.size();
    }

    private void bidirectionalBfs(String rootId, int maxDepth, Set<MemoryType> allowedTypes,
                                  Set<MemoryNode> visitedNodes, Set<MemoryEdge> traversedEdges) {
        Queue<Map.Entry<String, Integer>> queue = new ArrayDeque<>();
        queue.add(Map.entry(rootId, 0));
        visitedNodes.add(nodes.get(rootId));

        while (!queue.isEmpty()) {
            var current = queue.poll();
            String currentId = current.getKey();
            int depth = current.getValue();
            if (depth >= maxDepth) continue;

            for (MemoryEdge edge : outgoingEdges.getOrDefault(currentId, Set.of())) {
                visitNeighbor(edge, edge.toId(), depth, allowedTypes, visitedNodes, traversedEdges, queue);
            }
            for (MemoryEdge edge : incomingEdges.getOrDefault(currentId, Set.of())) {
                visitNeighbor(edge, edge.fromId(), depth, allowedTypes, visitedNodes, traversedEdges, queue);
            }
        }
    }

    private void visitNeighbor(MemoryEdge edge, String neighborId, int currentDepth,
                               Set<MemoryType> allowedTypes, Set<MemoryNode> visitedNodes,
                               Set<MemoryEdge> traversedEdges, Queue<Map.Entry<String, Integer>> queue) {
        MemoryNode neighbor = nodes.get(neighborId);
        if (neighbor != null && (allowedTypes == null || allowedTypes.isEmpty() || allowedTypes.contains(neighbor.memoryType()))) {
            traversedEdges.add(edge);
            if (visitedNodes.add(neighbor)) {
                queue.add(Map.entry(neighborId, currentDepth + 1));
            }
        }
    }
}