package com.ouisani.aios.core.lsp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LSP 管理器 — 对标 Claude Code 的 src/services/lsp/ 模块。
 * <p>
 * 管理多种语言的 LSP 服务器实例，提供代码智能功能：
 * - 服务器生命周期管理（启动/停止）
 * - 诊断信息获取
 * - 跳转到定义
 * - 查找引用
 * - 代码补全
 * <p>
 * OS 类比：相当于 Linux 的设备驱动管理器 — 每种语言一个驱动（LSP 服务器）。
 */
public class LspManager {

    private static final Logger log = LoggerFactory.getLogger(LspManager.class);
    /** Fixed capability name for the one native process leaf owned by this manager. */
    public static final String PROCESS_TOOL_NAME = "lsp_process_start";
    private static final LspManager INSTANCE = new LspManager(LspManager::startNativeProcess);

    /** LSP 诊断信息 */
    public record LspDiagnostic(
            String filePath,
            int line,
            String severity,  // error, warning, info, hint
            String message
    ) {}

    /** LSP 位置信息 */
    public record LspLocation(
            String filePath,
            int line,
            int col
    ) {}

    /** 支持的语言及其对应的 LSP 服务器启动命令 */
    private static final Map<String, List<String>> LANGUAGE_COMMANDS = Map.of(
            "python", List.of("pylsp"),
            "java", List.of("jdtls"),
            "typescript", List.of("typescript-language-server", "--stdio"),
            "go", List.of("gopls"),
            "rust", List.of("rust-analyzer")
    );

    /** 活跃的 LSP 服务器进程，键为语言名称 */
    private final ConcurrentHashMap<String, Process> activeServers = new ConcurrentHashMap<>();

    /** 各语言对应的工作区根路径 */
    private final ConcurrentHashMap<String, String> workspaceRoots = new ConcurrentHashMap<>();

    /** 各服务器收集的诊断信息 */
    private final ConcurrentHashMap<String, List<LspDiagnostic>> diagnosticsMap = new ConcurrentHashMap<>();

    private final ProcessStarter processStarter;

    /** Package-private seam for deterministic boundary tests; production uses the native leaf below. */
    LspManager(ProcessStarter processStarter) {
        this.processStarter = Objects.requireNonNull(processStarter, "processStarter");
    }

    @FunctionalInterface
    interface ProcessStarter {
        Process start(List<String> command, String workspaceRoot) throws Exception;
    }

    /** Structured result for a governed LSP process start. */
    public record StartResult(boolean accepted, String reasonCode) {
        public static StartResult started() {
            return new StartResult(true, "started");
        }

        public static StartResult rejected(String reasonCode) {
            return new StartResult(false,
                    reasonCode == null || reasonCode.isBlank() ? "lsp_start_rejected" : reasonCode);
        }
    }

    /**
     * 获取单例实例。
     */
    public static LspManager instance() {
        return INSTANCE;
    }

    /**
     * Legacy start surface.  Native process creation is intentionally not reachable
     * without a canonical ActionEnvelope and the one-shot token issued by
     * GovernedToolExecutor.
     *
     * @param language     语言名称（python, java, typescript, go, rust）
     * @param workspaceRoot 工作区根路径
     * @return 是否启动成功
     */
    public boolean startServer(String language, String workspaceRoot) {
        log.warn("[LspManager] reason=governance_context_required operation=start_lsp");
        return false;
    }

