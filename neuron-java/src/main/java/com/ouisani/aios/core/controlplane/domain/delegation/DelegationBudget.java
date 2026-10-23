package com.ouisani.aios.core.controlplane.domain.delegation;

/**
 * Small, explicit action budget for a delegation.  Consumption is recorded by
 * the repository; callers cannot mutate a lease in place.
 */
public record DelegationBudget(long maxActions, long usedActions) {

    public DelegationBudget {
        if (maxActions <= 0) throw new IllegalArgumentException("delegation budget must be positive");
        if (usedActions < 0 || usedActions > maxActions) {
            throw new IllegalArgumentException("delegation budget usage is outside its bounds");
        }
    }

    public static DelegationBudget of(long maxActions) {
        return new DelegationBudget(maxActions, 0);
    }

    public long remainingActions() {
        return maxActions - usedActions;
    }

    public boolean canConsume() {
        return remainingActions() > 0;
    }

    public DelegationBudget consumeOne() {
        if (!canConsume()) throw new IllegalStateException("delegation budget exhausted");
        return new DelegationBudget(maxActions, usedActions + 1);
    }
}
