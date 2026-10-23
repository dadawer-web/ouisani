package com.ouisani.aios.vfs;

import com.ouisani.aios.core.VfsNode;
import com.ouisani.aios.core.action.GovernedExecutionToken;
import io.javalin.websocket.WsContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * WebSocket 节点 — AIOS 的双向持久连接设备。
 * <p>
 * 提供 Agent 与外部 WebSocket 服务的双向通信通道。
 * Agent 通过 write 发送消息，通过 read 接收消息。
 * 当 WebSocket 断开时，写入数据缓冲到 sendQueue，等待重连后发送。
 *
 * <h3>OS 类比</h3>
 * 类比 Linux 的 {@code /dev/tcp} 持久连接 —
 * 通过文件描述符进行全双工的流式 I/O。
 */
public non-sealed class WebSocketNode implements VfsNode {

    private static final Logger log = LoggerFactory.getLogger(WebSocketNode.class);

    private final String path;
    private final LinkedBlockingQueue<String> sendQueue;
    private final LinkedBlockingQueue<String> recvQueue;
    private volatile WsContext wsContext;
    private final AtomicLong totalSent = new AtomicLong(0);
    private final AtomicLong totalReceived = new AtomicLong(0);
    private int ownerUid;
    private int permissions;

    public WebSocketNode(String path) {
        this(path, 256, 0, 0644);
    }

    public WebSocketNode(String path, int capacity, int ownerUid, int permissions) {
        this.path = path;
        this.sendQueue = new LinkedBlockingQueue<>(capacity);
        this.recvQueue = new LinkedBlockingQueue<>(capacity);
        this.ownerUid = ownerUid;
        this.permissions = permissions;
        log.info("[WebSocketNode] Created: path={}, capacity={}", path, capacity);
    }

    public void attachWsContext(WsContext ctx) {
        this.wsContext = ctx;
        log.info("[WebSocketNode] WS context attached: path={}, sessionId={}", path, ctx.sessionId());
    }

    public void detachWsContext() {
        this.wsContext = null;
        log.info("[WebSocketNode] WS context detached: path={}", path);
    }

    public void onWsMessage(String message) {
        try {
            recvQueue.put(message);
            totalReceived.incrementAndGet();
            log.debug("[WebSocketNode] WS→Agent: path={}, dataLen={}", path, message.length());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[WebSocketNode] recvQueue put interrupted: path={}", path);
        }
    }

    @Override
    public VfsNodeType nodeType() {
        return VfsNodeType.WEBHOOK;
    }

    @Override
    public String path() {
        return path;
    }

    @Override
    public int ownerUid() {
        return ownerUid;
    }

    @Override
    public void setOwnerUid(int uid) {
        this.ownerUid = uid;
    }

    @Override
    public int permissions() {
        return permissions;
    }

    @Override
    public void setPermissions(int perm) {
        this.permissions = perm;
    }

    @Override
    public String read() {
        try {
            String data = recvQueue.take();
            log.debug("[WebSocketNode] Agent←recv: path={}, dataLen={}", path, data.length());
            return data;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[WebSocketNode] read interrupted: path={}", path);
            return "";
        }
    }

    @Override
    @Deprecated
    public boolean write(String data) {
        log.warn("[WebSocketNode] reason=governance_context_required operation=write path={}", path);
        return false;
    }

    /**
     * Send one frame only while a governed action is active.  Disconnected
     * frames are deliberately not queued for later replay: a reconnect is a
     * new transport state and cannot reuse an old authorization decision.
     */
    public boolean writeGoverned(String data, GovernedExecutionToken token) {
        if (token == null || !token.consume()) {
            log.warn("[WebSocketNode] reason=governed_token_missing_or_reused operation=write path={}", path);
            return false;
        }
        return writeAfterGovernance(data);
    }

    private boolean writeAfterGovernance(String data) {
        if (data == null || wsContext == null) {
            log.warn("[WebSocketNode] reason=websocket_disconnected operation=write path={}", path);
            return false;
        }
        if (wsContext != null) {
            try {
                wsContext.send(data);
                totalSent.incrementAndGet();
                log.debug("[WebSocketNode] Agent→WS direct: path={}, dataLen={}", path, data.length());
                return true;
            } catch (Exception e) {
                log.warn("[WebSocketNode] reason=websocket_send_failed operation=write path={}", path);
                return false;
            }
        }
        return false;
    }

    private void drainSendQueue() {
        log.warn("[WebSocketNode] reason=governance_context_required operation=drain_send_queue path={}", path);
    }

    public String pollRecv() {
        String data = recvQueue.poll();
        if (data != null) totalReceived.incrementAndGet();
        return data;
    }

    public int recvQueueSize() {
        return recvQueue.size();
    }

    public int sendQueueSize() {
        return sendQueue.size();
    }

    public boolean isWsConnected() {
        return wsContext != null;
    }

    public long totalSent() {
        return totalSent.get();
    }

    public long totalReceived() {
        return totalReceived.get();
    }

    @Override
    public String toString() {
        return "WebSocketNode{path='%s', ws=%s, recvQ=%d, sendQ=%d, sent=%d, recv=%d}"
                .formatted(path, isWsConnected(), recvQueue.size(), sendQueue.size(),
                        totalSent.get(), totalReceived.get());
    }
}
