package com.ouisani.aios.core.persistence.sqlite;

import java.util.List;

/** v24 durable, one-shot lease facts issued after explicit Resume authorization. */
public final class RunResumeLeaseMigrations {

    private RunResumeLeaseMigrations() {
    }

    public static List<SqliteMigration> all() {
        return List.of(new SqliteMigration(24, "run_resume_leases", List.of(
                """
                CREATE TABLE run_resume_leases (
                    resume_lease_id TEXT PRIMARY KEY NOT NULL,
                    authorization_id TEXT NOT NULL,
                    organization_id TEXT NOT NULL,
                    run_id TEXT NOT NULL,
                    checkpoint_id TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    previous_agent_instance_id TEXT NOT NULL,
                    previous_assignment_lease_id TEXT NOT NULL,
                    agent_instance_id TEXT NOT NULL,
                    assignment_lease_id TEXT NOT NULL,
                    assignment_id TEXT NOT NULL,
                    agent_profile_id TEXT NOT NULL,
                    executor_id TEXT NOT NULL,
                    role_id TEXT NOT NULL,
                    capability TEXT NOT NULL,
                    resource_space_id TEXT NOT NULL,
                    policy_set_id TEXT NOT NULL,
                    policy_version INTEGER NOT NULL CHECK (policy_version >= 1),
                    delegation_id TEXT NOT NULL,
                    approval_id TEXT NOT NULL,
                    action_digest TEXT NOT NULL,
                    issued_at INTEGER NOT NULL CHECK (issued_at >= 0),
                    expires_at INTEGER NOT NULL CHECK (expires_at > issued_at),
                    status TEXT NOT NULL CHECK (status IN ('ISSUED', 'CONSUMED',
                                                           'REVOKED', 'EXPIRED')),
                    checksum TEXT NOT NULL,
                    UNIQUE (authorization_id),
                    UNIQUE (assignment_lease_id),
                    UNIQUE (agent_instance_id),
                    FOREIGN KEY (authorization_id)
                        REFERENCES run_resume_authorizations(authorization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (organization_id) REFERENCES organizations(organization_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (run_id, node_id) REFERENCES run_nodes(run_id, node_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (agent_instance_id) REFERENCES agent_instances(agent_instance_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (assignment_id) REFERENCES executor_assignments(assignment_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (resource_space_id) REFERENCES resource_spaces(resource_space_id)
                        ON DELETE RESTRICT,
                    FOREIGN KEY (delegation_id) REFERENCES delegation_leases(delegation_id)
                        ON DELETE RESTRICT
                )
                """,
                "CREATE INDEX idx_run_resume_leases_scope "
                        + "ON run_resume_leases(organization_id, run_id, issued_at)",
                "CREATE INDEX idx_run_resume_leases_executor "
                        + "ON run_resume_leases(executor_id, status)")));
    }
}
