package com.ouisani.aios.sdk.v1.spi;

import com.ouisani.aios.sdk.v1.ActionRequest;
import com.ouisani.aios.sdk.v1.ActionResult;
import com.ouisani.aios.sdk.v1.RunnerContext;

/** Host-provided boundary for governed actions; an SDK runner never executes a side effect itself. */
@FunctionalInterface
public interface ActionClient {
    ActionResult request(ActionRequest action, RunnerContext context);
}
