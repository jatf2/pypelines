package io.jenkins.plugins.pypelines.steps;

import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.AbortException;
import hudson.model.BooleanParameterValue;
import hudson.model.Computer;
import hudson.model.ParameterValue;
import hudson.model.StringParameterValue;
import io.jenkins.plugins.pypelines.PythonFlowExecution;
import io.jenkins.plugins.pypelines.graph.GraphNodeFactory;
import io.jenkins.plugins.pypelines.rpc.ErrorInfo;
import io.jenkins.plugins.pypelines.rpc.RpcMessage;
import io.jenkins.plugins.pypelines.rpc.RpcSession;
import io.jenkins.plugins.pypelines.runtime.AgentContext;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jenkinsci.plugins.structs.describable.DescribableModel;
import org.jenkinsci.plugins.workflow.actions.ArgumentsAction;
import org.jenkinsci.plugins.workflow.actions.ErrorAction;
import org.jenkinsci.plugins.workflow.actions.TimingAction;
import org.jenkinsci.plugins.workflow.graph.AtomNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.Step;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.jenkinsci.plugins.workflow.support.steps.build.RunWrapper;

/**
 * Allowlisted dispatcher that instantiates and runs native Jenkins {@link Step}s asynchronously and
 * sends correlated {@link RpcMessage.StepResult} frames back to Python.
 */
public final class StepDispatcher {

    private static final Logger LOGGER = Logger.getLogger(StepDispatcher.class.getName());
    private static final Set<String> DEFAULT_ALLOWLIST = Set.of("echo", "sh", "build", "waitForBuild");

    private final Set<String> allowedSteps;
    private final List<StepExecution> activeExecutions = new CopyOnWriteArrayList<>();

    public StepDispatcher() {
        this(DEFAULT_ALLOWLIST);
    }

    public StepDispatcher(Set<String> allowedSteps) {
        this.allowedSteps = Set.copyOf(allowedSteps);
    }

    public List<StepExecution> getActiveExecutions() {
        return List.copyOf(activeExecutions);
    }

    public void stopAll(Throwable cause) {
        for (StepExecution exec : List.copyOf(activeExecutions)) {
            activeExecutions.remove(exec);
            try {
                exec.stop(cause);
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Failed to stop active StepExecution", e);
            }
        }
    }

    public void invoke(
            RpcMessage.StepInvoke request,
            PythonFlowExecution execution,
            AgentContext agentContext,
            FlowNode parentNode,
            RpcSession session)
            throws IOException {
        String stepName = request.step();
        if (!allowedSteps.contains(stepName)) {
            sendStepFailure(
                    request.id(),
                    parentNode.getId(),
                    "SecurityException",
                    "Step '" + stepName + "' is not in the Pypelines allowlist",
                    session);
            return;
        }

        StepDescriptor descriptor = findDescriptor(stepName);
        if (descriptor == null) {
            sendStepFailure(
                    request.id(),
                    parentNode.getId(),
                    "IllegalArgumentException",
                    "Jenkins StepDescriptor not found for step '" + stepName + "'",
                    session);
            return;
        }

        AtomNode atomNode = GraphNodeFactory.createStepAtomNode(
                execution, execution.allocateNodeId(), stepName, descriptor, parentNode);
        atomNode.addAction(new TimingAction());
        atomNode.addAction(new PythonArgumentsAction(request.arguments()));
        execution.recordAndNotifyHead(atomNode, parentNode.getId(), request.branchId());

        Step step;
        try {
            step = instantiateStep(descriptor, request.arguments(), agentContext);
        } catch (Exception e) {
            atomNode.addAction(new ErrorAction(e));
            sendStepFailure(
                    request.id(),
                    atomNode.getId(),
                    e.getClass().getName(),
                    e.getMessage() != null ? e.getMessage() : e.toString(),
                    session);
            return;
        }

        AtomicBoolean completed = new AtomicBoolean(false);
        AtomicReference<StepExecution> executionRef = new AtomicReference<>();
        PythonStepContext stepContext =
                new PythonStepContext(execution, agentContext, atomNode, (returnValue, failure) -> {
                    if (!completed.compareAndSet(false, true)) {
                        return;
                    }
                    StepExecution active = executionRef.get();
                    if (active != null) {
                        activeExecutions.remove(active);
                    }
                    Computer.threadPoolForRemoting.submit(() -> {
                        if (failure == null) {
                            sendStepSuccess(request.id(), atomNode.getId(), serializeValue(returnValue), session);
                        } else {
                            atomNode.addAction(new ErrorAction(failure));
                            String status = (failure instanceof InterruptedException) ? "aborted" : "error";
                            sendStepResult(
                                    new RpcMessage.StepResult(
                                            request.id(),
                                            atomNode.getId(),
                                            status,
                                            null,
                                            new ErrorInfo(
                                                    failure.getClass().getName(),
                                                    failure.getMessage() != null
                                                            ? failure.getMessage()
                                                            : failure.toString(),
                                                    null)),
                                    session);
                        }
                    });
                });

        Computer.threadPoolForRemoting.submit(() -> {
            try {
                StepExecution stepExec = step.start(stepContext);
                executionRef.set(stepExec);
                activeExecutions.add(stepExec);
                boolean syncComplete = stepExec.start();
                if (syncComplete || completed.get()) {
                    activeExecutions.remove(stepExec);
                }
            } catch (Throwable t) {
                stepContext.onFailure(t);
            }
        });
    }

