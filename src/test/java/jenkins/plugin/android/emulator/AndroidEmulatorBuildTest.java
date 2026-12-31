package jenkins.plugin.android.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import hudson.model.FreeStyleProject;
import hudson.slaves.EnvironmentVariablesNodeProperty;
import jenkins.plugin.android.emulator.tools.AndroidSDKInstallation;

/**
 * Checks the arguments that {@code androidEmulator} gives to the emulator, with
 * shell scripts in place of the SDK tools.
 */
@WithJenkins
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
class AndroidEmulatorBuildTest {

    private static final int REPORT_PORT = 55000;

    private JenkinsRule j;

    @TempDir
    private Path sdk;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        createTool("platform-tools/adb", "");
        createTool("tools/bin/avdmanager", "");
        createTool("tools/bin/sdkmanager", "");
        createTool("emulator/emulator", "printf '%s\\n' \"$@\" > '" + sdk + "/args.tmp'\nmv '" + sdk + "/args.tmp' '" + sdk + "/args'\n");
        j.jenkins.getDescriptorByType(AndroidSDKInstallation.DescriptorImpl.class).setInstallations(
                new AndroidSDKInstallation("sdk", sdk.toString(), Collections.emptyList(), null));
    }

    @Test
    void emulatorStartsThroughLinkWhenWorkspaceHasComma() throws Exception {
        createTool("emulator/emulator", "echo \"$ANDROID_AVD_HOME\" > '" + sdk + "/home.tmp'\nmv '" + sdk + "/home.tmp' '" + sdk + "/home'\n");
        WorkflowJob job = j.createProject(WorkflowJob.class);
        job.setDefinition(new CpsFlowDefinition("node { ws('" + sdk + "/a,b') { androidEmulator(emulatorTool: 'sdk',"
                + " osVersion: 'android-34', targetABI: 'x86_64', screenDensity: '420', screenResolution: '1080x1920',"
                + " avdName: 'test', homeLocationStrategy: workspace()) { } } }", true));
        WorkflowRun run = job.scheduleBuild2(0).waitForStart();
        reportPortUntilEnd(run);
        j.waitForCompletion(run);

        // The build doesn't wait for the emulator process.
        Path recorded = sdk.resolve("home");
        for (int i = 0; i < 100 && !Files.exists(recorded); i++) {
            Thread.sleep(100);
        }
        String avdHome = Files.readString(recorded).trim();
        assertThat(avdHome).doesNotContain(",");
        assertThat(Path.of(avdHome).toRealPath()).isEqualTo(sdk.resolve("a,b/.android/avd").toRealPath());
        assertThat(sdk.resolve("a,b/.android/avd/test.ini")).content().contains("path=" + avdHome + "/test.avd");
        j.assertLogNotContains("there is a comma", run);
    }

    @Test
    void waitIsLimitedByDefault() throws Exception {
        assertThat(emulatorArguments("")).contains("-report-console tcp:" + REPORT_PORT + ",max=60");
    }

    @Test
    void waitUsesAdbTimeoutInSeconds() throws Exception {
        assertThat(emulatorArguments(", adbTimeout: 120")).contains("-report-console tcp:" + REPORT_PORT + ",max=120");
    }

    @Test
    void commandLineOptionsAreAddedAtTheEnd() throws Exception {
        assertThat(emulatorArguments(", commandLineOptions: '-timezone Europe/Paris -no-jni'"))
                .endsWith("-timezone Europe/Paris", "-no-jni");
    }

    @Test
    void commandLineOptionsKeepSpacesInQuotesAndVariables() throws Exception {
        j.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new EnvironmentVariablesNodeProperty.Entry("CAPTURES", "/tmp/my -captures")));

        emulatorArguments(", commandLineOptions: '-tcpdump ${CAPTURES}/a.cap -logcat \"*:e my:d\"'");

        assertThat(Files.readAllLines(sdk.resolve("args"), StandardCharsets.UTF_8))
                .endsWith("-tcpdump", "/tmp/my -captures/a.cap", "-logcat", "*:e my:d");
    }

    @Test
    void noOptionsAreAddedByDefault() throws Exception {
        String[] arguments = emulatorArguments("");

        assertThat(arguments[arguments.length - 1]).startsWith("-report-console ");
    }

    @Test
    void commandLineOptionsSurviveTheForm() throws Exception {
        AndroidEmulatorBuild wrapper = new AndroidEmulatorBuild("sdk", "android-34", "420", "1080x1920");
        wrapper.setCommandLineOptions("-timezone Europe/Paris");
        FreeStyleProject job = j.createFreeStyleProject();
        job.getBuildWrappersList().add(wrapper);

        j.configRoundtrip(job);

        assertThat(job.getBuildWrappersList().get(AndroidEmulatorBuild.class).getCommandLineOptions())
                .isEqualTo("-timezone Europe/Paris");
    }

    /** Runs the step, reports a port as the emulator would, and returns the arguments the emulator got. */
    private String[] emulatorArguments(String parameters) throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class);
        job.setDefinition(new CpsFlowDefinition("node { androidEmulator(emulatorTool: 'sdk', osVersion: 'android-34',"
                + " targetABI: 'x86_64', screenDensity: '420', screenResolution: '1080x1920', avdName: 'test',"
                + " homeLocationStrategy: workspace()" + parameters + ") { } }", true));
        WorkflowRun run = job.scheduleBuild2(0).waitForStart();
        reportPortUntilEnd(run);
        j.waitForCompletion(run);

        // The build doesn't wait for the emulator process.
        Path arguments = sdk.resolve("args");
        for (int i = 0; i < 100 && !Files.exists(arguments); i++) {
            Thread.sleep(100);
        }
        return Files.readString(arguments, StandardCharsets.UTF_8).trim().replace('\n', ' ').split(" (?=-)");
    }

    /**
     * The port is fixed, so another test class may use it at the same time.
     * That can end the wait early or take a report, but not change the arguments.
     */
    private void reportPortUntilEnd(WorkflowRun run) throws InterruptedException {
        while (run.isBuilding()) {
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), REPORT_PORT)) {
                socket.getOutputStream().write("5554\n".getBytes(StandardCharsets.UTF_8));
            } catch (IOException notListening) {
                // try again
            }
            Thread.sleep(100);
        }
    }

    private void createTool(String path, String script) throws IOException {
        Path tool = sdk.resolve(path);
        Files.createDirectories(tool.getParent());
        Files.writeString(tool, "#!/bin/sh\n" + script, StandardCharsets.UTF_8);
        assertThat(tool.toFile().setExecutable(true)).isTrue();
    }
}
