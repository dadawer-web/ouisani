package com.ouisani.aios.core.action;

import com.ouisani.aios.core.sandbox.BackendBase;
import com.ouisani.aios.core.sandbox.ExecOptions;
import com.ouisani.aios.core.sandbox.ExecResult;
import com.ouisani.aios.core.sandbox.LocalBackend;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * File/VFS mutation boundary installed only after {@link ActionGate} allows
 * an action.  It delegates the real I/O to the selected backend, but refuses
 * mutations when the action has no workflow identity, no bounded target, is
 * expired, or no longer has a valid digest.
 *
 * <p>The class is package-private on purpose: callers must obtain it through
 * {@link GovernedToolExecutor}; a raw backend remains available only to the
 * legacy/low-level backend tests and non-default compatibility paths.</p>
 */
final class GovernedFileBackend implements BackendBase {

    private static final Logger log = LoggerFactory.getLogger(GovernedFileBackend.class);

    private final BackendBase delegate;
    private final ActionEnvelope action;
    private final GovernedExecutionToken token;
    private final BooleanSupplier digestStillValid;

    private GovernedFileBackend(BackendBase delegate,
                                ActionEnvelope action,
                                GovernedExecutionToken token,
                                BooleanSupplier digestStillValid) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.action = action;
        this.token = token;
        this.digestStillValid = digestStillValid;
    }

    static BackendBase afterApproval(BackendBase delegate,
                                     ActionEnvelope action,
                                     BooleanSupplier digestStillValid) {
        return new GovernedFileBackend(delegate, action, null, digestStillValid);
    }

    static BackendBase afterApproval(BackendBase delegate,
                                     ActionEnvelope action,
                                     GovernedExecutionToken token,
                                     BooleanSupplier digestStillValid) {
        return new GovernedFileBackend(delegate, action, token, digestStillValid);
    }

    @Override
    public boolean isGoverned() {
        return true;
    }

    @Override
    public boolean write_file(String path, String content) {
        if (!mutationAllowed("file_write", path)) return false;
        if (delegate instanceof LocalBackend local) {
            return local.write_file_governed(path, content, action, token, digestStillValid);
        }
        // A governed wrapper cannot make an unknown backend safe by calling
        // its raw mutation primitive. Add a backend-specific governed leaf
        // before enabling another implementation.
        log.warn("[GovernedFileBackend] reason=unsupported_governed_file_backend operation=file_write");
        return false;
    }

    @Override
    public String read_file(String path) {
        return delegate.read_file(path);
    }

    @Override
    public ExecResult exec_shell(String command, ExecOptions options) {
        String reason = executionDenial(command);
        if (reason != null) {
            log.warn("[GovernedFileBackend] reason={} operation=exec_shell", reason);
            return ExecResult.error("governed_shell_denied");
        }
        if (delegate instanceof LocalBackend local) {
            return local.exec_shell_governed(command, options, action, token, digestStillValid);
        }
        if (!token.consume()) {
            log.warn("[GovernedFileBackend] reason=governance_token_reused operation=exec_shell");
            return ExecResult.error("governed_shell_denied");
        }
        return delegate.exec_shell(command, options);
    }

    @Override
    public String join_path(String base, String... child) {
        return delegate.join_path(base, child);
    }

    @Override
    public boolean file_exists(String path) {
        return delegate.file_exists(path);
    }

    @Override
    public List<String> list_dir(String dirPath) {
        return delegate.list_dir(dirPath);
    }

    @Override
    public boolean delete_path(String path) {
        if (!mutationAllowed("file_delete", path)) return false;
        if (delegate instanceof LocalBackend local) {
            return local.delete_path_governed(path, action, token, digestStillValid);
        }
        log.warn("[GovernedFileBackend] reason=unsupported_governed_file_backend operation=file_delete");
        return false;
    }

    @Override
    public String backendName() {
        return "governed:" + delegate.backendName();
    }

    private boolean mutationAllowed(String operation, String path) {
        String reason = denialReason(path);
        if (reason == null) return true;
        // Do not include paths, parameters, or exception text in the log.
        log.warn("[GovernedFileBackend] reason={} operation={}", reason, operation);
        return false;
    }

    private String executionDenial(String command) {
        if (action == null) return "missing_action_envelope";
        if (token == null) return "governance_token_required";
        if (!token.matches(action)) return "governance_token_mismatch";
        if (action.agentId() == null || action.agentId().isBlank()) {
            return "missing_agent_identity";
        }
        if (action.workflowId() == null || action.workflowId().isBlank()) {
            return "missing_workflow_identity";
        }
        if (action.isExpired(System.currentTimeMillis())) return "action_expired";
        if (command == null || command.isBlank()) return "missing_shell_command";
        if (digestStillValid == null || !safeDigestCheck()) return "action_digest_invalid";
        return null;
    }

    private String denialReason(String path) {
        if (action == null) return "missing_action_envelope";
        if (action.agentId() == null || action.agentId().isBlank()) {
            return "missing_agent_identity";
        }
        if (action.workflowId() == null || action.workflowId().isBlank()) {
            return "missing_workflow_identity";
        }
        if (action.isReadOnlyAction()) return "read_only_action_mutation";
        if (action.isExpired(System.currentTimeMillis())) return "action_expired";
        if (digestStillValid == null || !safeDigestCheck()) return "action_digest_invalid";
        if (path == null || path.isBlank()) return "missing_file_target";
        if (action.target() == null || action.target().isBlank()) {
            return "missing_file_target_scope";
        }
        return withinTarget(path, action.target()) ? null : "file_target_out_of_scope";
    }

    private boolean safeDigestCheck() {
        try {
            return digestStillValid.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean withinTarget(String candidate, String target) {
        String requested = normalizePath(candidate);
        String scope = normalizePath(target);
        return requested.equals(scope) || requested.startsWith(scope.endsWith("/") ? scope : scope + "/");
    }

    private static String normalizePath(String value) {
        String normalized = value.trim().replace('\\', '/');
        while (normalized.contains("//")) normalized = normalized.replace("//", "/");
        if (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
