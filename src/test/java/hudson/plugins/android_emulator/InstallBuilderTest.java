package hudson.plugins.android_emulator;

import static org.assertj.core.api.Assertions.assertThat;

import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.util.XStream2;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.SingleFileSCM;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class InstallBuilderTest {

    @TempDir
    private Path sdk;

    @Test
    void timeoutIsKeptByTheForm(JenkinsRule j) throws Exception {
        InstallBuilder builder = new InstallBuilder("app.apk", true, true);
        builder.setInstallTimeout(300);

        InstallBuilder saved = j.configRoundtrip(builder);

        assertThat(saved.getInstallTimeout()).isEqualTo(300);
        assertThat(saved.getApkFile()).isEqualTo("app.apk");
        assertThat(saved.shouldUninstallFirst()).isTrue();
        assertThat(saved.shouldFailBuildOnFailure()).isTrue();
    }

    @Test
    void jobsSavedWithoutTimeoutKeepTwoMinutes() {
        InstallBuilder saved = (InstallBuilder) new XStream2().fromXML(
                "<hudson.plugins.android__emulator.InstallBuilder><apkFile>app.apk</apkFile>"
                + "</hudson.plugins.android__emulator.InstallBuilder>");

        assertThat(saved.getInstallTimeout()).isEqualTo(120);
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void installationThatTakesLongerThanTheTimeoutFails(JenkinsRule j) throws Exception {
        FreeStyleBuild build = install(j, 1);

        j.assertBuildStatus(Result.FAILURE, build);
        j.assertLogNotContains("Success", build);
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
    void installationWithinTheTimeoutSucceeds(JenkinsRule j) throws Exception {
        j.assertBuildStatusSuccess(install(j, 60));
    }

    /** Runs the build step with an adb that takes three seconds to install a package. */
    private FreeStyleBuild install(JenkinsRule j, int timeout) throws Exception {
        for (String directory : new String[] {"emulator", "platform-tools", "tools/bin", "platforms/android-21"}) {
            Files.createDirectories(sdk.resolve(directory));
        }
        Files.writeString(sdk.resolve("tools/source.properties"), "Pkg.Revision=2.1\nPkg.Path=cmdline-tools;2.1\n");
        script("cmdline-tools/bin/sdkmanager", "");
        script("cmdline-tools/bin/avdmanager", "");
        script("emulator/emulator", "");
        script("platform-tools/adb", "case \"$*\" in\n*install*) sleep 3 && echo Success;;\n*) echo android.process.acore;;\nesac\n");
        j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class).androidHome = sdk.toString();

        InstallBuilder builder = new InstallBuilder("app.apk", false, true);
        builder.setInstallTimeout(timeout);
        FreeStyleProject project = j.createFreeStyleProject();
        project.setScm(new SingleFileSCM("app.apk", "not a real package"));
        project.getBuildersList().add(builder);
        return project.scheduleBuild2(0).get();
    }

    private void script(String name, String content) throws IOException {
        Path file = sdk.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n" + content);
        assertThat(file.toFile().setExecutable(true)).isTrue();
    }
}
