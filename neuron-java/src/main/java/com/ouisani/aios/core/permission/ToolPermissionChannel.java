package com.ouisani.aios.core.permission;

import com.ouisani.aios.core.network.EventBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * 工具级权限审批通道 — 把 {@link PermissionChecker} 的 ASK 决策真正暴露给人类裁决。
 * <p>
 * <b>设计借鉴</b>：镜像 {@link com.ouisani.aios.core.security.PrivilegeSyscallFilter#requestHumanApproval}
 * 的 CompletableFuture 阻塞审批模式，但结果为三态（支持 standing scoped approvals）：
 * <ul>
 *   <li>{@link ApprovalResponse#ALLOW_ONCE} — 本次放行，下次再问</li>
 *   <li>{@link ApprovalResponse#ALWAYS_TARGET} — 永久放行此 target（调用方据此调
 *       {@link PermissionChecker#grantTargetApproval} 记账）</li>
 *   <li>{@link ApprovalResponse#DENY} — 拒绝</li>
 * </ul>
 * <p>
 * <b>Fail-closed</b>：当 EventBus 上无审批订阅者时（含 headless 运行），
 * {@link #requestApproval} 立即返回 {@link ApprovalResponse#DENY}；只有前端通过
 * {@code /api/permission/stream} WS 连接并订阅 {@link #CHANNEL} 后，才进入阻塞审批。
 * <p>
 * <b>线程模型</b>：QueryEngine 在虚拟线程上调用 {@link #requestApproval}，
 * {@code CompletableFuture.get} 不 pin 虚拟线程，阻塞是友好的。
 * <p>
 * OS 类比：相当于 Linux 的 {@code /proc/sys/kernel/hotplug} — 内核遇到需要用户态介入的事件，
 * 通过该通道通知用户态守护进程；用户态回填结果后内核继续。
 */
public final class ToolPermissionChannel {

    private static final Logger log = LoggerFactory.getLogger(ToolPermissionChannel.class);

    /** EventBus 审批请求通道 — WS 端点订阅此通道转发给前端。 */
    public static final String CHANNEL = "permission.tool.ask";

    /** 审批等待超时（秒）— 超时默认拒绝，避免 agent loop 无限阻塞。 */
    static final long APPROVAL_TIMEOUT_SECONDS = 120;

    /** 待审批请求：requestId → CompletableFuture<ApprovalResponse>。 */
    private static final ConcurrentHashMap<String, CompletableFuture<ApprovalResponse>> pending =
            new ConcurrentHashMap<>();
    /** requestId → action digest；用于前端回填时绑定审批对象。 */
    private static final ConcurrentHashMap<String, String> pendingDigests = new ConcurrentHashMap<>();

    private ToolPermissionChannel() {}

    /** 审批三态结果 — 支持 standing scoped approvals 的「永久此 target」。 */
    public enum ApprovalResponse {
        /** 本次放行，下次仍询问。 */
        ALLOW_ONCE,
        /** 永久放行此 target — 调用方应调 PermissionChecker.grantTargetApproval 记账。 */
        ALWAYS_TARGET,
        /** 拒绝执行。 */
        DENY;

        /** 安全解析：未知、空或缺失字符串均拒绝，避免协议错误变成放行。 */
        public static ApprovalResponse safeValueOf(String s) {
            if (s == null || s.isBlank()) {
                log.warn("[ToolPermission] reason_code=EMPTY_APPROVAL_DECISION");
                return DENY;
            }
            try {
                return ApprovalResponse.valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                log.warn("[ToolPermission] reason_code=UNKNOWN_APPROVAL_DECISION");
                return DENY;
            }
        }
    }

    /**
     * 请求人类审批一次工具调用（向后兼容 4 参 — 不带 spawn 树上下文）。
     * <p>
     * 等价于 {@code depth=0, parentChain=[], isSubAgent=false}（顶层 agent 语义）。
     * 保留以兼容既有调用点；新调用点应使用带 spawn 树上下文的 7 参重载。
     *
     * @param agentId     发起 Agent ID
     * @param toolName    工具名
     * @param target      目标标识（可为 null；非 null 时前端展示「永久允许此 target」选项）
     * @param description 决策消息（来自 PermissionDecision.message）
     * @return 审批结果
     */
    public static ApprovalResponse requestApproval(String agentId, String toolName,
                                                   String target, String description) {
        return requestApproval(agentId, toolName, target, description,
                0, List.of(), false, APPROVAL_TIMEOUT_SECONDS);
    }

    /**
     * 请求人类审批一次工具调用 — <b>携带 spawn 树上下文</b>（LIM 攻击面闭合）。
     * <p>
     * 传统 cgroup/capability 模型未考虑动态 spawn 的子 agent 经自然语言/子链请求权限升级。
     * 本重载把请求者在 spawn 树中的位置（depth + parentChain）暴露给人类审批者，使其能识破
     * 「这是 depth=3 子 agent 求 shell」的社会工程；并供深度感知策略（{@link EscalationPolicy}）
     * 在调用前预判（破坏性工具深层 auto-deny，根本不到本方法）。
     * <p>
     * 流程：
     * <ol>
     *   <li>EventBus 无订阅者 → 立即返回 {@link ApprovalResponse#DENY}</li>
     *   <li>否则广播 {@link #CHANNEL} 携带
     *       {requestId, agentId, toolName, target, description, depth, parentChain, isSubAgent, timestamp}，</li>
     *   <li>阻塞 {@code future.get(120s)}；超时/异常 → {@link ApprovalResponse#DENY}</li>
     * </ol>
     *
     * @param agentId      发起 Agent ID
     * @param toolName     工具名
     * @param target       目标标识（可为 null）
     * @param description  决策消息
     * @param depth        请求者在 spawn 树的深度（顶层=0）；由 {@code DelegationGuard.currentDepth()} 提供
     * @param parentChain  祖先 agentId 列表（不含自身）；由 {@code DelegationGuard.currentChain()} 提供
     * @param isSubAgent   是否为子 agent（depth&gt;0 或 chain 非空）
     * @return 审批结果
     */
    public static ApprovalResponse requestApproval(String agentId, String toolName,
                                                   String target, String description,
                                                   int depth, List<String> parentChain,
                                                   boolean isSubAgent) {
        return requestApproval(agentId, toolName, target, description,
                depth, parentChain, isSubAgent, APPROVAL_TIMEOUT_SECONDS);
    }

    /**
     * 请求审批并携带 Action Gate 的不可变身份/参数摘要。
     * <p>旧重载保持兼容；新调用方应优先使用此方法，使前端审批卡片能够展示并
     * 回传 actionDigest/workflowId/traceId，审计链可以精确绑定到本次行动。</p>
     */
    public static ApprovalResponse requestApproval(String agentId, String toolName,
                                                   String target, String description,
                                                   int depth, List<String> parentChain,
                                                   boolean isSubAgent, String actionDigest,
                                                   String workflowId, String traceId) {
        return requestApproval(agentId, toolName, target, description,
                depth, parentChain, isSubAgent, APPROVAL_TIMEOUT_SECONDS,
                actionDigest, workflowId, traceId);
    }

    /**
     * 可指定超时的审批请求（带完整 spawn 树上下文）— 供测试用短超时验证 timeout → DENY 路径。
     */
    static ApprovalResponse requestApproval(String agentId, String toolName,
                                            String target, String description,
                                            int depth, List<String> parentChain,
                                            boolean isSubAgent, long timeoutSeconds) {
        return requestApproval(agentId, toolName, target, description, depth, parentChain,
                isSubAgent, timeoutSeconds, null, null, null);
    }

    private static ApprovalResponse requestApproval(String agentId, String toolName,
                                                   String target, String description,
                                                   int depth, List<String> parentChain,
                                                   boolean isSubAgent, long timeoutSeconds,
                                                   String actionDigest, String workflowId,
                                                   String traceId) {
        EventBus bus = EventBus.instance();

        // 没有能接收审批请求的消费者时，危险动作必须默认拒绝。
        if (bus.subscriberCount(CHANNEL) == 0) {
            log.warn("[ToolPermission] reason_code=NO_APPROVAL_SUBSCRIBERS tool={} depth={}",
                    safeLogValue(toolName), depth);
            return ApprovalResponse.DENY;
        }

        return requestApproval(agentId, toolName, target, description, depth, parentChain,
                isSubAgent, timeoutSeconds, actionDigest, workflowId, traceId,
                payload -> bus.broadcast(CHANNEL, payload));
    }

    /**
     * 发送并等待审批结果的内部实现。publisher 仅用于测试注入发布异常，生产路径仍使用 EventBus。
     */
    private static ApprovalResponse requestApproval(String agentId, String toolName,
                                                    String target, String description,
                                                    int depth, List<String> parentChain,
                                                    boolean isSubAgent, long timeoutSeconds,
                                                    String actionDigest, String workflowId,
                                                    String traceId, Consumer<String> publisher) {
        String requestId = "perm_" + UUID.randomUUID();
        CompletableFuture<ApprovalResponse> future = new CompletableFuture<>();
        pending.put(requestId, future);
        if (actionDigest != null && !actionDigest.isBlank()) {
            pendingDigests.put(requestId, actionDigest);
        }

        String payload = buildPayload(requestId, agentId, toolName, target, description,
                depth, parentChain, isSubAgent, actionDigest, workflowId, traceId);

        try {
            if (publisher == null) {
                log.warn("[ToolPermission] reason_code=APPROVAL_PUBLISHER_MISSING requestId={}", requestId);
                return ApprovalResponse.DENY;
            }
            publisher.accept(payload);
            log.info("[ToolPermission] reason_code=APPROVAL_REQUEST_BROADCAST requestId={} tool={} depth={}",
                    requestId, safeLogValue(toolName), depth);
            ApprovalResponse response = future.get(timeoutSeconds, TimeUnit.SECONDS);
            if (response == null) {
                log.warn("[ToolPermission] reason_code=EMPTY_APPROVAL_RESPONSE requestId={}", requestId);
                return ApprovalResponse.DENY;
            }
            return response;
        } catch (TimeoutException e) {
            log.warn("[ToolPermission] reason_code=APPROVAL_TIMEOUT requestId={} timeoutSeconds={}",
                    requestId, timeoutSeconds);
            return ApprovalResponse.DENY;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[ToolPermission] reason_code=APPROVAL_INTERRUPTED requestId={}", requestId);
            return ApprovalResponse.DENY;
        } catch (ExecutionException e) {
            log.warn("[ToolPermission] reason_code=APPROVAL_EXCEPTION requestId={}", requestId);
            return ApprovalResponse.DENY;
        } catch (RuntimeException e) {
            log.warn("[ToolPermission] reason_code=APPROVAL_EXCEPTION requestId={}", requestId);
            return ApprovalResponse.DENY;
        } finally {
            pending.remove(requestId);
            pendingDigests.remove(requestId);
        }
    }

    /**
     * 构建审批请求 JSON payload — 含 spawn 树上下文（depth/parentChain/isSubAgent）。
     * <p>
     * 用 StringBuilder 而非 {@code String.format} 构建，因 parentChain 是字符串数组，
     * {@code String.format} 无法正确处理数组内元素的 JSON 转义（引号/反斜杠会破坏 payload）。
     */
    private static String buildPayload(String requestId, String agentId, String toolName,
                                       String target, String description,
                                       int depth, List<String> parentChain, boolean isSubAgent,
                                       String actionDigest, String workflowId, String traceId) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"requestId\":\"").append(escapeJson(requestId)).append('"');
        sb.append(",\"agentId\":\"").append(escapeJson(agentId)).append('"');
        sb.append(",\"toolName\":\"").append(escapeJson(toolName)).append('"');
        sb.append(",\"target\":\"").append(escapeJson(target)).append('"');
        sb.append(",\"description\":\"").append(escapeJson(description)).append('"');
        sb.append(",\"depth\":").append(depth);
        sb.append(",\"parentChain\":[");
        if (parentChain != null) {
            for (int i = 0; i < parentChain.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(escapeJson(parentChain.get(i))).append('"');
            }
        }
        sb.append("]");
        sb.append(",\"isSubAgent\":").append(isSubAgent);
        sb.append(",\"actionDigest\":\"").append(escapeJson(actionDigest)).append('"');
        sb.append(",\"workflowId\":\"").append(escapeJson(workflowId)).append('"');
        sb.append(",\"traceId\":\"").append(escapeJson(traceId)).append('"');
        sb.append(",\"timestamp\":").append(System.currentTimeMillis());
        sb.append('}');
        return sb.toString();
    }

    /**
     * 提交审批结果 — 供 WS 端点（{@code PermissionApprovalRoutes}）在前端回填时调用。
     *
     * @param requestId 请求 ID（来自 {@link #CHANNEL} 广播的 payload）
     * @param response  审批决策
     * @return true 如果 requestId 存在并已处理；false 如果 ID 不存在或已过期
     */
    public static boolean respond(String requestId, ApprovalResponse response) {
        return respond(requestId, response, null);
    }

    /**
     * 带摘要的审批回填。若请求带有摘要，则回填摘要必须完全一致；旧调用方
     * 传 null 仍兼容，但新的 UI/客户端应始终回传摘要。
     */
    public static boolean respond(String requestId, ApprovalResponse response, String actionDigest) {
        CompletableFuture<ApprovalResponse> future = pending.get(requestId);
        if (future == null) {
            log.warn("[ToolPermission] reason_code=APPROVAL_REQUEST_NOT_FOUND");
            return false;
        }
        String expectedDigest = pendingDigests.get(requestId);
        if (expectedDigest != null && !expectedDigest.equals(actionDigest)) {
            log.warn("[ToolPermission] reason_code=APPROVAL_DIGEST_MISMATCH requestId={}", requestId);
            return false;
        }
        ApprovalResponse safeResponse = response == null ? ApprovalResponse.DENY : response;
        if (response == null) {
            log.warn("[ToolPermission] reason_code=EMPTY_APPROVAL_RESPONSE requestId={}", requestId);
        }
        return future.complete(safeResponse);
    }

    /** 待处理的审批请求数量 — 监控/测试用。 */
    public static int pendingCount() {
        return pending.size();
    }

    /**
     * 仅供同包回归测试注入发布异常；不绕过订阅者检查，也不改变生产事件协议。
     */
    static ApprovalResponse requestApprovalWithPublisherForTest(
            String agentId, String toolName, String target, String description,
            int depth, List<String> parentChain, boolean isSubAgent, long timeoutSeconds,
            Consumer<String> publisher) {
        if (EventBus.instance().subscriberCount(CHANNEL) == 0) {
            log.warn("[ToolPermission] reason_code=NO_APPROVAL_SUBSCRIBERS tool={} depth={}",
                    safeLogValue(toolName), depth);
            return ApprovalResponse.DENY;
        }
        return requestApproval(agentId, toolName, target, description, depth, parentChain,
                isSubAgent, timeoutSeconds, null, null, null, publisher);
    }

    /** JSON 字符串转义 — 避免 toolName/description 含引号破坏 payload。 */
    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String safeLogValue(String value) {
        if (value == null || value.isBlank()) return "<blank>";
        return value.replaceAll("[^A-Za-z0-9_.:-]", "_");
    }
}
