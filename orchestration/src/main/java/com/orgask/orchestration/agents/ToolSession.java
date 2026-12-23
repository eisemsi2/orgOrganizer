package com.orgask.orchestration.agents;

import java.util.List;
import java.util.Map;

/** A connection to one tool server as one user, for one agent answer. Close it when the answer is done. */
public interface ToolSession extends AutoCloseable {

    /**
     * Every tool the server offers, as it describes them (untrusted: {@link ToolPolicy} decides what the model sees).
     *
     * @throws ToolGatewayException if the server fails
     */
    List<ToolSpec> tools();

    /**
     * Calls a tool. Only for calls {@link ToolPolicy#check} allowed. A failing tool or server is a result
     * ({@link ToolCallResult.Outcome#ERROR}, {@link ToolCallResult.Outcome#TIMED_OUT}), never an exception, so the
     * model can be told and go on.
     */
    ToolCallResult call(String tool, Map<String, Object> arguments);

    @Override
    void close();
}
