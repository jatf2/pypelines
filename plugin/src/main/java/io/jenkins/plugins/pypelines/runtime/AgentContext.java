package io.jenkins.plugins.pypelines.runtime;

import hudson.EnvVars;
import hudson.FilePath;
import hudson.Launcher;
import hudson.model.Computer;
import hudson.model.Node;
import hudson.model.Run;
import hudson.model.TaskListener;

/** Runtime handles for an acquired Jenkins agent executor and leased workspace. */
public record AgentContext(
        Run<?, ?> run,
        TaskListener listener,
        Node node,
        Computer computer,
        FilePath workspace,
        Launcher launcher,
        EnvVars env) {}
