package hudson.plugins.android_emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.plugins.android_emulator.sdk.AndroidSdk;
import hudson.plugins.android_emulator.sdk.Tool;
import hudson.plugins.android_emulator.util.Utils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Checks that the plugin finds the tools in the different layouts that the SDK has had. */
class SdkLayoutTest {

    private static final String CURRENT = "Pkg.Revision=24.0\nPkg.Path=cmdline-tools;24.0\n";
    private static final String BUNDLED = "Pkg.Revision=2.1\nPkg.Path=cmdline-tools;2.1\n";
    private static final String LEGACY = "Pkg.Revision=25.2.5\nPkg.Path=tools\n";

    @TempDir
    private Path sdk;

    @Test
    void currentSdkHasToolsInLatest() throws Exception {
        tools("cmdline-tools/latest/bin/sdkmanager", "cmdline-tools/latest/bin/avdmanager");
        tools("emulator/emulator", "platform-tools/adb");
        write("cmdline-tools/latest/source.properties", CURRENT);

        AndroidSdk found = assertValid();

        assertPaths(found, "cmdline-tools/latest/bin", "emulator");
        assertThat(found.getSdkToolsVersion()).isEqualTo("24.0");
        assertThat(Constants.isRecentEnough(found)).isTrue();
    }

    @Test
    void currentSdkOnWindows() throws Exception {
        tools("cmdline-tools/latest/bin/sdkmanager.bat", "cmdline-tools/latest/bin/avdmanager.bat");
        tools("emulator/emulator.exe", "platform-tools/adb.exe");
        write("cmdline-tools/latest/source.properties", CURRENT);

        assertThat(Tool.SDKMANAGER.getPathInSdk(assertValid(), false))
                .isEqualTo("cmdline-tools/latest/bin/sdkmanager.bat");
    }

    @Test
    void sdkArrangedByHandStillWorks() throws Exception {
        tools("cmdline-tools/bin/sdkmanager", "cmdline-tools/bin/avdmanager");
        tools("emulator/emulator", "platform-tools/adb");
        write("tools/source.properties", CURRENT);

        assertPaths(assertValid(), "cmdline-tools/bin", "emulator");
    }

    @Test
    void sdkInstalledByThePluginHasToolsInTools() throws Exception {
        tools("tools/bin/sdkmanager", "tools/bin/avdmanager", "emulator/emulator", "platform-tools/adb");
        write("tools/source.properties", BUNDLED);

        AndroidSdk found = assertValid();

        assertPaths(found, "tools/bin", "emulator");
        assertThat(Constants.isRecentEnough(found)).isTrue();
    }

    @Test
    void sdkWithOnlyTheToolsIsIncomplete() throws Exception {
        tools("tools/bin/sdkmanager", "tools/bin/avdmanager");
        write("tools/source.properties", BUNDLED);

        assertThat(Utils.validateAndroidHome(sdk.toFile(), true, false).isFatal()).isTrue();
    }

    @Test
    void currentToolsReplaceOldOnes() throws Exception {
        tools("cmdline-tools/latest/bin/sdkmanager", "cmdline-tools/latest/bin/avdmanager");
        tools("emulator/emulator", "platform-tools/adb", "tools/android");
        write("tools/source.properties", LEGACY);

        AndroidSdk found = assertValid();

        assertPaths(found, "cmdline-tools/latest/bin", "emulator");
        assertThat(found.hasCommandLineTools()).isTrue();
    }

    @Test
    void oldEmulatorIsUsedWithOldTools() throws Exception {
        tools("cmdline-tools/latest/bin/sdkmanager", "cmdline-tools/latest/bin/avdmanager");
        tools("platform-tools/adb", "tools/android", "tools/emulator");
        write("cmdline-tools/latest/source.properties", CURRENT);
        write("tools/source.properties", LEGACY);

        AndroidSdk found = assertValid();

        assertThat(found.useLegacySdkStructure()).isTrue();
        assertThat(Tool.EMULATOR.getPathInSdk(found, true)).isEqualTo("tools/emulator");
        assertThat(Constants.isRecentEnough(found)).isFalse();
    }

