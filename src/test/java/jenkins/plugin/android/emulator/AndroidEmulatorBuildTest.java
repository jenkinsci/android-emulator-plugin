package jenkins.plugin.android.emulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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

    private JenkinsRule j;

    @TempDir
    private Path sdk;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        createTool("platform-tools/adb", "");
        createTool("tools/bin/avdmanager", "");
        createTool("tools/bin/sdkmanager", "");
        createTool("emulator/emulator", "printf '%s\\n' \"$@\" > '" + sdk + "'/tmp.$$\nmv '" + sdk + "'/tmp.$$ '" + sdk + "'/args.$$\n");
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
        assertThat(emulatorArguments("")).anyMatch(a -> a.matches("-report-console tcp:\\d+,max=60"));
    }

    @Test
    void waitUsesAdbTimeoutInSeconds() throws Exception {
        assertThat(emulatorArguments(", adbTimeout: 120")).anyMatch(a -> a.matches("-report-console tcp:\\d+,max=120"));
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

        assertThat(Files.readAllLines(argumentFiles().get(0), StandardCharsets.UTF_8))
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

    @Test
    void portsInUseAreSkipped() throws Exception {
        List<ServerSocket> sockets = new ArrayList<>();
        try {
            // Another emulator can be running already, which is fine too
            for (int port : new int[] {5554, 5557, 55000}) {
                try {
                    sockets.add(new ServerSocket(port, 1, InetAddress.getLoopbackAddress()));
                } catch (IOException inUse) {
                    // skipped as well
                }
            }

            String[] arguments = emulatorArguments("");

            assertThat(arguments).noneMatch(a -> a.matches("-ports 555[46],.*"))
                    .noneMatch(a -> a.contains("tcp:55000,"))
                    .anyMatch(a -> a.matches("-ports \\d+,\\d+"));
        } finally {
            for (ServerSocket socket : sockets) {
                socket.close();
            }
        }
    }

    @Test
    void parallelEmulatorsGetTheirOwnPorts() throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class);
        job.setDefinition(new CpsFlowDefinition("node { parallel(a: { " + step("a", "") + " { echo \"a=${env.ANDROID_SERIAL}"
                + " ${env.ANDROID_AVD_NAME}\" } }, b: { " + step("b", "") + " { echo \"b=${env.ANDROID_SERIAL}"
                + " ${env.ANDROID_AVD_NAME}\" } }) }", true));
        WorkflowRun run = job.scheduleBuild2(0).waitForStart();
        reportPortUntilEnd(run);
        j.assertBuildStatusSuccess(j.waitForCompletion(run));

        Matcher a = Pattern.compile("a=(emulator-\\d+) a").matcher(JenkinsRule.getLog(run));
        Matcher b = Pattern.compile("b=(emulator-\\d+) b").matcher(JenkinsRule.getLog(run));
        assertThat(a.find()).isTrue();
        assertThat(b.find()).isTrue();
        assertThat(a.group(1)).isNotEqualTo(b.group(1));
    }

    /** Runs the step, reports a port as the emulator would, and returns the arguments the emulator got. */
    private String[] emulatorArguments(String parameters) throws Exception {
        WorkflowJob job = j.createProject(WorkflowJob.class);
        job.setDefinition(new CpsFlowDefinition("node { " + step("test", parameters) + " { } }", true));
        WorkflowRun run = job.scheduleBuild2(0).waitForStart();
        reportPortUntilEnd(run);
        j.waitForCompletion(run);

        return Files.readString(argumentFiles().get(0), StandardCharsets.UTF_8).trim().replace('\n', ' ').split(" (?=-)");
    }

    private static String step(String avdName, String parameters) {
        return "androidEmulator(emulatorTool: 'sdk', osVersion: 'android-34', targetABI: 'x86_64',"
                + " screenDensity: '420', screenResolution: '1080x1920', avdName: '" + avdName + "',"
                + " homeLocationStrategy: workspace()" + parameters + ")";
    }

    /** Connects to the port that each stub emulator was told to use, until the build ends. */
    private void reportPortUntilEnd(WorkflowRun run) throws Exception {
        while (run.isBuilding()) {
            for (Path arguments : argumentFiles()) {
                Matcher port = Pattern.compile("tcp:(\\d+),").matcher(Files.readString(arguments, StandardCharsets.UTF_8));
                assertThat(port.find()).isTrue();
                try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), Integer.parseInt(port.group(1)))) {
                    socket.getOutputStream().write("5554\n".getBytes(StandardCharsets.UTF_8));
                } catch (IOException notListening) {
                    // try again
                }
            }
            Thread.sleep(100);
        }
    }

    private List<Path> argumentFiles() throws IOException {
        try (Stream<Path> files = Files.list(sdk)) {
            return files.filter(f -> f.getFileName().toString().startsWith("args.")).toList();
        }
    }

    private void createTool(String path, String script) throws IOException {
        Path tool = sdk.resolve(path);
        Files.createDirectories(tool.getParent());
        Files.writeString(tool, "#!/bin/sh\n" + script, StandardCharsets.UTF_8);
        assertThat(tool.toFile().setExecutable(true)).isTrue();
    }
}
