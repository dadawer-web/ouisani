package com.ouisani.aios.core.permission;

import com.google.gson.JsonParser;
import com.ouisani.aios.core.network.EventBus;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ToolPermissionChannel 单元测试 — 验证 CompletableFuture 审批 + 三态 + fail-closed。
 * <p>
 * 关键不变式：无 EventBus 订阅者、未知响应、异常、超时和中断均不得放行危险动作。
 */
class ToolPermissionChannelTest {

    /** 轮询等待条件成立（避免引入 Awaitility 依赖）。 */
    private static void waitFor(java.util.function.Supplier<Boolean> cond, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.get()) return;
            Thread.sleep(20);
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  无订阅者 → DENY
    //════════════════════════════════════════════════════════════════

    @Test
    void requestApproval_noSubscriber_returnsDeny() {
        // 前置：确保本通道无残留订阅者（其他测试可能泄漏）
        assertEquals(0, EventBus.instance().subscriberCount(ToolPermissionChannel.CHANNEL),
                "测试前置：审批通道不应有订阅者");
        ToolPermissionChannel.ApprovalResponse resp = ToolPermissionChannel.requestApproval(
                "agent1", "send_message", "#general", "test");
        assertEquals(ToolPermissionChannel.ApprovalResponse.DENY, resp,
                "无订阅者时危险动作必须 DENY");
    }

    // ════════════════════════════════════════════════════════════════
    //  有订阅者 → respond 决定结果
    //════════════════════════════════════════════════════════════════

    @Test
    void requestApproval_withSubscriber_respondAlwaysTarget_returnsAlwaysTarget() throws Exception {
        AtomicReference<String> capturedId = new AtomicReference<>();
        Consumer<String> handler = payload -> {
            try {
                capturedId.set(JsonParser.parseString(payload).getAsJsonObject().get("requestId").getAsString());
            } catch (Exception ignored) {}
        };
        EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
        try {
            CompletableFuture<ToolPermissionChannel.ApprovalResponse> result = CompletableFuture.supplyAsync(() ->
                    ToolPermissionChannel.requestApproval("agent1", "send_message", "#general", "test"));
            waitFor(() -> capturedId.get() != null, 2000);
            assertNotNull(capturedId.get(), "handler 应捕获 requestId");

            boolean ok = ToolPermissionChannel.respond(capturedId.get(),
                    ToolPermissionChannel.ApprovalResponse.ALWAYS_TARGET);
            assertTrue(ok, "respond 应成功命中 pending future");

            assertEquals(ToolPermissionChannel.ApprovalResponse.ALWAYS_TARGET,
                    result.get(3, TimeUnit.SECONDS));
        } finally {
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
        }
    }

    @Test
    void requestApproval_withSubscriber_respondDeny_returnsDeny() throws Exception {
        AtomicReference<String> capturedId = new AtomicReference<>();
        Consumer<String> handler = payload -> {
            try {
                capturedId.set(JsonParser.parseString(payload).getAsJsonObject().get("requestId").getAsString());
            } catch (Exception ignored) {}
        };
        EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
        try {
            CompletableFuture<ToolPermissionChannel.ApprovalResponse> result = CompletableFuture.supplyAsync(() ->
                    ToolPermissionChannel.requestApproval("agent1", "bash", null, "dangerous"));
            waitFor(() -> capturedId.get() != null, 2000);

            ToolPermissionChannel.respond(capturedId.get(), ToolPermissionChannel.ApprovalResponse.DENY);
            assertEquals(ToolPermissionChannel.ApprovalResponse.DENY, result.get(3, TimeUnit.SECONDS));
        } finally {
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
        }
    }

    @Test
    void requestApproval_withSubscriber_respondAllowOnce_returnsAllowOnce() throws Exception {
        AtomicReference<String> capturedId = new AtomicReference<>();
        Consumer<String> handler = payload -> capturedId.set(
                JsonParser.parseString(payload).getAsJsonObject().get("requestId").getAsString());
        EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
        try {
            CompletableFuture<ToolPermissionChannel.ApprovalResponse> result = CompletableFuture.supplyAsync(() ->
                    ToolPermissionChannel.requestApproval("agent1", "file_write", "/a/b", "test"));
            waitFor(() -> capturedId.get() != null, 2000);

            ToolPermissionChannel.respond(capturedId.get(), ToolPermissionChannel.ApprovalResponse.ALLOW_ONCE);
            assertEquals(ToolPermissionChannel.ApprovalResponse.ALLOW_ONCE, result.get(3, TimeUnit.SECONDS));
        } finally {
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
        }
    }

