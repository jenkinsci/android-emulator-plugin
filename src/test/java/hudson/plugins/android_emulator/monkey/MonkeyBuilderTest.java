package hudson.plugins.android_emulator.monkey;

import static org.assertj.core.api.Assertions.assertThat;

import hudson.FilePath;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.plugins.android_emulator.AndroidEmulator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
class MonkeyBuilderTest {

    private static final String CRASH = "// CRASH: com.example (pid 1)";
    private static final String PNG = "printf '\\211PNG\\r\\n\\032\\nrest'";

    private JenkinsRule j;

    @TempDir
    private Path sdk;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        for (String directory : new String[] {"emulator", "tools/bin"}) {
            Files.createDirectories(sdk.resolve(directory));
        }
        for (String tool : new String[] {"emulator/emulator", "cmdline-tools/bin/sdkmanager", "cmdline-tools/bin/avdmanager"}) {
            script(tool, "exit 0");
        }
        Files.writeString(sdk.resolve("tools/source.properties"), "Pkg.Revision=2.1\nPkg.Path=cmdline-tools;2.1\n");
        j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class).androidHome = sdk.toString();
    }

    @Test
    void screenshotIsTakenWhenAppCrashes() throws Exception {
        FreeStyleBuild build = runMonkey(CRASH, PNG, "out/run.1.txt", true);

        FilePath screenshot = build.getWorkspace().child("out/run.1.png");
        j.assertLogContains("Saved a screenshot to '" + screenshot + "'", build);
        assertThat(screenshot.length()).isEqualTo(12);
    }

    @Test
    void noScreenshotWhenMonkeyFinishes() throws Exception {
        assertNoScreenshot(runMonkey("// Monkey finished", PNG, null, true));
    }

    @Test
    void noScreenshotUnlessAskedFor() throws Exception {
        assertNoScreenshot(runMonkey(CRASH, PNG, null, false));
    }

    @Test
    void failedScreenshotLeavesNoFile() throws Exception {
        FreeStyleBuild build = runMonkey(CRASH, "echo 'error: closed'", null, true);

        assertNoScreenshot(build);
        j.assertLogContains("could not take a screenshot", build);
    }

    @Test
    void screenshotNameReplacesOnlyTheExtension() {
        assertThat(MonkeyBuilder.getScreenshotFilename("monkey.txt")).isEqualTo("monkey.png");
        assertThat(MonkeyBuilder.getScreenshotFilename("a.b/monkey")).isEqualTo("a.b/monkey.png");
        assertThat(MonkeyBuilder.getScreenshotFilename("a.b\\monkey")).isEqualTo("a.b\\monkey.png");
    }

    @Test
    void optionSurvivesTheForm() throws Exception {
        FreeStyleProject job = j.createFreeStyleProject();
        job.getBuildersList().add(monkey(null, true));

        j.configRoundtrip(job);

        assertThat(job.getBuildersList().get(MonkeyBuilder.class).isScreenshotOnFailure()).isTrue();
        assertThat(job.getBuildersList().get(MonkeyBuilder.class).packageId).isEqualTo("com.example");
    }

    private FreeStyleBuild runMonkey(String output, String screencap, String filename, boolean screenshot)
            throws Exception {
        script("platform-tools/adb", "case \"$*\" in\n*'shell monkey'*) echo '" + output + "';;\n"
                + "*'exec-out screencap -p') " + screencap + ";;\nesac");
        FreeStyleProject job = j.createFreeStyleProject();
        job.getBuildersList().add(monkey(filename, screenshot));
        return j.assertBuildStatusSuccess(job.scheduleBuild2(0).get(60, TimeUnit.SECONDS));
    }

    private static MonkeyBuilder monkey(String filename, boolean screenshot) {
        MonkeyBuilder monkey = new MonkeyBuilder(filename, "com.example", 10, 0, null, null, null);
        monkey.setScreenshotOnFailure(screenshot);
        return monkey;
    }

    private static void assertNoScreenshot(FreeStyleBuild build) throws Exception {
        assertThat(build.getWorkspace().child("monkey.txt").exists()).isTrue();
        assertThat(build.getWorkspace().list("**/*.png")).isEmpty();
    }

    private void script(String name, String content) throws IOException {
        Path file = sdk.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n" + content + "\n");
        assertThat(file.toFile().setExecutable(true)).isTrue();
    }
}