    @Nullable
    private static StepDescriptor findDescriptor(String functionName) {
        for (StepDescriptor d : StepDescriptor.all()) {
            if (functionName.equals(d.getFunctionName())) {
                return d;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Step instantiateStep(
            StepDescriptor descriptor, Map<String, Object> arguments, AgentContext agentContext) throws Exception {
        Map<String, Object> normalized = normalizeArguments(descriptor.getFunctionName(), arguments);
        DescribableModel<Step> model = new DescribableModel<>((Class<Step>) descriptor.clazz);
        return model.instantiate(normalized, agentContext.listener());
    }

    private static Map<String, Object> normalizeArguments(String stepName, Map<String, Object> arguments) {
        if (!"build".equals(stepName)) {
            return arguments;
        }
        Object rawParams = arguments.get("parameters");
        if (!(rawParams instanceof Map<?, ?> paramMap)) {
            return arguments;
        }
        Map<String, Object> copy = new LinkedHashMap<>(arguments);
        List<ParameterValue> parameterValues = new ArrayList<>(paramMap.size());
        for (Map.Entry<?, ?> entry : paramMap.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object val = entry.getValue();
            if (val instanceof Boolean boolVal) {
                parameterValues.add(new BooleanParameterValue(key, boolVal));
            } else {
                parameterValues.add(new StringParameterValue(key, val != null ? val.toString() : ""));
            }
        }
        copy.put("parameters", parameterValues);
        return copy;
    }

    @Nullable
    private static Object serializeValue(@Nullable Object value) {
        if (value == null
                || value instanceof String
                || value instanceof Number
                || value instanceof Boolean
                || value instanceof Map
                || value instanceof List) {
            return value;
        }
        if (value instanceof RunWrapper runWrapper) {
            Map<String, Object> map = new LinkedHashMap<>();
            try {
                map.put("number", runWrapper.getNumber());
                map.put("result", runWrapper.getResult());
                map.put("url", runWrapper.getAbsoluteUrl());
                map.put("run_id", runWrapper.getId());
            } catch (AbortException e) {
                LOGGER.log(Level.FINE, "Could not read all RunWrapper properties", e);
            }
            return map;
        }
        return value.toString();
    }

    private static void sendStepSuccess(String id, String nodeId, @Nullable Object value, RpcSession session) {
        sendStepResult(new RpcMessage.StepResult(id, nodeId, "success", value, null), session);
    }

    private static void sendStepFailure(String id, String nodeId, String type, String message, RpcSession session) {
        sendStepResult(
                new RpcMessage.StepResult(id, nodeId, "error", null, new ErrorInfo(type, message, null)), session);
    }

    private static void sendStepResult(RpcMessage.StepResult result, RpcSession session) {
        try {
            session.send(result);
        } catch (IOException e) {
            LOGGER.log(Level.FINE, "Could not send step_result to Python worker", e);
        }
    }

    /** Static XStream-serializable ArgumentsAction (never captures outer StepDispatcher). */
    public static final class PythonArgumentsAction extends ArgumentsAction {

        private final Map<String, Object> arguments;

        public PythonArgumentsAction(Map<String, Object> arguments) {
            this.arguments = new LinkedHashMap<>(arguments);
        }

        @Override
        protected Map<String, Object> getArgumentsInternal() {
            return arguments;
        }
    }
}
