package hudson.plugins.android_emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import hudson.model.FreeStyleProject;
import hudson.plugins.android_emulator.AndroidEmulator.HardwareProperty;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Checks the configuration of an emulator that several builds use, with shell scripts in place of the SDK tools. */
@WithJenkins
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
class HardwarePropertiesTest {

    @TempDir
    private Path sdk;

    /** Holds the emulator, so jobs that build here share it. */
    @TempDir
    private Path workspace;

    private JenkinsRule j;

    @BeforeEach
    void createSdk(JenkinsRule rule) throws IOException {
        assumeTrue(System.getenv("ANDROID_SDK_HOME") == null && System.getenv("ANDROID_AVD_HOME") == null,
                "The emulator would be created outside the test directory");
        j = rule;
        for (String directory : new String[] {"platform-tools", "tools/bin", "platforms/android-21"}) {
            Files.createDirectories(sdk.resolve(directory));
        }
        Files.writeString(sdk.resolve("tools/source.properties"), "Pkg.Revision=2.1\nPkg.Path=cmdline-tools;2.1\n");
        script("cmdline-tools/bin/sdkmanager", "");
        script("cmdline-tools/bin/avdmanager", "[ \"$1\" = create ] || exit 0\n"
                + "while [ \"$1\" != -n ]; do shift; done\n"
                + "avd=\"$ANDROID_SDK_HOME/.android/avd/$2.avd\"\n"
                + "mkdir -p \"$avd\"\n"
                + "echo \"path=$avd\" > \"$avd/../$2.ini\"\n"
                + "printf 'hw.ramSize=1024\\nhw.lcd.density=160\\n' > \"$avd/config.ini\"\n");
        // The configuration is ready before the emulator starts, so it does not have to run
        script("emulator/emulator", "exit 1\n");
        script("platform-tools/adb", "");
        AndroidEmulator.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class);
        descriptor.androidHome = sdk.toString();
        descriptor.shouldKeepInWorkspace = true;
    }

    @Test
    void removedPropertiesGetTheirOriginalValueBack() throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();

        assertThat(configAfterBuild(project, new HardwareProperty("hw.ramSize", "2048"),
                new HardwareProperty("hw.gps", "no")))
                .contains("hw.ramSize=2048", "hw.gps=no", "hw.lcd.density=160");
        // A second build must not take the changed values for the original ones
        assertThat(configAfterBuild(project, new HardwareProperty("hw.ramSize", "3072"),
                new HardwareProperty("hw.gps", "no")))
                .contains("hw.ramSize=3072", "hw.gps=no", "hw.lcd.density=160");
        assertThat(configAfterBuild(project, new HardwareProperty("hw.ramSize", "3072")))
                .contains("hw.ramSize=3072", "hw.lcd.density=160")
                .noneMatch(line -> line.startsWith("hw.gps"));
        assertThat(configAfterBuild(project)).containsExactlyInAnyOrder("hw.ramSize=1024", "hw.lcd.density=160");
    }

    @Test
    void otherJobsDoNotGetTheProperties() throws Exception {
        configAfterBuild(j.createFreeStyleProject(), new HardwareProperty("hw.ramSize", "2048"));

        assertThat(configAfterBuild(j.createFreeStyleProject()))
                .containsExactlyInAnyOrder("hw.ramSize=1024", "hw.lcd.density=160");
    }

    private List<String> configAfterBuild(FreeStyleProject project, HardwareProperty... properties) throws Exception {
        AndroidEmulator emulator = new AndroidEmulator(null, "5.0", "160", "WVGA", null, null,
                properties, false, false, false, false, 0, 0, null, "x86", null, null, null);
        emulator.setAdbTimeout(1);
        project.getBuildWrappersList().replace(emulator);
        project.setCustomWorkspace(workspace.toString());
        project.scheduleBuild2(0).get();
        try (var files = Files.walk(workspace)) {
            List<Path> configs = files.filter(file -> file.endsWith("config.ini")).collect(Collectors.toList());
            assertThat(configs).as(project.getLastBuild().getLog()).hasSize(1);
            return Files.readAllLines(configs.get(0));
        }
    }

    private void script(String name, String content) throws IOException {
        Path file = sdk.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n" + content);
        assertThat(file.toFile().setExecutable(true)).isTrue();
    }
}