    /**
     * Start a fixed language server after the caller has passed through the
     * canonical governance facade.  The caller cannot supply an arbitrary
     * executable: the language-to-command map above remains the only command
     * source.  A durable ActionLedger is supplied by the surrounding
     * GovernedToolExecutor; this leaf consumes the opaque token immediately
     * before the injected/native starter.
     */
    public StartResult startServerGoverned(String language, String workspaceRoot,
                                           ActionEnvelope action,
                                           GovernedExecutionToken token) {
        String normalizedLanguage = normalizeLanguage(language);
        String validation = validateGovernedStart(normalizedLanguage, workspaceRoot, action, token);
        if (validation != null) {
            log.warn("[LspManager] reason={} operation=start_lsp", validation);
            return StartResult.rejected(validation);
        }

        if (!token.consume()) {
            log.warn("[LspManager] reason=governance_token_reused operation=start_lsp");
            return StartResult.rejected("governance_token_reused");
        }

        Process process;
        try {
            process = processStarter.start(LANGUAGE_COMMANDS.get(normalizedLanguage), workspaceRoot);
        } catch (Exception failure) {
            log.warn("[LspManager] reason=process_start_failed operation=start_lsp class={}",
                    failure.getClass().getSimpleName());
            return StartResult.rejected("process_start_failed");
        }
        if (process == null) {
            log.warn("[LspManager] reason=process_start_failed operation=start_lsp");
            return StartResult.rejected("process_start_failed");
        }

        // Do not destroy the old server until the replacement has started.
        // This keeps a failed governed start from taking down a healthy leaf.
        if (activeServers.containsKey(normalizedLanguage)) {
            stopServer(normalizedLanguage);
        }
        activeServers.put(normalizedLanguage, process);
        workspaceRoots.put(normalizedLanguage, workspaceRoot);
        diagnosticsMap.put(normalizedLanguage, Collections.synchronizedList(new ArrayList<>()));

        log.info("[LspManager] started language={} pid={}", normalizedLanguage, safePid(process));
        return StartResult.started();
    }

    /** Canonical parameters used by ActionEnvelope digest validation and callers. */
    public static String startParameters(String language, String workspaceRoot) {
        return "{\"language\":\"" + jsonEscape(normalizeLanguage(language))
                + "\",\"workspaceRoot\":\"" + jsonEscape(workspaceRoot) + "\"}";
    }

    /** Stable non-secret target used by the action envelope. */
    public static String startTarget(String language) {
        return "lsp://" + normalizeLanguage(language);
    }

