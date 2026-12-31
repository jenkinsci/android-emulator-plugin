package hudson.plugins.android_emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Node;
import hudson.model.Result;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Checks that no emulator process is left after a build, using shell scripts in place of the SDK tools. */
@WithJenkins
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
class EmulatorShutdownTest {

    private static final String LOOP = "n=0; while [ $n -lt 120 ]; do sleep 1; n=$((n+1)); done";

    private JenkinsRule j;

    @TempDir
    private Path temp;

    private Path sdk;
    private Path pids;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        assumeTrue(System.getenv("ANDROID_SDK_HOME") == null && System.getenv("ANDROID_AVD_HOME") == null,
                "The environment of this process decides where AVDs are created");
        j = rule;
        sdk = temp.resolve("sdk");
        pids = temp.resolve("pids");
        Files.createDirectories(sdk.resolve("platforms/android-21"));
        Files.createDirectories(sdk.resolve("tools/bin"));
        Files.writeString(sdk.resolve("tools/source.properties"),
                "Pkg.Revision=2.1\nPkg.Path=cmdline-tools;2.1\n");
        script("platform-tools/adb", "exit 0");
        script("cmdline-tools/bin/sdkmanager", "exit 0");
        script("cmdline-tools/bin/avdmanager",
                "[ \"$1\" = create ] || exit 0",
                "while [ \"$1\" != -n ]; do shift; done",
                "avd=\"$ANDROID_SDK_HOME/.android/avd/$2.avd\"",
                "mkdir -p \"$avd\" && : > \"$avd/config.ini\"");

        AndroidEmulator.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class);
        descriptor.androidHome = sdk.toString();
        descriptor.shouldInstallSdk = true;
        descriptor.shouldKeepInWorkspace = true;
    }

    @AfterEach
    void killLeftovers() throws IOException {
        if (pids != null && Files.exists(pids)) {
            for (String pid : Files.readAllLines(pids)) {
                ProcessHandle.of(Long.parseLong(pid)).ifPresent(ProcessHandle::destroyForcibly);
            }
        }
    }

    @Test
    void emulatorWithoutConsoleIsStopped() throws Exception {
        script("emulator/emulator", "echo $$ >> '" + pids + "'", LOOP);

        FreeStyleBuild build = runEmulatorJob(j.jenkins);

        assertNoProcessLeft(1);
        j.assertLogNotContains("The emulator does not stop", build);
    }

    @Test
    void hungEmulatorAndItsChildAreKilledOnAgent() throws Exception {
        script("emulator/emulator", "trap '' TERM", "echo $$ >> '" + pids + "'",
                "sh -c 'echo $$ >> \"" + pids + "\"; " + LOOP + "' &", LOOP);

        FreeStyleBuild build = runEmulatorJob(j.createOnlineSlave());

        assertNoProcessLeft(2);
        j.assertLogContains("The emulator does not stop, killing it", build);
        j.assertLogNotContains("Failed to shut down emulator", build);
    }

    @Test
    void childThatOutlivesEmulatorIsKilled() throws Exception {
        script("emulator/emulator", "echo $$ >> '" + pids + "'",
                "sh -c 'trap \"\" TERM; echo $$ >> \"" + pids + "\"; " + LOOP + "' &", LOOP);

        FreeStyleBuild build = runEmulatorJob(j.jenkins);

        assertNoProcessLeft(2);
        j.assertLogNotContains("The emulator does not stop", build);
    }

    @Test
    void abortWhileStoppingStillCleansUp() throws Exception {
        script("emulator/emulator", "trap '' TERM", "echo $$ >> '" + pids + "'", LOOP);

        FreeStyleBuild build = createEmulatorJob(j.jenkins).scheduleBuild2(0).waitForStart();
        j.waitForMessage("Stopping Android emulator", build);
        build.getExecutor().interrupt();
        j.waitForCompletion(build);

        j.assertBuildStatus(Result.ABORTED, build);
        assertNoProcessLeft(1);
        j.assertLogContains("adb kill-server", build);
    }

    @Test
    void failingCleanupDoesNotHideAbort() throws Exception {
        script("emulator/emulator", "trap '' TERM", "echo $$ >> '" + pids + "'", LOOP);

        FreeStyleBuild build = createEmulatorJob(j.jenkins).scheduleBuild2(0).waitForStart();
        j.waitForMessage("Stopping Android emulator", build);
        Files.delete(sdk.resolve("platform-tools/adb")); // Makes 'adb kill-server' fail
        build.getExecutor().interrupt();
        j.waitForCompletion(build);

        j.assertBuildStatus(Result.ABORTED, build);
        assertNoProcessLeft(1);
    }

    @Test
    void killTaskWaitsUntilProcessesAreGone() throws Exception {
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", "trap '' TERM; echo ready; " + LOOP);
        builder.environment().put(KillEmulatorTask.COOKIE, "test-cookie");
        Process process = builder.start();
        try {
            assertThat(process.getInputStream().read()).isEqualTo('r');

            new KillEmulatorTask("test-cookie").call();

            assertThat(process.toHandle().isAlive()).isFalse();
        } finally {
            process.destroyForcibly();
        }
    }

    private FreeStyleBuild runEmulatorJob(Node node) throws Exception {
        FreeStyleBuild build = createEmulatorJob(node).scheduleBuild2(0).get(90, TimeUnit.SECONDS);
        j.assertLogContains("Stopping Android emulator", build);
        return build;
    }

    private FreeStyleProject createEmulatorJob(Node node) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        project.setAssignedNode(node);
        AndroidEmulator emulator = new AndroidEmulator(null, "5.0", "160", "WVGA", null, null,
                null, false, false, false, false, 0, 0, null, "x86", null, null, null);
        emulator.setAdbTimeout(1); // The stub never reports that it has started
        project.getBuildWrappersList().add(emulator);
        return project;
    }

    private void assertNoProcessLeft(int expectedProcesses) throws Exception {
        assertThat(Files.readAllLines(pids)).hasSize(expectedProcesses).allSatisfy(pid ->
                assertThat(ProcessHandle.of(Long.parseLong(pid)).filter(ProcessHandle::isAlive)).isEmpty());
    }

    private void script(String name, String... lines) throws IOException {
        Path path = sdk.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, "#!/bin/sh\n" + String.join("\n", lines) + "\n");
        assertThat(path.toFile().setExecutable(true)).isTrue();
    }
}
