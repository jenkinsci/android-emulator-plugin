package hudson.plugins.android_emulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import hudson.EnvVars;
import hudson.FilePath;
import hudson.ProxyConfiguration;
import hudson.matrix.Axis;
import hudson.matrix.AxisList;
import hudson.matrix.MatrixProject;
import hudson.matrix.MatrixRun;
import hudson.model.Action;
import hudson.model.Cause;
import hudson.model.EnvironmentContributingAction;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.InvisibleAction;
import hudson.model.JDK;
import hudson.model.Run;
import hudson.plugins.android_emulator.builder.ProjectPrerequisitesInstaller;
import hudson.plugins.android_emulator.builder.UpdateProjectBuilder;
import hudson.slaves.EnvironmentVariablesNodeProperty;
import hudson.slaves.EnvironmentVariablesNodeProperty.Entry;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.SingleFileSCM;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Checks that the SDK tools run with the environment of the build, using shell scripts in place
 * of the real tools. Each script records the Java installation it would have used.
 */
@WithJenkins
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "The stub SDK tools are shell scripts")
class BuildEnvironmentTest {

    private JenkinsRule j;

    @TempDir
    private Path temp;

    private Path sdk;
    private Path jdk;
    private Path toolLog;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        assumeTrue(System.getenv("ANDROID_SDK_HOME") == null && System.getenv("ANDROID_AVD_HOME") == null,
                "The environment of this process decides where AVDs are created");
        j = rule;
        sdk = temp.resolve("sdk");
        jdk = temp.resolve("jdk");
        toolLog = temp.resolve("tools.log");

        script(jdk.resolve("bin/java"), "exit 0");
        j.jenkins.setJDKs(List.of(new JDK("job-jdk", jdk.toString())));

