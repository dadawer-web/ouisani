package com.ouisani.aios.core.network;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ouisani.aios.core.llm.LlmProvider.ChatMessage;
import com.ouisani.aios.core.llm.LlmRouter;
import com.ouisani.aios.core.llm.LlmRouterHolder;
import com.ouisani.aios.core.controlplane.application.ArtifactEvidenceApplicationService;
import com.ouisani.aios.core.controlplane.application.CanonicalChatMemoryService;
import com.ouisani.aios.core.controlplane.application.MemoryGovernanceService;
import com.ouisani.aios.core.memory.MemoryLifecycleRuntime;
import com.ouisani.aios.core.memory.MemoryRecallHook;
import io.javalin.Javalin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 普通对话 HTTP 路由 — POST /api/chat，SSE 逐 token 流式。
 * <p>
 * 与工作流拓扑执行（/api/workflow/compile + deploy）并存的「纯对话」入口：
 * 用户消息 + 历史 → {@link LlmRouter#thinkWithHistoryStream} → 逐 token SSE 推送。
 * 对话前从 {@link MemoryManager} 检索相关记忆注入 system prompt，让 AI 记得住事。
 * <p>
 * OS 类比：相当于 /dev/chat — 一个直连 LLM 算力的字符设备，不走 DAG 调度。
 */
public final class ChatRoutes {

    private static final Logger log = LoggerFactory.getLogger(ChatRoutes.class);
    private static final Gson GSON = new Gson();

    /** 普通对话的记忆 namespace — 固定 agentId，可在 MemoryViewer 查看/清理 */
    private static final String CHAT_AGENT_ID = "chat";

    private static final String BASE_SYSTEM_PROMPT =
            "You are AIOS Atelier, a helpful AI assistant in a chat-first workbench. " +
            "Answer concisely and naturally in the user's language. " +
            "When relevant memories are provided, use them to personalize the response.";

    private ChatRoutes() {}

    public static void attachTo(Javalin app) {
        attachTo(app, (CanonicalChatMemoryService) null);
    }

    /**
     * Mount Chat with the composition-owned canonical memory boundary.
     * Passing a null service is retained only for source-compatible legacy
     * experimental embeddings; the canonical server composition always
     * supplies the service and therefore cannot fall back to global memory.
     */
    public static void attachTo(Javalin app, MemoryGovernanceService memory,
                                ArtifactEvidenceApplicationService evidence) {
        CanonicalChatMemoryService canonical = memory == null || evidence == null
                ? null : new CanonicalChatMemoryService(memory, evidence,
                java.time.Clock.systemUTC());
        attachTo(app, canonical);
    }

    static void attachTo(Javalin app, CanonicalChatMemoryService canonicalChatMemory) {
        // ── POST /api/chat — SSE 流式对话 ──
        app.post("/api/chat", ctx -> {
            ctx.contentType("text/event-stream; charset=utf-8");
            ctx.header("Cache-Control", "no-cache");
            ctx.header("Connection", "keep-alive");
            ctx.header("X-Accel-Buffering", "no"); // 禁用 nginx 缓冲，确保逐块推送

            OutputStream out = ctx.outputStream();

            ChatRequest req = null;
            String captureTurnId = null;
            String captureUserMessage = "";
            try {
                req = parseRequest(ctx.body());
                if (req.messages.isEmpty()) {
                    writeEvent(out, Map.of("error", "missing 'messages' field"));
                    out.flush();
                    return;
                }

                LlmRouter router = LlmRouterHolder.get();
                if (router == null) {
                    writeEvent(out, Map.of("error", "LLM router not initialized (backend LLM key may be missing)"));
                    out.flush();
                    return;
                }

                // ── 记忆注入：按最后一条 user 消息检索相关记忆 ──
                String systemPrompt = BASE_SYSTEM_PROMPT;
                String effectiveAgentId = req.agentId == null ? CHAT_AGENT_ID : req.agentId;
                String lastUserQuery = req.messages.stream()
                        .filter(m -> "user".equals(m.role()))
                        .map(ChatMessage::contentAsString)
                        .reduce((first, second) -> second)
                        .orElse("");
                captureUserMessage = lastUserQuery;
                captureTurnId = java.util.UUID.randomUUID().toString();
                String recalled;
                if (canonicalChatMemory != null) {
                    // The authenticated session subject, not a browser
                    // supplied header, is the canonical principal.  Missing
                    // organization/Run/identity is a memory DENY; it never
                    // reaches MemoryLifecycleRuntime or its global store.
                    CanonicalChatMemoryService.ReadResult canonicalRecall =
                            canonicalChatMemory.recall(new CanonicalChatMemoryService.Request(
                                    req.organizationId, req.runId,
                                    AuthManager.instance().verifiedIdentity(ctx),
                                    effectiveAgentId, captureTurnId, lastUserQuery));
                    recalled = canonicalRecall.context();
                    log.info("[ChatRoutes] /api/chat canonical memory: agentId={}, records={}, code={}",
                            effectiveAgentId, canonicalRecall.memoryIds().size(), canonicalRecall.code());
                } else {
                    // Explicit compatibility path for old embeddings that do
                    // not provide a control-plane composition.
                    MemoryLifecycleRuntime.turnStarted(
                            req.organizationId, req.runId, req.sessionId,
                            effectiveAgentId, captureTurnId, lastUserQuery);
                    MemoryRecallHook.RecallResult recallResult = MemoryLifecycleRuntime.recall(
                            req.organizationId, req.runId, req.sessionId,
                            effectiveAgentId, lastUserQuery, captureTurnId);
                    recalled = recallResult.context();
                    log.info("[ChatRoutes] /api/chat legacy memory: agentId={}, messages={}, memoryInjected={}, strategy={}, partial={}",
                            effectiveAgentId, req.messages.size(), recalled != null && !recalled.isBlank(),
                            recallResult.effectiveStrategy(), recallResult.partial());
                }

                // ── 阻塞流式调用：onDelta 在同线程同步回调，逐 token 写 SSE ──
                final OutputStream sink = out;
                String response = router.thinkWithHistoryStream(req.messages, systemPrompt, recalled, delta -> {
                    try {
                        sink.write(("data: " + GSON.toJson(Map.of("delta", delta)) + "\n\n")
                                .getBytes(StandardCharsets.UTF_8));
                        sink.flush();
                    } catch (Exception e) {
                        log.warn("[ChatRoutes] 写 SSE delta 失败: {}", e.getMessage());
                    }
                });
                if (canonicalChatMemory != null) {
                    CanonicalChatMemoryService.CaptureResult captured = canonicalChatMemory
                            .captureCompleted(new CanonicalChatMemoryService.Turn(
                                    new CanonicalChatMemoryService.Request(
                                            req.organizationId, req.runId,
                                            AuthManager.instance().verifiedIdentity(ctx),
                                            effectiveAgentId, captureTurnId, captureUserMessage),
                                    captureUserMessage, response));
                    if (captured.outcome() != CanonicalChatMemoryService.Outcome.CAPTURED
                            && captured.outcome() != CanonicalChatMemoryService.Outcome.IDEMPOTENT) {
                        log.warn("[ChatRoutes] canonical memory capture incomplete: code={}",
                                captured.code());
                    }
                } else {
                    MemoryLifecycleRuntime.turnCompleted(
                            req.organizationId, req.runId, req.sessionId, effectiveAgentId,
                            captureTurnId, captureUserMessage, response, List.of());
                }

                out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (Exception e) {
                if (req != null && captureTurnId != null) {
                    String effectiveAgentId = req.agentId == null ? CHAT_AGENT_ID : req.agentId;
                    if (canonicalChatMemory != null) {
                        CanonicalChatMemoryService.CaptureResult captured = canonicalChatMemory
                                .captureFailed(new CanonicalChatMemoryService.Turn(
                                        new CanonicalChatMemoryService.Request(
                                                req.organizationId, req.runId,
                                                AuthManager.instance().verifiedIdentity(ctx),
                                                effectiveAgentId, captureTurnId, captureUserMessage),
                                        captureUserMessage, null), "CHAT_TURN_FAILED");
                        if (captured.outcome() != CanonicalChatMemoryService.Outcome.CAPTURED
                                && captured.outcome() != CanonicalChatMemoryService.Outcome.IDEMPOTENT) {
                            log.warn("[ChatRoutes] canonical failed-turn capture incomplete: code={}",
                                    captured.code());
                        }
                    } else {
                        MemoryLifecycleRuntime.turnFailed(
                                req.organizationId, req.runId, req.sessionId,
                                effectiveAgentId, captureTurnId,
                                captureUserMessage, null, e);
                    }
                }
                log.error("[ChatRoutes] /api/chat 失败: {}", e.getMessage(), e);
                try {
                    writeEvent(out, Map.of("error", e.getMessage() == null ? "unknown error" : e.getMessage()));
                    out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (Exception ignore) { /* stream already closed */ }
            }
        });

        // ── CORS 预检 ──
        app.options("/api/chat", ctx -> {
            ctx.header("Access-Control-Allow-Methods", "POST, OPTIONS");
            ctx.header("Access-Control-Allow-Headers", "Content-Type, Authorization");
            ctx.result("");
        });

        log.info("[ChatRoutes] 路由已挂载: POST /api/chat (SSE streaming)");
        System.out.println("  ✓ [ChatRoutes] 路由: POST /api/chat (SSE streaming)");
    }

    // ════════════════════════════════════════════════════════════════
    //  内部工具
    // ════════════════════════════════════════════════════════════════

    /** 解析请求体：{ agentId?, messages:[{role,content}], systemPrompt? } */
    private static ChatRequest parseRequest(String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        String agentId = optional(root, "agentId");
        String tenantId = first(root, "organizationId", "tenantId");
        String workflowId = first(root, "runId", "workflowId");
        String sessionId = root.has("sessionId") && !root.get("sessionId").isJsonNull()
                ? root.get("sessionId").getAsString() : null;

        List<ChatMessage> messages = new ArrayList<>();
        if (root.has("messages") && root.get("messages").isJsonArray()) {
            JsonArray arr = root.getAsJsonArray("messages");
            for (var elem : arr) {
                if (!elem.isJsonObject()) continue;
                JsonObject m = elem.getAsJsonObject();
                String role = m.has("role") ? m.get("role").getAsString() : "user";
                String content = m.has("content") && m.get("content").isJsonPrimitive()
                        ? m.get("content").getAsString() : "";
                switch (role) {
                    case "assistant" -> messages.add(ChatMessage.assistant(content));
                    case "system" -> messages.add(ChatMessage.system(content));
                    default -> messages.add(ChatMessage.user(content));
                }
            }
        }
        return new ChatRequest(agentId, tenantId, workflowId, sessionId, messages);
    }

    private static String first(JsonObject root, String primary, String compatibility) {
        String value = optional(root, primary);
        return value == null ? optional(root, compatibility) : value;
    }

    private static String optional(JsonObject root, String name) {
        if (!root.has(name) || root.get(name).isJsonNull()) return null;
        String value = root.get(name).getAsString();
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void writeEvent(OutputStream out, Map<String, String> payload) throws Exception {
        out.write(("data: " + GSON.toJson(payload) + "\n\n").getBytes(StandardCharsets.UTF_8));
    }

    private record ChatRequest(String agentId, String organizationId, String runId,
                               String sessionId, List<ChatMessage> messages) {}
}
