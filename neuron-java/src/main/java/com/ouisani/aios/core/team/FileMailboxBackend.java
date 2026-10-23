package com.ouisani.aios.core.team;

import com.ouisani.aios.core.network.EventBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 文件原子写入邮箱后端 — 借鉴 OpenHarness 的 TeammateMailbox。
 * <p>
 * OpenHarness 用 {@code .tmp + os.replace()} 实现跨进程原子消息投递，
 * 无需消息中间件。本类将同样的模式引入 AIOS，用于支持多 JVM 实例
 * （SemanticRaftNode 集群模式）的跨进程 Agent 通信。
 * <p>
 * <h3>设计原理</h3>
 * <pre>
 *   Agent A (JVM 1)                    Agent B (JVM 2)
 *      │                                  │
 *      │  1. 写入 .tmp 文件                │
 *      │  2. Files.move(.tmp → .msg,      │
 *      │     ATOMIC_MOVE)                 │
 *      │──────────────────────────────────→│
 *      │                                  │  3. WatchService 检测到 .msg 文件
 *      │                                  │  4. 读取并投递到 AgentMailbox
 *      │                                  │  5. 删除 .msg 文件
 * </pre>
 * <p>
 * <h3>OS 类比</h3>
 * <ul>
 *   <li>Linux Mailbox IPC ({@code /var/spool/mail/}) — 经典的文件邮箱</li>
 *   <li>Redis AOF — 先写临时文件再原子 rename，保证持久化安全</li>
 *   <li>Postfix MTA — 邮件队列基于文件系统，崩溃安全</li>
 * </ul>
 * <p>
 * <h3>使用方式</h3>
 * <pre>{@code
 * // 启用文件邮箱后端（集群模式）
 * FileMailboxBackend backend = FileMailboxBackend.enable();
 *
 * // canonical transport is mounted explicitly by the control-plane composition
 * projection.publish(envelope, canonicalSendResult);
 * projection.drain("agent-instance-002", consumer);
 * }</pre>
 * <p>
 * 不修改现有 {@link AgentMailbox} 的任何逻辑。旧 {@link MailMessage}
 * 写入和 WatchService API 仅保留源兼容签名并 fail-closed；
 * 跨进程控制面只能通过显式的 canonical envelope projection 使用本类的
 * {@link #writeCanonicalEnvelope(String, String, String)}、
 * {@link #readCanonicalEnvelopes(String)} 和
 * {@link #ackCanonicalEnvelope(String, String)}。
 *
 * @see AgentMailbox
 * @see MailMessage
 */
public final class FileMailboxBackend {

    private static final Logger log = LoggerFactory.getLogger(FileMailboxBackend.class);

    /** 单例 */
    private static volatile FileMailboxBackend instance;

    /** 默认 VFS 邮箱根目录（只在显式 enable() 时使用） */
    private static final String MAILBOX_ROOT = "/vfs/mailbox";

    /** 消息文件后缀 */
    private static final String MSG_SUFFIX = ".msg";

    /** Canonical envelope transport suffix; legacy MailMessage never uses it. */
    private static final String CANONICAL_MSG_SUFFIX = ".canonical.msg";

    /** Canonical receiver namespace, separated from the legacy inbox. */
    private static final String CANONICAL_ROOT = "canonical";

    /** 临时文件后缀 — 先写 .tmp 再原子 rename */
    private static final String TMP_SUFFIX = ".tmp";

    /** 已注册的 WatchService 监听线程 */
    private final Map<String, Thread> watchers = new ConcurrentHashMap<>();

    /** 是否已启用 */
    private volatile boolean enabled = false;

    /** 集群节点 ID — 用于区分不同 JVM 实例 */
    private String nodeId = "local";

    private final Path mailboxRoot;

    private FileMailboxBackend() {
        this(Paths.get(MAILBOX_ROOT));
    }

    private FileMailboxBackend(Path mailboxRoot) {
        this.mailboxRoot = Objects.requireNonNull(mailboxRoot, "mailbox root must not be null")
                .toAbsolutePath().normalize();
    }

    /**
     * Creates an explicit, non-singleton backend.  Production composition
     * must inject a configured data root; tests use a temporary directory.
     */
    public static FileMailboxBackend forRoot(Path mailboxRoot) {
        return new FileMailboxBackend(mailboxRoot);
    }

    public static FileMailboxBackend getInstance() {
        if (instance == null) {
            synchronized (FileMailboxBackend.class) {
                if (instance == null) {
                    instance = new FileMailboxBackend();
                }
            }
        }
        return instance;
    }

    /**
     * 启用文件邮箱后端 — 创建 VFS 邮箱根目录。
     *
     * @param nodeId 当前集群节点 ID
     */
    public void enable(String nodeId) {
        this.nodeId = nodeId != null ? nodeId : "local";
        this.enabled = true;
        try {
            Files.createDirectories(mailboxRoot);
            log.info("[FileMailbox] 已启用, nodeId={}, root={}", this.nodeId, mailboxRoot);
        } catch (IOException e) {
            this.enabled = false;
            log.error("[FileMailbox] 创建邮箱根目录失败: root={}, reason={}",
                    mailboxRoot, e.getClass().getSimpleName());
        }
    }

    /** 简化版启用 — 使用默认 nodeId */
    public void enable() {
        enable("local");
    }

    /** 禁用文件邮箱后端 */
    public void disable() {
        this.enabled = false;
        stopAllWatchers();
        log.info("[FileMailbox] 已禁用");
    }

    public boolean isEnabled() {
        return enabled;
    }

    // ════════════════════════════════════════════════════════════════
    //  核心操作 — 投递 / 读取
    // ════════════════════════════════════════════════════════════════

    /**
     * 投递旧 MailMessage 到文件系统。
     * <p>
     * 步骤：
     * <ol>
     *   <li>在收件人的 inbox 目录下创建 .tmp 文件</li>
     *   <li>写入消息 JSON 内容</li>
     *   <li>{@code Files.move(.tmp → .msg, ATOMIC_MOVE)} 原子重命名</li>
     * </ol>
     * 如果收件人是本 JVM 内的 Agent，消息同时投递到内存队列。
     *
     * @param receiverId 收件人 Agent ID
     * @param message    邮件消息
     */
    @Deprecated
    public void deliverToFs(String receiverId, MailMessage message) {
        throw new IllegalStateException("FILE_MAILBOX_CANONICAL_REQUIRED");
    }

    /**
     * Writes an already-admitted canonical envelope to the cross-process
     * transport.  The caller must first persist and authorize the envelope in
     * AgentMessageService; this low-level backend deliberately has no
     * authorization or domain interpretation of its own.
     *
     * <p>The receiver directory and filename are hashes, so an externally
     * supplied identifier can never become a path component.  The filename is
     * deterministic, making concurrent writers idempotent.</p>
     */
    public CanonicalWriteResult writeCanonicalEnvelope(String receiverId, String messageId, String canonicalJson) {
        if (!enabled) return CanonicalWriteResult.rejected("FILE_MAILBOX_DISABLED");
        if (!isSafeTransportId(receiverId) || !isSafeTransportId(messageId)) {
            return CanonicalWriteResult.rejected("FILE_MAILBOX_ID_INVALID");
        }
        if (canonicalJson == null || canonicalJson.isBlank()) {
            return CanonicalWriteResult.rejected("FILE_MAILBOX_ENVELOPE_REQUIRED");
        }

        Path inboxDir = canonicalInboxPath(receiverId);
        Path msgFile = inboxDir.resolve(hash(messageId) + CANONICAL_MSG_SUFFIX);
        Path tmpFile = inboxDir.resolve(msgFile.getFileName() + "." + UUID.randomUUID() + TMP_SUFFIX);
        try {
            Files.createDirectories(inboxDir);
            Files.writeString(tmpFile, canonicalJson, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                Files.move(tmpFile, msgFile, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmpFile, msgFile);
            } catch (FileAlreadyExistsException duplicate) {
                return compareCanonicalFile(msgFile, canonicalJson);
            }
            log.debug("[FileMailbox] canonical envelope published: messageId={}, receiverHash={}",
                    messageId, hash(receiverId));
            return CanonicalWriteResult.written();
        } catch (FileAlreadyExistsException duplicate) {
            return compareCanonicalFile(msgFile, canonicalJson);
        } catch (IOException failure) {
            try { Files.deleteIfExists(tmpFile); } catch (IOException ignored) { }
            log.warn("[FileMailbox] canonical publish failed: receiverHash={}, reason={}",
                    hash(receiverId), failure.getClass().getSimpleName());
            return CanonicalWriteResult.rejected("FILE_MAILBOX_WRITE_FAILED");
        }
    }

    /** Reads canonical envelopes without deleting them; a consumer must ack. */
    public List<CanonicalFile> readCanonicalEnvelopes(String receiverId) {
        if (!enabled || !isSafeTransportId(receiverId)) return List.of();
        Path inboxDir = canonicalInboxPath(receiverId);
        if (!Files.exists(inboxDir)) return List.of();
        List<CanonicalFile> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(inboxDir)) {
            stream.filter(path -> path.getFileName().toString().endsWith(CANONICAL_MSG_SUFFIX))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .forEach(path -> {
                        try {
                            result.add(new CanonicalFile(path,
                                    Files.readString(path, StandardCharsets.UTF_8)));
                        } catch (IOException failure) {
                            log.warn("[FileMailbox] canonical read failed: receiverHash={}, reason={}",
                                    hash(receiverId), failure.getClass().getSimpleName());
                        }
                    });
        } catch (IOException failure) {
            log.warn("[FileMailbox] canonical inbox listing failed: receiverHash={}, reason={}",
                    hash(receiverId), failure.getClass().getSimpleName());
        }
        return List.copyOf(result);
    }

    /** Acknowledges one deterministic canonical file after durable claim. */
    public boolean ackCanonicalEnvelope(String receiverId, String messageId) {
        if (!enabled || !isSafeTransportId(receiverId) || !isSafeTransportId(messageId)) {
            return false;
        }
        try {
            return Files.deleteIfExists(canonicalInboxPath(receiverId)
                    .resolve(hash(messageId) + CANONICAL_MSG_SUFFIX));
        } catch (IOException failure) {
            log.warn("[FileMailbox] canonical ack failed: receiverHash={}, reason={}",
                    hash(receiverId), failure.getClass().getSimpleName());
            return false;
        }
    }

    private CanonicalWriteResult compareCanonicalFile(Path msgFile, String canonicalJson) {
        try {
            String existing = Files.readString(msgFile, StandardCharsets.UTF_8);
            return existing.equals(canonicalJson)
                    ? CanonicalWriteResult.duplicate()
                    : CanonicalWriteResult.rejected("FILE_MAILBOX_MESSAGE_CONFLICT");
        } catch (IOException failure) {
            return CanonicalWriteResult.rejected("FILE_MAILBOX_DUPLICATE_READ_FAILED");
        }
    }

    /**
     * 读取收件人 inbox 中的所有消息 — 非阻塞。
     * <p>
     * 读取后删除文件，防止重复消费。
     *
     * @param receiverId 收件人 Agent ID
     * @return 读取到的消息列表（按时间戳排序），如果没有返回空列表
     */
    @Deprecated
    public List<MailMessage> readFromFs(String receiverId) {
        throw new IllegalStateException("FILE_MAILBOX_CANONICAL_REQUIRED");
    }

    // ════════════════════════════════════════════════════════════════
    //  WatchService — 监听文件系统变化，自动投递到内存邮箱
    // ════════════════════════════════════════════════════════════════

    /**
     * 启动 WatchService 监听 — 当文件系统中有新消息时，自动投递到内存邮箱。
     * <p>
     * 使用虚拟线程执行监听循环，不消耗 OS 线程。
     *
     * @param agentId  Agent ID
     * @param mailbox  对应的内存邮箱
     */
    @Deprecated
    public void startWatching(String agentId, AgentMailbox mailbox) {
        throw new IllegalStateException("FILE_MAILBOX_CANONICAL_WATCH_REQUIRED");
    }

    /**
     * 停止指定 Agent 的文件监听。
     */
    public void stopWatching(String agentId) {
        Thread watcher = watchers.remove(agentId);
        if (watcher != null) {
            watcher.interrupt();
            log.info("[FileMailbox] 停止文件监听: agentId={}", agentId);
        }
    }

    /**
     * 停止所有文件监听。
     */
    public void stopAllWatchers() {
        for (String agentId : new ArrayList<>(watchers.keySet())) {
            stopWatching(agentId);
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  消息序列化 / 反序列化
    // ════════════════════════════════════════════════════════════════

    /**
     * 序列化 MailMessage 为 JSON 字符串。
     * <p>
     * 格式：
     * <pre>{@code
     * {
     *   "messageId": "uuid",
     *   "senderId": "Architect_01",
     *   "receiverId": "Coder_02",
     *   "type": "TASK_ASSIGN",
     *   "payload": "请实现登录功能",
     *   "timestamp": 1234567890,
     *   "traceId": "trace-xxx",
     *   "priority": "NORMAL",
     *   "sourceNode": "node_1"
     * }
     * }</pre>
     */
    String serializeMessage(MailMessage msg) {
        return String.format(
                "{\"messageId\":\"%s\",\"senderId\":\"%s\",\"receiverId\":\"%s\","
                        + "\"type\":\"%s\",\"payload\":%s,"
                        + "\"timestamp\":%d,\"traceId\":\"%s\",\"priority\":\"%s\","
                        + "\"sourceNode\":\"%s\"}",
                escape(msg.getMessageId()),
                escape(msg.getSenderId()),
                escape(msg.getReceiverId()),
                msg.getType().name(),
                payloadToJson(msg.getPayload()),
                msg.getTimestamp(),
                escape(msg.getTraceId()),
                msg.getPriority().name(),
                escape(nodeId)
        );
    }

    /**
     * 反序列化 JSON 字符串为 MailMessage。
     */
    MailMessage deserializeMessage(String json) {
        try {
            String messageId = extractJsonField(json, "messageId");
            String senderId = extractJsonField(json, "senderId");
            String receiverId = extractJsonField(json, "receiverId");
            String typeStr = extractJsonField(json, "type");
            String payloadStr = extractJsonFieldRaw(json, "payload");
            String traceId = extractJsonField(json, "traceId");
            String priorityStr = extractJsonField(json, "priority");

            MailMessage.MessageType type = MailMessage.MessageType.valueOf(typeStr);
            MailMessage.Priority priority = MailMessage.Priority.valueOf(priorityStr);

            // 去除 payload 的引号（如果是字符串）
            Object payload = payloadStr;
            if (payloadStr != null && payloadStr.startsWith("\"") && payloadStr.endsWith("\"")) {
                payload = payloadStr.substring(1, payloadStr.length() - 1)
                        .replace("\\\"", "\"")
                        .replace("\\\\", "\\");
            }

            MailMessage msg = new MailMessage(senderId, receiverId, type, payload, priority);
            return msg;

        } catch (Exception e) {
            log.error("[FileMailbox] 反序列化消息失败: {} ({})", 
                    json.length() > 100 ? json.substring(0, 100) + "..." : json, 
                    e.getMessage());
            return null;
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  辅助方法
    // ════════════════════════════════════════════════════════════════

    /** 获取邮箱根目录 */
    public String getMailboxRoot() {
        return mailboxRoot.toString();
    }

    /** 获取当前节点 ID */
    public String getNodeId() {
        return nodeId;
    }

    /**
     * 获取指定 Agent 的 inbox 路径。
     */
    public Path getInboxPath(String agentId) {
        return legacyInboxPath(agentId);
    }

    private Path legacyInboxPath(String receiverId) {
        validatePathId(receiverId);
        return mailboxRoot.resolve(receiverId).resolve("inbox").normalize();
    }

    private Path canonicalInboxPath(String receiverId) {
        return mailboxRoot.resolve(CANONICAL_ROOT).resolve(hash(receiverId)).resolve("inbox");
    }

    private static void validatePathId(String value) {
        if (!isSafeTransportId(value)) throw new IllegalArgumentException("FILE_MAILBOX_ID_INVALID");
    }

    private static boolean isSafeTransportId(String value) {
        return value != null && value.length() <= 128
                && value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    public record CanonicalFile(Path path, String payload) {
        public CanonicalFile {
            path = Objects.requireNonNull(path, "canonical file path must not be null");
            payload = Objects.requireNonNull(payload, "canonical file payload must not be null");
        }
    }

    public record CanonicalWriteResult(Status status, String reasonCode) {
        public CanonicalWriteResult {
            status = Objects.requireNonNull(status);
            reasonCode = Objects.requireNonNull(reasonCode);
        }

        static CanonicalWriteResult written() {
            return new CanonicalWriteResult(Status.WRITTEN, "FILE_MAILBOX_PUBLISHED");
        }

        static CanonicalWriteResult duplicate() {
            return new CanonicalWriteResult(Status.DUPLICATE, "FILE_MAILBOX_IDEMPOTENT");
        }

        static CanonicalWriteResult rejected(String reasonCode) {
            return new CanonicalWriteResult(Status.REJECTED, reasonCode);
        }
    }

    public enum Status { WRITTEN, DUPLICATE, REJECTED }

    /**
     * Legacy bulk cleanup is deliberately disabled.
     *
     * <p>A bulk delete has no message id, canonical scope, durable consume
     * claim, or evidence reference.  Canonical consumers must claim and ack
     * one envelope at a time through {@link #ackCanonicalEnvelope(String,
     * String)}.  Keeping this source-compatible method as a hard refusal
     * prevents old shutdown/cleanup callers from deleting messages outside
     * the canonical event ledger.</p>
     */
    @Deprecated
    public int clearInbox(String agentId) {
        throw new IllegalStateException("FILE_MAILBOX_CANONICAL_CLEAR_REQUIRED");
    }

    /**
     * 获取指定 Agent inbox 中的消息数量。
     */
    public int getInboxSize(String agentId) {
        Path inboxDir = getInboxPath(agentId);
        if (!Files.exists(inboxDir)) return 0;

        try (Stream<Path> stream = Files.list(inboxDir)) {
            return (int) stream.filter(p -> p.toString().endsWith(MSG_SUFFIX)).count();
        } catch (IOException e) {
            return 0;
        }
    }

    // ── JSON 辅助 ──

    private static String payloadToJson(Object payload) {
        if (payload == null) return "null";
        String s = payload.toString();
        return "\"" + escape(s) + "\"";
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    /**
     * 提取 JSON 字段值（字符串类型字段，带引号）。
     */
    private static String extractJsonField(String json, String field) {
        String pattern = "\"" + field + "\":\"";
        int start = json.indexOf(pattern);
        if (start < 0) return "";
        start += pattern.length();
        int end = start;
        boolean escaped = false;
        while (end < json.length()) {
            char c = json.charAt(end);
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '"') {
                break;
            }
            end++;
        }
        return json.substring(start, end)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t");
    }

    /**
     * 提取 JSON 字段原始值（可能是字符串、数字、null 等）。
     */
    private static String extractJsonFieldRaw(String json, String field) {
        String pattern = "\"" + field + "\":";
        int start = json.indexOf(pattern);
        if (start < 0) return null;
        start += pattern.length();

        // 跳过空白
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        if (start >= json.length()) return null;

        char first = json.charAt(start);
        if (first == '"') {
            // 字符串值
            int end = start + 1;
            boolean escaped = false;
            while (end < json.length()) {
                char c = json.charAt(end);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    break;
                }
                end++;
            }
            return json.substring(start, end + 1);
        } else {
            // 非字符串值（数字、true、false、null）
            int end = start;
            while (end < json.length() && json.charAt(end) != ',' && json.charAt(end) != '}') {
                end++;
            }
            return json.substring(start, end).trim();
        }
    }
}
