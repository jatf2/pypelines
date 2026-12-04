package io.jenkins.plugins.pythonpipeline;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class PluginSmokeTest {

    @Test
    void jenkinsStartsWithPluginLoaded(JenkinsRule jenkinsRule) {
        assertNotNull(jenkinsRule.jenkins);
        assertNotNull(jenkinsRule.jenkins.getPluginManager().getPlugin("python-pipeline"));
    }
}
