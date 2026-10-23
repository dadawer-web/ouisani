package com.ouisani.aios.core.memory;

import com.ouisani.aios.core.config.SemanticRegistry;
import com.ouisani.aios.core.memory.providers.MemoryProvider;
import com.ouisani.aios.core.memory.providers.TokenZramProvider;
import com.ouisani.aios.core.memory.providers.SqliteMemoryProvider;
import com.ouisani.aios.core.controlplane.application.LegacyMemoryCanonicalGateway;
import com.ouisani.aios.drivers.memory.Mem0Provider;
import com.ouisani.aios.drivers.memory.ZepProvider;
import com.ouisani.aios.core.syscall.SyscallResponse;
import com.ouisani.aios.core.syscall.schema.MemoryPayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 记忆子系统管理器 — AIOS 内核所有记忆操作的统一调度中心。
 * <p>
 * 类比 Linux 的 VFS（虚拟文件系统）统一抽象层：不同文件系统
 * （ext4, xfs, tmpfs）通过 VFS 提供统一的文件操作接口，
 * 上层代码无需关心底层实现。
 * <p>
 * MemoryManager 做同样的事情：不同的记忆后端（TokenZRAM、Mem0、Zep）
 * 通过 {@link MemoryProvider} 接口提供统一的 store/retrieve/clear 操作，
 * AIOS 内核的 syscall 层只需调用 MemoryManager，无需关心底层是
 * 本地压缩存储还是云端向量数据库。
 * <p>
 * 启动时从 VFS 语义注册表 ({@code /proc/registry}) 读取配置：
 * <pre>
 *   HKEY_LOCAL_AIOS/Memory/Provider = "TokenZRAM" | "Mem0" | "Zep"
 * </pre>
 * 默认使用 {@link TokenZramProvider}。支持运行时热切换后端。
 *
 * <h3>OS 类比</h3>
 * <table>
 *   <tr><th>Linux</th><th>AIOS MemoryManager</th><th>说明</th></tr>
 *   <tr><td>VFS</td><td>MemoryManager</td><td>统一抽象层</td></tr>
 *   <tr><td>文件系统驱动</td><td>MemoryProvider</td><td>后端实现</td></tr>
 *   <tr><td>mount</td><td>switchProvider()</td><td>切换后端</td></tr>
 * </table>
 *
 * @see MemoryProvider
 * @see TokenZramProvider
 */
public final class MemoryManager {

    private static final Logger log = LoggerFactory.getLogger(MemoryManager.class);

    private static final String REGISTRY_KEY = "HKEY_LOCAL_AIOS/Memory/Provider";

    private static final class Holder {
        static final MemoryManager INSTANCE = new MemoryManager();
    }

    public static MemoryManager getInstance() {
        return Holder.INSTANCE;
    }

    private volatile MemoryProvider currentProvider;
    /** Explicitly mounted canonical boundary for the one migrated syscall entry. */
    private volatile LegacyMemoryCanonicalGateway canonicalGateway;

    private MemoryManager() {
        initializeProvider();
    }

    /**
     * 从 VFS 语义注册表读取配置并选择对应的记忆后端。
     * 未配置时默认使用 TokenZramProvider。
     */
    private void initializeProvider() {
        String providerName = SemanticRegistry.instance().getValue(REGISTRY_KEY);
        try {
            currentProvider = providerName == null || providerName.isBlank()
                    ? new SqliteMemoryProvider()
                    : switch (providerName.trim().toLowerCase(java.util.Locale.ROOT)) {
                        case "mem0" -> new Mem0Provider();
                        case "zep" -> new ZepProvider();
                        case "tokenzram", "token-zram" -> new TokenZramProvider();
                        case "sqlite", "local", "persistent" -> new SqliteMemoryProvider();
                        default -> {
                            log.warn("[Memory Subsystem] 未知 Provider '{}'，使用 SQLite", providerName);
                            yield new SqliteMemoryProvider();
                        }
                    };
        } catch (Exception e) {
            log.error("[Memory Subsystem] SQLite 初始化失败，降级到 TokenZRAM: {}", e.getMessage());
            currentProvider = new TokenZramProvider();
        }

        log.info("[Memory Subsystem] 统一内存 Provider 已初始化。当前后端: {}",
                currentProvider.providerName());
        System.out.println("[Memory Subsystem] 统一内存 Provider 已初始化。当前后端: "
                + currentProvider.providerName() + ".");
    }

    /**
     * 获取当前活跃的记忆后端。
     */
    public MemoryProvider currentProvider() {
        return currentProvider;
    }

