# Multi-Agent Hybrid Graph & Vector Memory MCP Server

A local **Model Context Protocol (MCP)** server built with **Java 25**, **Spring Boot 4.2.0**, and **Spring AI 2.0.1** that provides shared, persistent context across multiple AI agents.

It combines a **concurrent bidirectional knowledge graph** with **local semantic vector search** (GraphRAG) and categorizes context into four distinct cognitive memory types.

---

## Architecture & Memory Model

All memories live in a unified graph and are simultaneously indexed in a local `SimpleVectorStore` (powered by Ollama embeddings). Agents can locate anchor memories via natural language similarity and traverse relationships across memory types.

| Memory Type | Purpose | Graph Behavior | Retention |
| :--- | :--- | :--- | :--- |
| **`WORKING`** | Ephemeral active task context & scratchpad | `Task`, `Subgoal` nodes | Flushed via `flush_working_memory` after workflow completion |
| **`EPISODIC`** | Chronological log of agent actions & outcomes | Auto-chained via `FOLLOWED_BY` edges per `sessionId` | Persistent; append-only timeline |
| **`SEMANTIC`** | Domain facts, entities, and system state | Linked to episodes & rules (`CAUSED_BY`, `DERIVED_FROM`) | Persistent; upserted as knowledge evolves |
| **`PROCEDURAL`** | Learned SOPs, playbooks, and recovery rules | Linked to facts/events (`RESOLVED_BY`, `APPLIES_TO`) | Persistent; exposed as both tools and an MCP Resource |

---

## Tech Stack

* **Java 25** (with Virtual Threads enabled)
* **Spring Boot 4.2.0** (WebMVC + Jackson 3 `JsonMapper`)
* **Spring AI 2.0.1** (`spring-ai-starter-mcp-server-webmvc`, `spring-ai-vector-store`, `spring-ai-starter-model-ollama`)
* **Ollama** (`nomic-embed-text` for 100% local embeddings)
* **Persistence:** Disk-backed JSON snapshots (`./data/agent-memory/graph.json` & `vectors.json`)

---

## Prerequisites

1. **JDK 25** installed and configured on `PATH`:
   ```bash
   java -version
   ```
2. **Maven 3.9+** installed.
3. **Node.js 18+** (required to run MCP Inspector).
4. **Ollama** installed and running locally with the embedding model pulled:
   ```bash
   ollama pull nomic-embed-text
   ```

---

## Getting Started

### 1. Build & Run the MCP Server
```bash
mvn clean spring-boot:run
```

The server starts on port **`8085`** using the **Streamable HTTP** MCP transport:
* **MCP Endpoint:** `http://localhost:8085/mcp`
* **Storage Directory:** `./data/agent-memory` (auto-created on startup; auto-saved on graceful shutdown or via `checkpoint_memory_to_disk`)

---

## Exposed MCP Capabilities

### Tools (`@McpTool`)

| Tool Name | Description |
| :--- | :--- |
| `store_memory` | Upsert a `WORKING`, `SEMANTIC`, or `PROCEDURAL` node into the graph and vector index. |
| `record_episodic_event` | Append a timestamped `EPISODIC` event and auto-link it (`FOLLOWED_BY`) to the prior event in the same `sessionId`. |
| `link_memories` | Create a directed relationship edge between any two memory nodes (e.g., `CAUSED_BY`, `RESOLVED_BY`). |
| `hybrid_memory_search` | Run vector similarity search to find top-$K$ anchor nodes, then perform bidirectional BFS graph traversal. |
| `traverse_from_node` | Traverse connected memories up to $N$ hops from a known node ID, with optional memory-type filtering. |
| `flush_working_memory` | Remove all ephemeral `WORKING` nodes from the graph and vector store after a task completes. |
| `checkpoint_memory_to_disk` | Force-persist `graph.json` and `vectors.json` to disk immediately. |

### Resources (`@McpResource`)

| Resource URI | Description |
| :--- | :--- |
| `memory://procedural/playbooks` | Returns a JSON snapshot of all stored `PROCEDURAL` rules and workflows. |

---

## Testing with MCP Inspector

You can interactively test all tools, graph traversals, and resources using the official MCP Inspector.

### 1. Launch MCP Inspector
In a separate terminal (while the Spring Boot server is running on port `8085`), run:
```bash
npx @modelcontextprotocol/inspector
```
Open the local URL printed in the terminal (typically `http://localhost:6274`).

### 2. Connect to the Server
In the MCP Inspector sidebar:
1. **Transport Type:** Select **`Streamable HTTP`**.
2. **URL:** Enter `http://localhost:8085/mcp`.
3. Click **Connect** and verify the status turns green (**Connected**).

### 3. End-to-End Verification Flow
Navigate to the **Tools** tab, click **List Tools**, and execute these four steps in order:

#### Step 1: Store a Procedural Rule (`store_memory`)
```json
{
  "id": "rule-retry-429",
  "memoryType": "PROCEDURAL",
  "label": "Apply exponential backoff and rotate API key on HTTP 429 rate limits",
  "properties": { "maxRetries": 3, "backoffMs": 1000 },
  "agentId": "reflector-agent"
}
```

#### Step 2: Record an Episodic Event (`record_episodic_event`)
```json
{
  "sessionId": "session-checkout-01",
  "eventId": "evt-001",
  "summary": "Payment gateway returned 429 Too Many Requests during checkout",
  "details": { "endpoint": "/v2/charge", "status": 429 },
  "agentId": "executor-agent"
}
```

#### Step 3: Link Episodic Event to Procedural Rule (`link_memories`)
```json
{
  "fromId": "evt-001",
  "toId": "rule-retry-429",
  "relationship": "RESOLVED_BY",
  "agentId": "triage-agent"
}
```

#### Step 4: Run Hybrid Vector + Graph Search (`hybrid_memory_search`)
```json
{
  "query": "customers failing to pay due to throttling",
  "topK": 2,
  "traversalDepth": 2
}
```
**Expected Output:**
* `anchorNodeIds` includes `"evt-001"` (matched semantically even without exact keyword overlap).
* `nodes` includes **both** `"evt-001"` (`EPISODIC`) and `"rule-retry-429"` (`PROCEDURAL`), traversed across the `RESOLVED_BY` edge.

#### Step 5: Verify MCP Resource
1. Switch to the **Resources** tab and click **List Resources**.
2. Select **`memory://procedural/playbooks`** to inspect the JSON list of procedural rules.

---

## Connecting Spring AI Agents (MCP Client Setup)

In each agent microservice, add `spring-ai-starter-mcp-client` and configure `application.yml`:

```yaml
spring:
  ai:
    mcp:
      client:
        enabled: true
        type: SYNC
        streamable-http:
          connections:
            shared-memory:
              url: http://localhost:8085
              endpoint: /mcp
```

Inject `SyncMcpToolCallbackProvider` into each agent's `ChatClient`:

```java
@Bean
public ChatClient workerAgent(ChatModel chatModel, SyncMcpToolCallbackProvider mcpTools) {
    return ChatClient.builder(chatModel)
            .defaultSystem("""
                You share a persistent knowledge graph with other agents.
                Query `hybrid_memory_search` before starting tasks, log steps via `record_episodic_event`,
                and link discoveries using `link_memories`.
                """)
            .defaultToolCallbacks(mcpTools)
            .build();
}
```