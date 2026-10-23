package com.ouisani.aios.core.mcp;

import com.ouisani.aios.core.action.ActionEnvelope;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * MCP Stdio 传输层 — 通过标准输入输出与 MCP 服务器子进程通信。
 * <p>
 * OS 类比: 设备驱动程序的底层 I/O 管道——内核通过 stdin/stdout 与用户态驱动进程交换数据。
 * <p>
 * MCP 协议规定：每行一个 JSON-RPC 2.0 消息，以换行符分隔。
 */
public class McpStdioTransport implements McpTransport {
    private static final Logger log = LoggerFactory.getLogger(McpStdioTransport.class);
    public static final String PROCESS_TOOL_NAME = "mcp_stdio_process";

    private Process process;
    private BufferedWriter writer;
    private BufferedReader reader;
    private Thread readThread;
    private Consumer<String> messageHandler; // 接收到消息时的回调
    private List<String> pendingCommand; // 待启动的命令
    private final NativeProcessStarter processStarter;
    private volatile CanonicalProcessStartBoundary canonicalBoundary;

    public McpStdioTransport() {
        this(McpStdioTransport::startNativeProcess);
    }

    /** Deterministic process seam for the canonical boundary tests. */
    public McpStdioTransport(NativeProcessStarter processStarter) {
        this.processStarter = Objects.requireNonNull(processStarter,
                "MCP process starter must not be null");
    }

    /**
     * @deprecated a command and callback do not prove identity, policy,
     * delegation or the durable action claim.  Use {@link
     * #startGoverned(List, Consumer, CanonicalProcessStartContext)}.
     */
    @Deprecated
    public void start(List<String> command, Consumer<String> onMessageReceived) throws IOException {
        throw governanceRequired();
    }

    /**
     * 实现 McpTransport 接口。
     * 需要先通过 setCommand() 设置启动命令，再调用 start()。
     */
    @Override
    @Deprecated
    public void start(Consumer<String> onMessageReceived) throws IOException {
        throw governanceRequired();
    }

    /**
     * 设置启动命令（用于 McpTransport 接口模式）。
     */
    public void setCommand(List<String> command) {
        this.pendingCommand = command == null ? null : List.copyOf(command);
    }

    /**
     * Starts one fixed MCP process only after the caller supplies the action
     * marker and a composed canonical boundary.  The boundary is responsible
     * for the durable Action Ledger claim and Evidence write before this
     * method can reach the native process starter.
     */
    public StartResult startGoverned(List<String> command,
                                     Consumer<String> onMessageReceived,
                                     CanonicalProcessStartContext context) {
        String invalid = validateStart(command, onMessageReceived, context);
        if (invalid != null) return StartResult.rejected(invalid);

        CanonicalProcessStartBoundary boundary = canonicalBoundary;
        if (boundary == null) {
            log.warn("[MCP Transport] reason=canonical_boundary_unavailable operation=start_stdio");
            return StartResult.rejected("MCP_STDIO_CANONICAL_BOUNDARY_UNAVAILABLE");
        }
        if (!context.governedToken().consume()) {
            log.warn("[MCP Transport] reason=governance_token_missing_or_reused operation=start_stdio");
            return StartResult.rejected("MCP_STDIO_GOVERNANCE_TOKEN_REUSED");
        }

        CanonicalProcessStartBoundary.StartClaim claim;
        try {
            claim = boundary.claim(context, List.copyOf(command));
        } catch (RuntimeException failure) {
            log.warn("[MCP Transport] reason=canonical_claim_failed operation=start_stdio class={}",
                    failure.getClass().getSimpleName());
            return StartResult.rejected("MCP_STDIO_CANONICAL_CLAIM_FAILED");
        }
        if (claim == null) return StartResult.rejected("MCP_STDIO_CANONICAL_CLAIM_INVALID");
        if (claim.replayed()) {
            return StartResult.replayedResult(claim.reasonCode());
        }
        if (!claim.accepted()) return StartResult.rejected(claim.reasonCode());

        this.pendingCommand = List.copyOf(command);
        this.messageHandler = onMessageReceived;
        try {
            doStartAfterGovernance();
        } catch (IOException failure) {
            safelyFail(boundary, claim, context, "MCP_STDIO_PROCESS_START_FAILED");
            log.warn("[MCP Transport] reason=process_start_failed operation=start_stdio");
            return StartResult.rejected("MCP_STDIO_PROCESS_START_FAILED");
        }

        try {
            boundary.started(claim, context);
        } catch (RuntimeException failure) {
            safelyInDoubt(boundary, claim, context, "MCP_STDIO_EVIDENCE_WRITE_FAILED");
            log.warn("[MCP Transport] reason=evidence_write_failed operation=start_stdio");
            return StartResult.rejected("MCP_STDIO_EVIDENCE_WRITE_FAILED");
        }
        return StartResult.started();
    }