    /**
     * 运行时切换记忆后端 — 无需重启内核即可热替换。
     *
     * @param provider 新的记忆后端
     */
    public void switchProvider(MemoryProvider provider) {
        MemoryProvider old = this.currentProvider;
        this.currentProvider = provider;
        log.info("[Memory Subsystem] Provider 已切换: {} → {}", old.providerName(), provider.providerName());
        System.out.println("[Memory Subsystem] Provider 已切换: " + old.providerName()
                + " → " + provider.providerName());
    }

    /**
     * Mount the canonical application boundary for the agent-scoped syscall.
     * This is an explicit server-composition hook, not a new global provider
     * lookup.  A mounted gateway never falls back to the old provider when it
     * rejects a request.
     */
    public synchronized void configureCanonicalGateway(LegacyMemoryCanonicalGateway gateway) {
        this.canonicalGateway = java.util.Objects.requireNonNull(gateway,
                "canonical memory gateway must not be null");

        // AiosShell configures the legacy AppManager before SyscallServer
        // mounts this composition.  Retire that unscoped projection at the
        // canonical boundary; otherwise MemoryViewerRoutes could keep using
        // it after the governed gateway had already been installed.  This
        // only clears an in-process reference and never deletes provider data.
        if (VersionedMemoryStore.getPrimaryStore() != null) {
            VersionedMemoryStore.setPrimaryStore(null);
            log.warn("[Memory Subsystem] canonical gateway mounted; legacy primary store projection retired "
                    + "(reason=CANONICAL_SCOPE_REQUIRED)");
        }
    }

    /** True when the server composition has installed the governed memory boundary. */
    public boolean isCanonicalGatewayMounted() {
        return canonicalGateway != null;
    }

    /** Clear the current gateway for an isolated test/bootstrap boundary. */
    public void clearCanonicalGateway() {
        this.canonicalGateway = null;
    }

    /** Clear only the gateway owned by the supplied composition. */
    public void clearCanonicalGateway(LegacyMemoryCanonicalGateway gateway) {
        if (gateway != null && this.canonicalGateway == gateway) this.canonicalGateway = null;
    }

    /**
     * 处理记忆系统调用 — 将 MemoryPayload 路由到当前后端的对应方法。
     *
     * @param payload 记忆系统调用的类型化载荷
     * @return 系统调用响应
     */
    public SyscallResponse processMemorySyscall(MemoryPayload payload) {
        if (payload == null) {
            return SyscallResponse.fail("MemoryPayload must not be null");
        }

        LegacyMemoryCanonicalGateway gateway = canonicalGateway;
        if (gateway != null) {
            return gateway.execute(payload);
        }

        String operation = payload.operation();
        log.info("[MemoryManager] 正在处理 Syscall: operation='{}', provider='{}'",
                operation, currentProvider.providerName());

        return switch (operation) {
            case "store" -> {
                boolean ok = currentProvider.store("default", payload.memoryContent());
                yield ok
                        ? SyscallResponse.ok("Memory stored via " + currentProvider.providerName())
                        : SyscallResponse.fail("Memory store failed via " + currentProvider.providerName());
            }
            case "retrieve" -> {
                String result = currentProvider.retrieve("default", payload.query());
                yield SyscallResponse.ok(result);
            }
            case "delete" -> {
                currentProvider.clear("default");
                yield SyscallResponse.ok("Memory cleared via " + currentProvider.providerName());
            }
            default -> SyscallResponse.fail("Unknown memory operation: " + operation);
        };
    }

    /**
     * 处理带 Agent 身份的记忆系统调用 — 支持多 Agent 隔离存储。
     */
    public SyscallResponse processMemorySyscall(String agentId, MemoryPayload payload) {
        if (payload == null) {
            return SyscallResponse.fail("MemoryPayload must not be null");
        }

        LegacyMemoryCanonicalGateway gateway = canonicalGateway;
        if (gateway != null) {
            return gateway.execute(agentId, payload);
        }

        String operation = payload.operation();
        log.info("[MemoryManager] 正在处理 Syscall: agent='{}', operation='{}', provider='{}'",
                agentId, operation, currentProvider.providerName());

        return switch (operation) {
            case "store" -> {
                boolean ok = currentProvider.store(agentId, payload.memoryContent());
                yield ok
                        ? SyscallResponse.ok("Memory stored via " + currentProvider.providerName())
                        : SyscallResponse.fail("Memory store failed via " + currentProvider.providerName());
            }
            case "retrieve" -> {
                String result = currentProvider.retrieve(agentId, payload.query());
                yield SyscallResponse.ok(result);
            }
            case "delete" -> {
                currentProvider.clear(agentId);
                yield SyscallResponse.ok("Memory cleared via " + currentProvider.providerName());
            }
            default -> SyscallResponse.fail("Unknown memory operation: " + operation);
        };
    }
}