    private String validateGovernedStart(String language, String workspaceRoot,
                                         ActionEnvelope action, GovernedExecutionToken token) {
        if (language == null || !LANGUAGE_COMMANDS.containsKey(language)) {
            return "unsupported_language";
        }
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            return "workspace_root_required";
        }
        try {
            if (!new File(workspaceRoot).isDirectory()) return "workspace_root_invalid";
        } catch (RuntimeException invalidPath) {
            return "workspace_root_invalid";
        }
        if (action == null) return "missing_action_envelope";
        if (token == null) return "governance_token_required";
        if (!token.matches(action)) return "governance_token_mismatch";
        if (!PROCESS_TOOL_NAME.equals(action.toolName())) return "tool_binding_mismatch";
        if (!"execute".equalsIgnoreCase(action.actionType())) return "action_type_invalid";
        if (!startTarget(language).equals(action.target())) return "action_target_mismatch";
        String parameters = startParameters(language, workspaceRoot);
        if (!parameters.equals(action.parametersJson())) return "action_parameters_mismatch";
        if (!action.actionDigest().equals(action.recomputeDigest(parameters))) {
            return "action_digest_invalid";
        }
        if (action.tenantId() == null || action.tenantId().isBlank()
                || action.workflowId() == null || action.workflowId().isBlank()
                || action.runId() == null || action.runId().isBlank()
                || action.nodeId() == null || action.nodeId().isBlank()
                || action.agentId() == null || action.agentId().isBlank()) {
            return "canonical_identity_required";
        }
        if (action.isExpired(System.currentTimeMillis())) return "action_expired";
        return null;
    }

    private static String normalizeLanguage(String language) {
        return language == null ? null : language.trim().toLowerCase(Locale.ROOT);
    }

    private static String safePid(Process process) {
        try {
            return Long.toString(process.pid());
        } catch (RuntimeException ignored) {
            return "unknown";
        }
    }

    private static String jsonEscape(String value) {
        if (value == null) return "";
        StringBuilder result = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> result.append(c);
            }
        }
        return result.toString();
    }

    /** The only production ProcessBuilder leaf for LSP server start. */
    private static Process startNativeProcess(List<String> command, String workspaceRoot) throws IOException {
        ProcessBuilder process = new ProcessBuilder(command);
        process.directory(new File(workspaceRoot));
        process.redirectErrorStream(true);
        return process.start();
    }

    /**
     * 停止指定语言的 LSP 服务器。
     *
     * @param language 语言名称
     */
    public void stopServer(String language) {
        Process process = activeServers.remove(language);
        if (process != null && process.isAlive()) {
            process.destroyForcibly();
            log.info("[LspManager] 已停止 {} LSP 服务器", language);
        }
        workspaceRoots.remove(language);
        diagnosticsMap.remove(language);
    }

    /**
     * 获取指定文件的诊断信息。
     *
     * @param filePath 文件路径
     * @return 该文件的所有诊断信息列表
     */
    public List<LspDiagnostic> getDiagnostics(String filePath) {
        List<LspDiagnostic> result = new ArrayList<>();
        for (List<LspDiagnostic> diagnostics : diagnosticsMap.values()) {
            for (LspDiagnostic d : diagnostics) {
                if (d.filePath().equals(filePath)) {
                    result.add(d);
                }
            }
        }
        // 按严重程度排序：error > warning > info > hint
        result.sort((a, b) -> severityOrder(a.severity()) - severityOrder(b.severity()));
        return result;
    }

    /**
     * 跳转到定义。
     *
     * @param filePath 文件路径
     * @param line     行号（从 0 开始）
     * @param col      列号（从 0 开始）
     * @return 定义位置，未找到则返回 null
     */
    public LspLocation goToDefinition(String filePath, int line, int col) {
        String language = detectLanguage(filePath);
        if (language == null || !activeServers.containsKey(language)) {
            log.debug("[LspManager] 无法跳转到定义：语言 {} 的服务器未运行", language);
            return null;
        }

        log.debug("[LspManager] 请求跳转到定义: {}:{}:{}", filePath, line, col);
        // TODO: 通过 LSP 协议发送 textDocument/definition 请求并解析响应
        // 当前为框架实现，后续需对接真实的 LSP JSON-RPC 通信
        return null;
    }

    /**
     * 查找所有引用。
     *
     * @param filePath 文件路径
     * @param line     行号（从 0 开始）
     * @param col      列号（从 0 开始）
     * @return 引用位置列表
     */
    public List<LspLocation> findReferences(String filePath, int line, int col) {
        String language = detectLanguage(filePath);
        if (language == null || !activeServers.containsKey(language)) {
            log.debug("[LspManager] 无法查找引用：语言 {} 的服务器未运行", language);
            return List.of();
        }

        log.debug("[LspManager] 请求查找引用: {}:{}:{}", filePath, line, col);
        // TODO: 通过 LSP 协议发送 textDocument/references 请求并解析响应
        // 当前为框架实现，后续需对接真实的 LSP JSON-RPC 通信
        return List.of();
    }

    /**
     * 获取代码补全建议。
     *
     * @param filePath 文件路径
     * @param line     行号（从 0 开始）
     * @param col      列号（从 0 开始）
     * @return 补全项列表（当前返回标签列表）
     */
    public List<String> getCompletions(String filePath, int line, int col) {
        String language = detectLanguage(filePath);
        if (language == null || !activeServers.containsKey(language)) {
            log.debug("[LspManager] 无法获取补全：语言 {} 的服务器未运行", language);
            return List.of();
        }

        log.debug("[LspManager] 请求代码补全: {}:{}:{}", filePath, line, col);
        // TODO: 通过 LSP 协议发送 textDocument/completion 请求并解析响应
        // 当前为框架实现，后续需对接真实的 LSP JSON-RPC 通信
        return List.of();
    }

    /**
     * 根据文件路径检测语言类型。
     */
    private String detectLanguage(String filePath) {
        if (filePath.endsWith(".py")) return "python";
        if (filePath.endsWith(".java")) return "java";
        if (filePath.endsWith(".ts") || filePath.endsWith(".tsx")) return "typescript";
        if (filePath.endsWith(".go")) return "go";
        if (filePath.endsWith(".rs")) return "rust";
        return null;
    }

    /**
     * 严重程度排序权重。
     */
    private int severityOrder(String severity) {
        return switch (severity.toLowerCase()) {
            case "error" -> 0;
            case "warning" -> 1;
            case "info" -> 2;
            case "hint" -> 3;
            default -> 4;
        };
    }

    /**
     * 停止所有 LSP 服务器。
     */
    public void stopAll() {
        for (String language : List.copyOf(activeServers.keySet())) {
            stopServer(language);
        }
    }
}