        AndroidEmulator.DescriptorImpl descriptor =
                j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class);
        descriptor.androidHome = sdk.toString();
        descriptor.shouldInstallSdk = true;
        descriptor.shouldKeepInWorkspace = true;
    }

    @Test
    void emulatorSetupUsesJdkOfJob() throws Exception {
        createCurrentSdk();

        runEmulatorJob();

        assertToolsUsedJdkOfJob("avdmanager list", "sdkmanager --sdk_root", "avdmanager create");
    }

    @Test
    void emulatorSetupUsesPathAdditionsOfBuild() throws Exception {
        createCurrentSdk();
        Path tool = temp.resolve("tool");
        script(tool.resolve("java"), "exit 0");

        runEmulatorJob(new PathAddition(tool.toString()));

        assertThat(Files.readAllLines(toolLog))
                .anyMatch(call -> call.startsWith("avdmanager create"))
                .allSatisfy(call -> assertThat(call).endsWith(" java=" + tool.resolve("java")));
    }

    @Test
    void avdIsCreatedWhereThePluginLooksForIt() throws Exception {
        createCurrentSdk();
        String elsewhere = temp.resolve("elsewhere").toString();
        j.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new Entry("ANDROID_SDK_HOME", elsewhere),
                new Entry("ANDROID_AVD_HOME", elsewhere),
                new Entry("ANDROID_USER_HOME", elsewhere)));

        FreeStyleBuild build = runEmulatorJob();

        assertThat(temp.resolve("elsewhere")).doesNotExist();
        assertThat(build.getWorkspace().child(".android/avd").list("*.avd/config.ini")).hasSize(1);
    }

    @Test
    void emulatorStartsWhereThePluginCreatedTheAvd() throws Exception {
        createCurrentSdk();
        Path environment = recordEmulatorEnvironment();
        String elsewhere = temp.resolve("elsewhere").toString();
        setAvdLocation(elsewhere);

        FreeStyleBuild build = runEmulatorJob();

        String workspace = build.getWorkspace().getRemote();
        assertThat(Files.readAllLines(environment)).isNotEmpty().containsOnly(
                workspace + "|" + workspace + "/.android/|" + workspace + "/.android/avd/");
    }

    @Test
    void existingAvdIsStartedWhereTheBuildSaysItIs() throws Exception {
        createCurrentSdk();
        Path environment = recordEmulatorEnvironment();
        String elsewhere = temp.resolve("elsewhere").toString();
        setAvdLocation(elsewhere);
        Path avd = temp.resolve("elsewhere/.android/avd");
        Files.createDirectories(avd.resolve("mine.avd"));
        Files.writeString(avd.resolve("mine.ini"), "target=android-21\n");
        Files.writeString(avd.resolve("mine.avd/config.ini"), "");
        FreeStyleProject project = createJob();
        AndroidEmulator emulator = new AndroidEmulator("mine", null, null, null, null, null,
                null, false, false, false, false, 0, 0, null, null, null, null, null);
        emulator.setAdbTimeout(1); // Without a timeout, the plugin waits forever for the emulator
        project.getBuildWrappersList().add(emulator);

        project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);

        assertThat(Files.readAllLines(environment)).isNotEmpty()
                .containsOnly(elsewhere + "|" + elsewhere + "|" + elsewhere);
    }

    private Path recordEmulatorEnvironment() throws IOException {
        Path log = temp.resolve("emulator.log");
        script(sdk.resolve("emulator/emulator"),
                "echo \"$ANDROID_SDK_HOME|$ANDROID_EMULATOR_HOME|$ANDROID_AVD_HOME\" >> '" + log + "'");
        return log;
    }

    private void setAvdLocation(String directory) {
        j.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new Entry("ANDROID_SDK_HOME", directory),
                new Entry("ANDROID_EMULATOR_HOME", directory),
                new Entry("ANDROID_AVD_HOME", directory)));
    }

    @Test
    void emulatorSetupUnsetsVariablesTheBuildLeavesEmpty() throws Exception {
        assumeThat(System.getenv("HOME")).isNotEmpty();
        createCurrentSdk();
        Path home = temp.resolve("home.log");
        Path avdManager = sdk.resolve("cmdline-tools/bin/avdmanager");
        String createsAvd = Files.readString(avdManager);
        script(avdManager, "[ \"$1\" != create ] || echo \"${HOME-unset}\" >> '" + home + "'", createsAvd);
        j.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(new Entry("HOME", "")));

        runEmulatorJob();

        assertThat(Files.readAllLines(home)).isNotEmpty().containsOnly("unset");
    }

    @Test
    void projectPrerequisitesUseJdkOfJob() throws Exception {
        createCurrentSdk();
        FreeStyleProject project = createJob();
        project.setScm(new SingleFileSCM("project.properties", "target=android-21\n"));
        project.getBuildersList().add(new ProjectPrerequisitesInstaller());

        project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);

        assertToolsUsedJdkOfJob("avdmanager list", "sdkmanager --sdk_root");
    }

    @Test
    void projectUpdateUsesJdkOfJob() throws Exception {
        createLegacySdk();
        FreeStyleProject project = createJob();
        project.setScm(new SingleFileSCM("project.properties", "target=android-21\n"));
        project.getBuildersList().add(new UpdateProjectBuilder());

        project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);

        assertToolsUsedJdkOfJob("android list", "android update sdk", "android update project");
    }

    @Test
    void emulatorStartsThroughLinkWhenWorkspaceHasComma() throws Exception {
        createCurrentSdk();
        Path environment = recordEmulatorEnvironment();

        MatrixRun run = runMatrixJob(temp.resolve("ws") + "/${JOB_NAME}", null);

        String workspace = run.getWorkspace().getRemote();
        assertThat(workspace).contains("density=160,os=5.0");
        j.assertLogNotContains("there is a comma", run);
        String home = homeOfEmulator(environment);
        assertThat(home).doesNotContain(",");
        assertThat(Path.of(home).toRealPath()).isEqualTo(Path.of(workspace).toRealPath());
        assertThat(run.getWorkspace().child(".android/avd").list("*.avd/config.ini")).hasSize(1);
    }

    @Test
    void avdFromBeforeTheLinkIsStartedThroughIt() throws Exception {
        createCurrentSdk();
        Path environment = recordEmulatorEnvironment();
        MatrixRun run = runMatrixJob(temp.resolve("ws") + "/${JOB_NAME}", null);
        FilePath avdFile = run.getWorkspace().child(".android/avd").list("*.ini")[0];
        String linked = avdFile.readToString();
        String home = homeOfEmulator(environment);
        assertThat(linked).startsWith("path=" + home + "/.android/avd/");
        avdFile.write(linked.replace(home, run.getWorkspace().getRemote()), "UTF-8");
        Files.delete(environment);

        MatrixProject project = (MatrixProject) run.getParent().getParent();
        project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);

        assertThat(homeOfEmulator(environment)).isEqualTo(home);
        assertThat(avdFile.readToString()).isEqualTo(linked);
    }

    @Test
    void newAvdUsesLinkWhenHomeOfAgentHasComma() throws Exception {
        createCurrentSdk();
        j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class).shouldKeepInWorkspace = false;
        Path environment = recordEmulatorEnvironment();
        Path agentHome = temp.resolve("home,1");
        FreeStyleProject project = createJob();
        project.setAssignedNode(j.createSlave("agent", null, new EnvVars("ANDROID_SDK_HOME", agentHome.toString())));
        project.getBuildWrappersList().add(createEmulator("5.0", "160"));

        FreeStyleBuild build = project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);

        j.assertLogContains("Starting Android emulator", build);
        String home = homeOfEmulator(environment);
        assertThat(home).doesNotContain(",");
        FilePath[] avds = new FilePath(agentHome.toFile()).child(".android/avd").list("*.ini");
        assertThat(avds).hasSize(1);
        assertThat(avds[0].readToString()).startsWith("path=" + home + "/.android/avd/");
    }

    @Test
    void commaIsReportedWithoutLink() throws Exception {
        createCurrentSdk();
        Files.writeString(j.jenkins.getRootDir().toPath().resolve("android-emulator-homes"), "not a folder");

        MatrixRun run = runMatrixJob(temp.resolve("ws") + "/${JOB_NAME}", null);

        j.assertLogContains("there is a comma in the path of its files: " + run.getWorkspace().getRemote(), run);
    }

    /** Every start of the emulator must have used the same home. */
    private static String homeOfEmulator(Path environment) throws IOException {
        List<String> homes = Files.readAllLines(environment).stream().distinct().toList();
        assertThat(homes).hasSize(1);
        String home = homes.get(0).split("\\|")[0];
        assertThat(homes.get(0)).isEqualTo(home + "|" + home + "/.android/|" + home + "/.android/avd/");
        return home;
    }

    @Test
    void matrixJobHasNoCommaInWorkspaceByDefault() throws Exception {
        createCurrentSdk();

        j.assertLogNotContains("there is a comma", runMatrixJob(null, null));
    }

    @Test
    void matrixJobHasNoCommaInWorkspaceWithShortCombination() throws Exception {
        createCurrentSdk();

        j.assertLogNotContains("there is a comma",
                runMatrixJob(temp.resolve("ws").toString(), "${SHORT_COMBINATION}"));
    }

    private MatrixRun runMatrixJob(String workspace, String childWorkspace) throws Exception {
        MatrixProject project = j.createProject(MatrixProject.class);
        project.setAxes(new AxisList(new Axis("density", "160"), new Axis("os", "5.0")));
        project.setCustomWorkspace(workspace);
        project.setChildCustomWorkspace(childWorkspace);
        project.getBuildWrappersList().add(createEmulator("${os}", "${density}"));
        MatrixRun run = project.scheduleBuild2(0).get(60, TimeUnit.SECONDS).getExactRuns().get(0);
        j.assertLogContains("Starting Android emulator", run);
        return run;
    }

    private static AndroidEmulator createEmulator(String osVersion, String density) {
        AndroidEmulator emulator = new AndroidEmulator(null, osVersion, density, "WVGA", null, null,
                null, false, false, false, false, 0, 0, null, "x86", null, null, null);
        emulator.setAdbTimeout(1); // Without a timeout, the plugin waits forever for the emulator
        return emulator;
    }

    @Test
    void sdkManagerUsesProxyOfJenkins() throws Exception {
        createCurrentSdk();
        script(sdk.resolve("cmdline-tools/bin/sdkmanager"), "echo \"$*\" >> '" + toolLog + ".args'");
        j.jenkins.setProxy(new ProxyConfiguration("proxy.example.com", 3128));

        runEmulatorJob();

        assertThat(Files.readAllLines(temp.resolve("tools.log.args")))
                .anyMatch(call -> call.contains("system-images"))
                .allSatisfy(call -> assertThat(call)
                        .contains("--proxy=http --proxy_host=proxy.example.com --proxy_port=3128 "));
    }

    @Test
    void sdkManagerConnectsDirectlyToExcludedHost() throws Exception {
        createCurrentSdk();
        script(sdk.resolve("cmdline-tools/bin/sdkmanager"), "echo \"$*\" >> '" + toolLog + ".args'");
        j.jenkins.setProxy(new ProxyConfiguration("proxy.example.com", 3128, null, null, "*.google.com"));

        runEmulatorJob();

        assertThat(Files.readAllLines(temp.resolve("tools.log.args")))
                .isNotEmpty().noneMatch(call -> call.contains("proxy"));
    }

    @Test
    void legacyToolUsesProxyOfJenkins() throws Exception {
        createLegacySdk();
        script(sdk.resolve("tools/android"), "echo \"$*\" >> '" + toolLog + ".args'");
        j.jenkins.setProxy(new ProxyConfiguration("proxy.example.com", 3128));
        FreeStyleProject project = createJob();
        project.setScm(new SingleFileSCM("project.properties", "target=android-21\n"));
        project.getBuildersList().add(new ProjectPrerequisitesInstaller());

        project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);

        assertThat(Files.readAllLines(temp.resolve("tools.log.args")))
                .anyMatch(call -> call.matches("update sdk .* --proxy-host proxy.example.com --proxy-port 3128"))
                .filteredOn(call -> call.startsWith("list target")).noneMatch(call -> call.contains("proxy"));
    }

    @Test
    void emulatorStartsWithoutResolution() throws Exception {
        createCurrentSdk();
        Path arguments = temp.resolve("arguments");
        script(sdk.resolve("emulator/emulator"), "echo \"$*\" >> '" + arguments + "'");
        FreeStyleProject project = createJob();
        AndroidEmulator emulator = new AndroidEmulator(null, "5.0", "160", "", null, null,
                null, false, false, false, false, 0, 0, null, "x86", "pixel", null, null);
        emulator.setAdbTimeout(1);
        project.getBuildWrappersList().add(emulator);

        FreeStyleBuild build = project.scheduleBuild2(0).get(60, TimeUnit.SECONDS);

        j.assertLogContains("Starting Android emulator", build);
        assertThat(Files.readAllLines(arguments)).anyMatch(line -> line.contains("-avd hudson_en-US_160_default_"))
                .noneMatch(line -> line.contains("-skin"));
    }

    private FreeStyleProject createJob() throws IOException {
        FreeStyleProject project = j.createFreeStyleProject();
        project.setJDK(j.jenkins.getJDK("job-jdk"));
        return project;
    }

    /** Runs a job that creates an emulator. The stub emulator exits at once, so it never boots. */
    private FreeStyleBuild runEmulatorJob(Action... actions) throws Exception {
        FreeStyleProject project = createJob();
        project.getBuildWrappersList().add(createEmulator("5.0", "160"));
        FreeStyleBuild build = project.scheduleBuild2(0, new Cause.UserIdCause(), actions).get(60, TimeUnit.SECONDS);
        j.assertLogContains("Starting Android emulator", build);
        return build;
    }

    private void assertToolsUsedJdkOfJob(String... expectedCommands) throws IOException {
        List<String> calls = Files.readAllLines(toolLog);
        for (String command : expectedCommands) {
            assertThat(calls).anyMatch(call -> call.startsWith(command));
        }
        String expected = "JAVA_HOME=" + jdk + " java=" + jdk.resolve("bin/java");
        assertThat(calls).allSatisfy(call -> assertThat(call).endsWith(expected));
    }

    /** Creates an SDK that the plugin sees as the version it would otherwise install itself. */
    private void createCurrentSdk() throws IOException {
        createDirectories("emulator", "platform-tools", "tools/bin", "platforms/android-21");
        Files.writeString(sdk.resolve("tools/source.properties"),
                "Pkg.Revision=2.1\nPkg.Path=cmdline-tools;2.1\n");
        script(sdk.resolve("platform-tools/adb"), "exit 0");
        script(sdk.resolve("emulator/emulator"), "exit 0");
        script(sdk.resolve("cmdline-tools/bin/sdkmanager"), recordCall());
        // Like the real tool, prefer ANDROID_AVD_HOME over ANDROID_SDK_HOME
        script(sdk.resolve("cmdline-tools/bin/avdmanager"), recordCall(),
                "[ \"$1\" = create ] || exit 0",
                "while [ \"$1\" != -n ]; do shift; done",
                "avd=\"${ANDROID_AVD_HOME:-${ANDROID_SDK_HOME:-$HOME}/.android/avd}/$2.avd\"",
                "mkdir -p \"$avd\" && : > \"$avd/config.ini\"",
                "printf 'path=%s\\ntarget=android-21\\n' \"$avd\" > \"${avd%.avd}.ini\"");
    }

    private void createLegacySdk() throws IOException {
        createDirectories("platform-tools", "tools", "platforms/android-21");
        Files.writeString(sdk.resolve("tools/source.properties"), "Pkg.Revision=25.2.5\nPkg.Path=tools\n");
        script(sdk.resolve("platform-tools/adb"), "exit 0");
        script(sdk.resolve("tools/emulator"), "exit 0");
        script(sdk.resolve("tools/android"), recordCall());
    }

    private void createDirectories(String... names) throws IOException {
        for (String name : names) {
            Files.createDirectories(sdk.resolve(name));
        }
    }

    private String recordCall() {
        return "echo \"$(basename \"$0\") $1 $2 JAVA_HOME=$JAVA_HOME java=$(command -v java)\" >> '" + toolLog + "'";
    }

    private static void script(Path path, String... lines) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "#!/bin/sh\n" + String.join("\n", lines) + "\n");
        File file = path.toFile();
        assertThat(file.setExecutable(true)).isTrue();
    }

    /** Adds a directory to the PATH of a build, in the way that other plugins do. */
    private static final class PathAddition extends InvisibleAction implements EnvironmentContributingAction {
        private final String directory;

        PathAddition(String directory) {
            this.directory = directory;
        }

        @Override
        public void buildEnvironment(Run<?, ?> run, EnvVars env) {
            env.put("PATH+TOOL", directory);
        }
    }
}