    private void doStartAfterGovernance() throws IOException {
        if (pendingCommand == null || pendingCommand.isEmpty()) {
            throw new IOException("MCP command is missing");
        }

        log.info("[MCP Transport] 启动 Stdio 进程: argc={}", pendingCommand.size());
        this.process = processStarter.start(pendingCommand);
        if (this.process == null) throw new IOException("MCP process starter returned no process");

        this.writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream()));
        this.reader = new BufferedReader(new InputStreamReader(process.getInputStream()));

        // 在独立的虚拟线程中持续监听子进程的输出
        this.readThread = Thread.startVirtualThread(this::readLoop);
    }

    /** The only default native process leaf; callers can only reach it after the governed method. */
    private static Process startNativeProcess(List<String> command) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        // 合并错误流，防止子进程因为 stderr 写满而阻塞死锁。
        pb.redirectErrorStream(true);
        return pb.start();
    }

    private static IOException governanceRequired() {
        return new IOException("MCP_STDIO_GOVERNANCE_CONTEXT_REQUIRED");
    }

    private static String validateStart(List<String> command,
                                        Consumer<String> onMessageReceived,
                                        CanonicalProcessStartContext context) {
        if (command == null || command.isEmpty()) return "MCP_STDIO_COMMAND_MISSING";
        if (command.size() > 128 || command.stream().anyMatch(value -> value == null || value.isBlank())) {
            return "MCP_STDIO_COMMAND_INVALID";
        }
        if (onMessageReceived == null) return "MCP_STDIO_MESSAGE_HANDLER_MISSING";
        if (context == null) return "MCP_STDIO_CANONICAL_CONTEXT_REQUIRED";
        if (!context.governedToken().matches(context.action())) {
            return "MCP_STDIO_GOVERNANCE_TOKEN_MISMATCH";
        }
        if (!context.commandDigest().equals(commandDigest(command))) {
            return "MCP_STDIO_COMMAND_DIGEST_MISMATCH";
        }
        ActionEnvelope action = context.action();
        if (!PROCESS_TOOL_NAME.equals(action.toolName())) return "MCP_STDIO_TOOL_BINDING_MISMATCH";
        if (!action.target().equals("mcp-stdio://" + context.serverName())) {
            return "MCP_STDIO_TARGET_MISMATCH";
        }
        if (!action.actionDigest().equals(action.recomputeDigest(commandParameters(command)))) {
            return "MCP_STDIO_ACTION_DIGEST_MISMATCH";
        }
        if (!context.evidenceContext().matches(action)) {
            return "MCP_STDIO_EVIDENCE_CONTEXT_MISMATCH";
        }
        return null;
    }

    /** Stable, non-secret fingerprint of the exact ProcessBuilder argument list. */
    public static String commandDigest(List<String> command) {
        Objects.requireNonNull(command, "MCP command must not be null");
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(commandParameters(command).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    /** Stable action parameters; callers must bind this value into the ActionEnvelope digest. */
    public static String commandParameters(List<String> command) {
        Objects.requireNonNull(command, "MCP command must not be null");
        StringBuilder json = new StringBuilder("{\"command\":[");
        for (int i = 0; i < command.size(); i++) {
            if (i > 0) json.append(',');
            json.append('"').append(jsonEscape(command.get(i))).append('"');
        }
        return json.append("]}").toString();
    }

    private static String jsonEscape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private static void safelyFail(CanonicalProcessStartBoundary boundary,
                                   CanonicalProcessStartBoundary.StartClaim claim,
                                   CanonicalProcessStartContext context, String reason) {
        try {
            boundary.failed(claim, context, reason);
        } catch (RuntimeException ignored) {
            log.warn("[MCP Transport] reason=canonical_failure_record_failed operation=start_stdio");
        }
    }

    private static void safelyInDoubt(CanonicalProcessStartBoundary boundary,
                                      CanonicalProcessStartBoundary.StartClaim claim,
                                      CanonicalProcessStartContext context, String reason) {
        try {
            boundary.inDoubt(claim, context, reason);
        } catch (RuntimeException ignored) {
            log.warn("[MCP Transport] reason=canonical_indoubt_record_failed operation=start_stdio");
        }
    }

    private void readLoop() {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                // MCP 协议规定：每行一个 JSON 对象
                if (!line.trim().isEmpty()) {
                    log.debug("[MCP Stdio] RECV: {}", line);
                    if (messageHandler != null) {
                        messageHandler.accept(line);
                    }
                }
            }
        } catch (IOException e) {
            log.error("[MCP Stdio] 读取循环意外终止", e);
        } finally {
            log.warn("[MCP Stdio] 进程流已关闭");
        }
    }

    public synchronized void send(String jsonMessage) throws IOException {
        if (McpHttpTransport.isToolCallMessage(jsonMessage)) {
            throw new IOException("MCP tools/call requires governance context");
        }
        sendAfterValidation(jsonMessage);
    }

    /** Package-private leaf used only by McpClient after canonical validation. */
    synchronized void sendGoverned(String jsonMessage) throws IOException {
        if (!McpHttpTransport.isToolCallMessage(jsonMessage)) {
            throw new IOException("MCP governed transport requires tools/call");
        }
        sendAfterValidation(jsonMessage);
    }

    /** Package-private control-plane leaf used only by a canonical handshake. */
    synchronized void sendControlGoverned(String jsonMessage) throws IOException {
        if (McpHttpTransport.isToolCallMessage(jsonMessage)) {
            throw new IOException("MCP governed control transport rejects tools/call");
        }
        sendAfterValidation(jsonMessage);
    }

    private void sendAfterValidation(String jsonMessage) throws IOException {
        if (writer == null) throw new IOException("传输层未启动，请先调用 start()");
        log.debug("[MCP Stdio] SEND: message_bytes={}", jsonMessage.length());
        writer.write(jsonMessage);
        writer.newLine(); // 必须发送换行符
        writer.flush();   // 必须刷新缓冲区
    }

    public void close() {
        if (process != null) {
            process.destroy();
        }
        if (readThread != null) {
            readThread.interrupt();
        }
    }

    public boolean isRunning() {
        return process != null && process.isAlive();
    }

    public void configureCanonicalBoundary(CanonicalProcessStartBoundary boundary) {
        this.canonicalBoundary = Objects.requireNonNull(boundary,
                "MCP canonical process boundary must not be null");
    }

    public void clearCanonicalBoundary(CanonicalProcessStartBoundary expected) {
        if (expected == null || canonicalBoundary == expected) canonicalBoundary = null;
    }

    @FunctionalInterface
    public interface NativeProcessStarter {
        Process start(List<String> command) throws IOException;
    }

    public interface CanonicalProcessStartBoundary {
        StartClaim claim(CanonicalProcessStartContext context, List<String> command);

        void started(StartClaim claim, CanonicalProcessStartContext context);

        void failed(StartClaim claim, CanonicalProcessStartContext context, String reasonCode);

        default void inDoubt(StartClaim claim, CanonicalProcessStartContext context,
                             String reasonCode) {
            failed(claim, context, reasonCode);
        }

        record StartClaim(boolean accepted, boolean replayed, String reasonCode, Object handle) {
            public StartClaim {
                reasonCode = Objects.requireNonNull(reasonCode, "MCP claim reason must not be null");
            }

            public static StartClaim accepted(Object handle) {
                return new StartClaim(true, false, "CLAIMED", handle);
            }

            public static StartClaim replayed(Object handle) {
                return new StartClaim(true, true, "ACTION_ALREADY_SETTLED", handle);
            }

            public static StartClaim rejected(String reasonCode) {
                return new StartClaim(false, false, reasonCode, null);
            }
        }
    }

    /** Canonical action/evidence context for one MCP stdio process start. */
    public record CanonicalProcessStartContext(
            ActionEnvelope action,
            GovernedExecutionToken governedToken,
            String serverName,
            String eventId,
            String commandDigest,
            GovernedMcpHttpTransport.McpExecutionEvidenceContext evidenceContext) {
        public CanonicalProcessStartContext {
            action = Objects.requireNonNull(action, "MCP process action must not be null");
            governedToken = Objects.requireNonNull(governedToken,
                    "MCP process governance token must not be null");
            serverName = requiredId(serverName, "serverName");
            eventId = requiredId(eventId, "eventId");
            commandDigest = Objects.requireNonNull(commandDigest,
                    "MCP command digest must not be null");
            evidenceContext = Objects.requireNonNull(evidenceContext,
                    "MCP process evidence context must not be null");
        }

        private static String requiredId(String value, String field) {
            if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return value;
        }
    }

    public record StartResult(boolean accepted, boolean replayed, String reasonCode) {
        public StartResult {
            reasonCode = Objects.requireNonNull(reasonCode, "MCP start reason must not be null");
        }

        static StartResult started() { return new StartResult(true, false, "MCP_STDIO_STARTED"); }
        static StartResult replayedResult(String reason) {
            return new StartResult(true, true, reason == null ? "ACTION_ALREADY_SETTLED" : reason);
        }
        static StartResult rejected(String reason) { return new StartResult(false, false, reason); }
    }
}