    @Test
    void requestApproval_withSubscriber_unknownOrEmptyResponse_returnsDeny() throws Exception {
        AtomicReference<String> capturedId = new AtomicReference<>();
        Consumer<String> handler = payload -> capturedId.set(
                JsonParser.parseString(payload).getAsJsonObject().get("requestId").getAsString());
        EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
        try {
            CompletableFuture<ToolPermissionChannel.ApprovalResponse> unknownResult =
                    CompletableFuture.supplyAsync(() -> ToolPermissionChannel.requestApproval(
                            "agent1", "bash", "/sensitive-target", "do not log this", 0,
                            java.util.List.of(), false, 2));
            waitFor(() -> capturedId.get() != null, 2000);
            ToolPermissionChannel.ApprovalResponse unknown =
                    ToolPermissionChannel.ApprovalResponse.safeValueOf("garbage");
            assertEquals(ToolPermissionChannel.ApprovalResponse.DENY, unknown);
            assertTrue(ToolPermissionChannel.respond(capturedId.get(), unknown));
            assertEquals(ToolPermissionChannel.ApprovalResponse.DENY,
                    unknownResult.get(3, TimeUnit.SECONDS));

            capturedId.set(null);
            CompletableFuture<ToolPermissionChannel.ApprovalResponse> emptyResult =
                    CompletableFuture.supplyAsync(() -> ToolPermissionChannel.requestApproval(
                            "agent1", "bash", "/sensitive-target", "do not log this", 0,
                            java.util.List.of(), false, 2));
            waitFor(() -> capturedId.get() != null, 2000);
            assertEquals(ToolPermissionChannel.ApprovalResponse.DENY,
                    ToolPermissionChannel.ApprovalResponse.safeValueOf(""));
            assertTrue(ToolPermissionChannel.respond(capturedId.get(), null));
            assertEquals(ToolPermissionChannel.ApprovalResponse.DENY,
                    emptyResult.get(3, TimeUnit.SECONDS));
        } finally {
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  超时 → DENY
    //════════════════════════════════════════════════════════════════

    @Test
    void requestApproval_withSubscriber_timeout_returnsDeny() throws Exception {
        Consumer<String> handler = payload -> {};
        EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
        try {
            // 1 秒超时，不 respond → 必须 DENY
            ToolPermissionChannel.ApprovalResponse resp = ToolPermissionChannel.requestApproval(
                    "agent1", "send_message", "#general", "test",
                    0, java.util.List.of(), false, 1);
            assertEquals(ToolPermissionChannel.ApprovalResponse.DENY, resp,
                    "超时未 respond 必须返回 DENY");
        } finally {
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
        }
    }

    @Test
    void requestApproval_publisherException_returnsDeny() {
        Consumer<String> handler = payload -> {};
        EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
        try {
            ToolPermissionChannel.ApprovalResponse resp =
                    ToolPermissionChannel.requestApprovalWithPublisherForTest(
                            "agent1", "bash", "/sensitive-target", "do not log this",
                            0, java.util.List.of(), false, 2,
                            payload -> { throw new IllegalStateException("publisher failure"); });
            assertEquals(ToolPermissionChannel.ApprovalResponse.DENY, resp,
                    "审批发布异常必须 DENY");
        } finally {
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
        }
    }

    @Test
    void requestApproval_interrupted_returnsDenyAndRestoresInterrupt() throws Exception {
        Consumer<String> handler = payload -> {};
        EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
        AtomicReference<ToolPermissionChannel.ApprovalResponse> result = new AtomicReference<>();
        Thread worker = Thread.startVirtualThread(() -> result.set(
                ToolPermissionChannel.requestApproval("agent1", "bash", "/sensitive-target",
                        "do not log this", 0, java.util.List.of(), false, 10)));
        try {
            waitFor(() -> ToolPermissionChannel.pendingCount() > 0, 2000);
            worker.interrupt();
            worker.join(3000);
            assertEquals(ToolPermissionChannel.ApprovalResponse.DENY, result.get(),
                    "审批等待中断必须 DENY");
            assertTrue(worker.isInterrupted(), "中断标记必须恢复");
        } finally {
            if (worker.isAlive()) {
                worker.interrupt();
                worker.join(3000);
            }
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  respond 边界
    //════════════════════════════════════════════════════════════════

    @Test
    void respond_unknownRequestId_returnsFalse() {
        assertFalse(ToolPermissionChannel.respond("perm_nonexistent",
                ToolPermissionChannel.ApprovalResponse.ALLOW_ONCE),
                "未知 requestId 应返回 false");
    }

    @Test
    void safeValueOf_unknownOrEmpty_returnsDeny() {
        assertEquals(ToolPermissionChannel.ApprovalResponse.DENY,
                ToolPermissionChannel.ApprovalResponse.safeValueOf("garbage"));
        assertEquals(ToolPermissionChannel.ApprovalResponse.DENY,
                ToolPermissionChannel.ApprovalResponse.safeValueOf(null));
        assertEquals(ToolPermissionChannel.ApprovalResponse.DENY,
                ToolPermissionChannel.ApprovalResponse.safeValueOf(""));
        assertEquals(ToolPermissionChannel.ApprovalResponse.ALWAYS_TARGET,
                ToolPermissionChannel.ApprovalResponse.safeValueOf("always_target"),
                "大小写不敏感应正确解析");
    }

    @Test
    void respond_withActionDigest_requiresExactDigest() throws Exception {
        AtomicReference<String> capturedId = new AtomicReference<>();
        Consumer<String> handler = payload -> capturedId.set(
                JsonParser.parseString(payload).getAsJsonObject().get("requestId").getAsString());
        EventBus.instance().subscribe(ToolPermissionChannel.CHANNEL, handler);
        try {
            String digest = "sha256:current-action";
            CompletableFuture<ToolPermissionChannel.ApprovalResponse> result =
                    CompletableFuture.supplyAsync(() -> ToolPermissionChannel.requestApproval(
                            "agent1", "file_write", "/tmp/a", "write", 0,
                            java.util.List.of(), false, digest, "workflow-1", "trace-1"));
            waitFor(() -> capturedId.get() != null, 2000);

            assertFalse(ToolPermissionChannel.respond(capturedId.get(),
                    ToolPermissionChannel.ApprovalResponse.ALLOW_ONCE, "sha256:other-action"));
            assertFalse(ToolPermissionChannel.respond(capturedId.get(),
                    ToolPermissionChannel.ApprovalResponse.ALLOW_ONCE, null));
            assertTrue(ToolPermissionChannel.respond(capturedId.get(),
                    ToolPermissionChannel.ApprovalResponse.ALLOW_ONCE, digest));
            assertEquals(ToolPermissionChannel.ApprovalResponse.ALLOW_ONCE,
                    result.get(3, TimeUnit.SECONDS));
        } finally {
            EventBus.instance().unsubscribe(ToolPermissionChannel.CHANNEL, handler);
        }
    }
}