    @Test
    @WithJenkins
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void buildUsesCurrentSdkInsteadOfInstallingAnOldOne(JenkinsRule j) throws Exception {
        assumeTrue(System.getenv("ANDROID_SDK_HOME") == null && System.getenv("ANDROID_AVD_HOME") == null,
                "The emulator would be created outside the test directory");
        tools("cmdline-tools/latest/bin/sdkmanager", "emulator/emulator", "platform-tools/adb");
        write("cmdline-tools/latest/source.properties", CURRENT);
        write("cmdline-tools/latest/bin/avdmanager", "#!/bin/sh\n[ \"$1\" = create ] || exit 0\n"
                + "while [ \"$1\" != -n ]; do shift; done\n"
                + "avd=\"$ANDROID_SDK_HOME/.android/avd/$2.avd\"\n"
                + "mkdir -p \"$avd\" && : > \"$avd/config.ini\"\n");
        assertThat(sdk.resolve("cmdline-tools/latest/bin/avdmanager").toFile().setExecutable(true)).isTrue();
        AndroidEmulator.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class);
        descriptor.androidHome = sdk.toString();
        descriptor.shouldInstallSdk = true;
        descriptor.shouldKeepInWorkspace = true;
        FreeStyleProject project = j.createFreeStyleProject();
        AndroidEmulator emulator = new AndroidEmulator(null, "5.0", "160", "WVGA", null, null,
                null, false, false, false, false, 0, 0, null, "x86", null, null, null);
        emulator.setAdbTimeout(1); // The stub never reports that it has started
        project.getBuildWrappersList().add(emulator);

        FreeStyleBuild build = project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);

        j.assertLogContains("Using Android SDK: " + sdk, build);
        j.assertLogContains(sdk + "/cmdline-tools/latest/bin/avdmanager", build);
        j.assertLogContains("Starting Android emulator", build);
        j.assertLogNotContains("Downloading", build);
    }

    @Test
    @WithJenkins
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void pluginInstallsMissingComponents(JenkinsRule j) throws Exception {
        String install = "case \"$*\" in *platform-tools*emulator*)\n"
                + "  mkdir -p \"$sdk/emulator\" \"$sdk/platform-tools\"\n"
                + "  for tool in emulator/emulator platform-tools/adb; do\n"
                + "    echo '#!/bin/sh' > \"$sdk/$tool\"; chmod +x \"$sdk/$tool\"\n"
                + "  done;;\nesac\n";

        FreeStyleBuild build = buildWithOwnSdk(j, install);

        j.assertLogContains("Using Android SDK: " + ownSdk(j), build);
        j.assertLogContains(ownSdk(j) + "/tools/bin/avdmanager", build);
    }

    @Test
    @WithJenkins
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void failedInstallationOfComponentsIsReported(JenkinsRule j) throws Exception {
        FreeStyleBuild build = buildWithOwnSdk(j, "echo 'No space left on device'\n");

        j.assertBuildStatus(Result.NOT_BUILT, build);
        j.assertLogContains("No space left on device", build);
        j.assertLogContains("The SDK in " + ownSdk(j) + " is still incomplete", build);
        j.assertLogNotContains("NullPointerException", build);
    }

    /** Runs a build with an SDK of the plugin itself, for which only the tools have been downloaded. */
    private FreeStyleBuild buildWithOwnSdk(JenkinsRule j, String sdkManager) throws Exception {
        assumeTrue(System.getenv("ANDROID_HOME") == null && System.getenv("ANDROID_SDK_ROOT") == null,
                "The build would use the SDK of this machine");
        sdk = ownSdk(j);
        tools("tools/bin/avdmanager");
        write("tools/bin/sdkmanager", "#!/bin/sh\nsdk=\"$(dirname \"$0\")/../..\"\n" + sdkManager);
        assertThat(sdk.resolve("tools/bin/sdkmanager").toFile().setExecutable(true)).isTrue();
        write("tools/source.properties", BUNDLED);
        // Tells Jenkins that the archive has been unpacked, so that it does not download it
        write("tools/.timestamp", "");
        AndroidEmulator.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class);
        descriptor.androidHome = null;
        descriptor.shouldInstallSdk = true;
        descriptor.shouldKeepInWorkspace = true;
        FreeStyleProject project = j.createFreeStyleProject();
        project.getBuildWrappersList().add(new AndroidEmulator(null, "5.0", "160", "WVGA", null, null,
                null, false, false, false, false, 0, 0, null, "x86", null, null, null));
        return project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);
    }

    private static Path ownSdk(JenkinsRule j) {
        return j.jenkins.getRootDir().toPath().resolve("tools/android-sdk");
    }

    private AndroidSdk assertValid() throws IOException {
        assertThat(Utils.validateAndroidHome(sdk.toFile(), true, false).isFatal()).isFalse();
        return new AndroidSdk(sdk.toString(), null);
    }

    private static void assertPaths(AndroidSdk found, String toolsDirectory, String emulatorDirectory) {
        assertThat(Tool.SDKMANAGER.getPathInSdk(found, true)).isEqualTo(toolsDirectory + "/sdkmanager");
        assertThat(Tool.AVDMANAGER.getPathInSdk(found, true)).isEqualTo(toolsDirectory + "/avdmanager");
        assertThat(Tool.EMULATOR.getPathInSdk(found, true)).isEqualTo(emulatorDirectory + "/emulator");
    }

    private void tools(String... names) throws IOException {
        for (String name : names) {
            write(name, "#!/bin/sh\n");
            assertThat(sdk.resolve(name).toFile().setExecutable(true)).isTrue();
        }
    }

    private void write(String name, String content) throws IOException {
        Path file = sdk.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
