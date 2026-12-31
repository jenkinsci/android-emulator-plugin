package jenkins.plugin.android.emulator.sdk.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import hudson.model.Result;
import jenkins.plugin.android.emulator.tools.AndroidSDKInstallation;

/**
 * Checks where the Pipeline steps put the {@code .android} directory, with a
 * shell script in place of the SDK tools.
 */
@WithJenkins
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
class HomeLocationTest {

    private JenkinsRule j;

    @TempDir
    private Path sdk;

    @TempDir
    private Path userHome;

    private String realUserHome;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        // keep the default location out of the real home directory
        realUserHome = System.setProperty("user.home", userHome.toString());
        createTool("platform-tools/adb");
        createTool("tools/bin/avdmanager");
        createTool("tools/bin/sdkmanager");
        createTool("emulator/emulator");
        j.jenkins.getDescriptorByType(AndroidSDKInstallation.DescriptorImpl.class).setInstallations(
                new AndroidSDKInstallation("sdk", sdk.toString(), Collections.emptyList(), null));
    }

    @AfterEach
    void tearDown() {
        System.setProperty("user.home", realUserHome);
    }

    @Test
    void executorLocationWorksInCliStep() throws Exception {
        WorkflowRun run = run("adb emulatorTool: 'sdk', homeLocationStrategy: executor(), arguments: 'devices'");

        j.assertBuildStatusSuccess(run);
        assertThat(usedHome("adb")).isEqualTo(executorHome(run));
    }

    @Test
    void executorLocationStaysInTheAgentDirectory() throws Exception {
        WorkflowRun run = run("withEnv(['EXECUTOR_NUMBER=x/../../outside']) {"
                + " adb emulatorTool: 'sdk', homeLocationStrategy: executor(), arguments: 'devices' }");

        j.assertBuildStatus(Result.FAILURE, run);
        j.assertLogContains("EXECUTOR_NUMBER is not a number", run);
        assertThat(sdk.resolve("adb.home")).doesNotExist();
    }

    @Test
    void executorLocationWorksInAndroidEmulator() throws Exception {
        // The stub SDK has no emulator to start, so only the location matters.
        WorkflowRun run = run("androidEmulator(emulatorTool: 'sdk', osVersion: 'android-34', targetABI: 'x86_64',"
                + " screenDensity: '420', screenResolution: '1080x1920', avdName: 'test', adbTimeout: 1,"
                + " homeLocationStrategy: executor()) { }");

        j.assertLogNotContains("NullPointerException", run);
        assertThat(usedHome("sdkmanager")).isEqualTo(executorHome(run));
    }

    @Test
    void locationIsOptionalInCliStep() throws Exception {
        WorkflowRun run = run("adb emulatorTool: 'sdk', arguments: 'devices'");

        j.assertBuildStatusSuccess(run);
        assertThat(usedHome("adb")).isEqualTo(userHome.toString());
    }

    private WorkflowRun run(String step) throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class);
        job.setDefinition(new CpsFlowDefinition(
                "node { echo \"executor=${env.EXECUTOR_NUMBER};\"\n" + step + " }", true));
        return j.waitForCompletion(job.scheduleBuild2(0).waitForStart());
    }

    private String executorHome(WorkflowRun run) throws IOException {
        String log = JenkinsRule.getLog(run);
        String number = log.replaceAll("(?s).*executor=(\\d+);.*", "$1");
        return j.jenkins.getRootPath().child("android_" + number).getRemote();
    }

    /** The stub writes the location it was given next to the SDK. */
    private String usedHome(String tool) throws IOException {
        return Files.readString(sdk.resolve(tool + ".home"), StandardCharsets.UTF_8).trim();
    }

    private void createTool(String path) throws IOException {
        Path tool = sdk.resolve(path);
        Files.createDirectories(tool.getParent());
        Files.writeString(tool, "#!/bin/sh\necho \"$ANDROID_SDK_HOME\" > '" + sdk + "/'\"${0##*/}\".home\n",
                StandardCharsets.UTF_8);
        assertThat(tool.toFile().setExecutable(true)).isTrue();
    }
}
