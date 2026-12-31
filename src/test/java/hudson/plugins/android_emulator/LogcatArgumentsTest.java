package hudson.plugins.android_emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import hudson.Proc;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.model.TaskListener;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Checks what the plugin does with a running emulator, with shell scripts in place of the SDK tools. */
@WithJenkins
class LogcatArgumentsTest {

    @TempDir
    private Path sdk;

    @Test
    void argumentsAreKeptByTheForm(JenkinsRule j) throws Exception {
        FreeStyleProject project = createJob(j, "-v threadtime MyTag:D *:S");

        j.configRoundtrip(project);

        assertThat(project.getBuildWrappersList().get(AndroidEmulator.class).getLogcatArguments())
                .isEqualTo("-v threadtime MyTag:D *:S");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void logHasTimestampsByDefault(JenkinsRule j) throws Exception {
        assertThat(archivedLog(j, null)).isEqualTo("arguments: -v time");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void logUsesArgumentsOfTheJob(JenkinsRule j) throws Exception {
        assertThat(archivedLog(j, "-v threadtime MyTag:D *:S")).isEqualTo("arguments: -v threadtime MyTag:D *:S");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void quotesForTheDeviceAreKept(JenkinsRule j) throws Exception {
        assertThat(archivedLog(j, "-v time -T \"'01-01 00:00:00.000'\""))
                .isEqualTo("arguments: -v time -T '01-01 00:00:00.000'");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void screenOfExistingEmulatorIsUnlocked(JenkinsRule j) throws Exception {
        archivedLog(j, null);
        Files.delete(sdk.resolve("args"));

        FreeStyleBuild build = runJob(j, j.jenkins.getItemByFullName("test0", FreeStyleProject.class));

        j.assertLogContains("Attempting to unlock emulator screen", build);
        assertThat(Files.readAllLines(sdk.resolve("keys"))).containsExactly("82", "4");
    }

    @Test
    void adbTimeoutHasDefault() {
        AndroidEmulator emulator = new AndroidEmulator("name", null, null, null, null, null,
                null, false, false, false, false, 0, 0, null, null, null, null, null);

        assertThat(emulator.getAdbTimeout()).isEqualTo(60);
    }

    @Test
    void waitsForOutputOfEndedProcess() throws Exception {
        StringBuilder events = new StringBuilder();
        Proc ended = mock(Proc.class);
        when(ended.joinWithTimeout(anyLong(), any(), any())).thenAnswer(call -> {
            events.append("output copied, ");
            return 0;
        });
        OutputStream file = new ByteArrayOutputStream() {
            @Override
            public void close() {
                events.append("file closed");
            }
        };

        AndroidEmulator.stopLogcat(ended, file, TaskListener.NULL);

        assertThat(events).hasToString("output copied, file closed");
    }

    private FreeStyleProject createJob(JenkinsRule j, String logcatArguments) throws IOException {
        FreeStyleProject project = j.createFreeStyleProject();
        AndroidEmulator emulator = new AndroidEmulator(null, "5.0", "160", "WVGA", null, null,
                null, false, false, false, false, 0, 0, null, "x86", null, null, null);
        emulator.setAdbTimeout(30);
        emulator.setLogcatArguments(logcatArguments);
        project.getBuildWrappersList().add(emulator);
        return project;
    }

    /** Runs a job with a stub logcat that prints its arguments, and returns the archived log. */
    private String archivedLog(JenkinsRule j, String logcatArguments) throws Exception {
        assumeTrue(System.getenv("ANDROID_SDK_HOME") == null && System.getenv("ANDROID_AVD_HOME") == null,
                "The emulator would be created outside the test directory");
        for (String directory : new String[] {"emulator", "platform-tools", "tools/bin", "platforms/android-21"}) {
            Files.createDirectories(sdk.resolve(directory));
        }
        Files.writeString(sdk.resolve("tools/source.properties"), "Pkg.Revision=2.1\nPkg.Path=cmdline-tools;2.1\n");
        script("cmdline-tools/bin/sdkmanager", "");
        script("cmdline-tools/bin/avdmanager", "[ \"$1\" = create ] || exit 0\n"
                + "while [ \"$1\" != -n ]; do shift; done\n"
                + "avd=\"$ANDROID_SDK_HOME/.android/avd/$2.avd\"\n"
                + "mkdir -p \"$avd\" && : > \"$avd/config.ini\"\n");
        script("emulator/emulator", "echo \"$@\" > '" + sdk + "/args.tmp' && mv '" + sdk + "/args.tmp' '" + sdk
                + "/args'\nexec sleep 60\n");
        script("platform-tools/adb", "args=\"$*\"\ncase \"$args\" in\n"
                + "*bootanim*|*bootcomplete*) echo stopped;;\n"
                + "*'logcat -c') ;;\n"
                + "*keyevent*) sleep 1 && echo \"${args##* }\" >> '" + sdk + "/keys';;\n"
                + "*logcat*) echo \"arguments: ${args#*logcat }\";;\n"
                + "esac\n");
        AndroidEmulator.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class);
        descriptor.androidHome = sdk.toString();
        descriptor.shouldKeepInWorkspace = true;

        FreeStyleBuild build = runJob(j, createJob(j, logcatArguments));
        return Files.readString(build.getArtifactsDir().toPath().resolve("logcat.txt")).trim();
    }

    private FreeStyleBuild runJob(JenkinsRule j, FreeStyleProject project) throws Exception {
        FreeStyleBuild build = project.scheduleBuild2(0).waitForStart();
        reportEmulatorStarted(build);
        return j.assertBuildStatus(Result.SUCCESS, j.waitForCompletion(build));
    }

    /** Tells the plugin that the emulator is running, as the real one does with -report-console. */
    private void reportEmulatorStarted(FreeStyleBuild build) throws Exception {
        Path arguments = sdk.resolve("args");
        // A test in another process can listen on the same port, so go on until this build has got the message
        while (build.isBuilding() && !JenkinsRule.getLog(build).contains("the console is available")) {
            if (Files.exists(arguments)) {
                Matcher ports = Pattern.compile("-ports (\\d+),.*tcp:(\\d+)").matcher(Files.readString(arguments));
                assertThat(ports.find()).isTrue();
                try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), Integer.parseInt(ports.group(2)))) {
                    socket.getOutputStream().write((ports.group(1) + "\n").getBytes(StandardCharsets.UTF_8));
                } catch (IOException notListeningYet) {
                    // try again
                }
            }
            Thread.sleep(100);
        }
    }

    private void script(String name, String content) throws IOException {
        Path file = sdk.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n" + content);
        assertThat(file.toFile().setExecutable(true)).isTrue();
    }
}
