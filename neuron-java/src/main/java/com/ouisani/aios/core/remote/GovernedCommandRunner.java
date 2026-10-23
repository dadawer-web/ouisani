package com.ouisani.aios.core.remote;

import com.ouisani.aios.core.action.GovernedExecutionToken;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Process runner capability exposed only to a caller that already crossed the
 * governed command boundary.  The token is consumed by the concrete native
 * runner, immediately before ProcessBuilder creation.
 */
interface GovernedCommandRunner extends CommandRunner {

    CommandResult runGoverned(List<String> command, Map<String, String> env,
                              File workingDir, long timeoutSeconds,
                              GovernedExecutionToken token);
}
