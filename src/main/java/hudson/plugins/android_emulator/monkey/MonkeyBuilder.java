package hudson.plugins.android_emulator.monkey;

import hudson.Extension;
import hudson.FilePath;
import hudson.Functions;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.Descriptor;
import hudson.model.TaskListener;
import hudson.plugins.android_emulator.BuildNodeUnavailableException;
import hudson.plugins.android_emulator.Messages;
import hudson.plugins.android_emulator.builder.AbstractBuilder;
import hudson.plugins.android_emulator.sdk.AndroidSdk;
import hudson.plugins.android_emulator.sdk.cli.SdkCliCommand;
import hudson.plugins.android_emulator.sdk.cli.SdkCliCommandFactory;
import hudson.plugins.android_emulator.util.Utils;
import hudson.tasks.Builder;
import net.sf.json.JSONObject;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.StaplerRequest;
import org.kohsuke.stapler.export.Exported;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static hudson.Util.fixEmptyAndTrim;
import static hudson.Util.fixNull;
import static hudson.plugins.android_emulator.AndroidEmulator.log;

public class MonkeyBuilder extends AbstractBuilder {

    /** File to write monkey results to if none specified. */
    private static final String DEFAULT_OUTPUT_FILENAME = "monkey.txt";

    /** How long to wait for a screenshot. */
    private static final long SCREENSHOT_TIMEOUT_MS = 30 * 1000L;

    /** First bytes of every PNG file. */
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};

    /** Random if string radom is used as seed */
    private static Random random;

    /** File to write monkey results to. */
    @Exported
    public final String filename;

    /** Package ID to restrict the monkey to. */
    @Exported
    public final String packageId;

    /** How many events to perform. */
    @Exported
    public final int eventCount;

    /** How many milliseconds between each event. */
    @Exported
    public final int throttleMs;

    /** Seed value for the random number generator. Number, "random", or "timestamp". */
    @Exported
    public final String seed;

    /** Categories to restrict the monkey to. */
    @Exported
    public final String categories;

    /** Extra command line parameters to pass to monkey. */
    @Exported
    public final String extraParameters;

    /** Whether to take a screenshot if the monkey does not finish. */
    private boolean screenshotOnFailure;

    @DataBoundConstructor
    public MonkeyBuilder(String filename, String packageId, Integer eventCount, Integer throttleMs, String seed,
            String categories, String extraParameters) {
        this.filename = fixEmptyAndTrim(filename);
        this.packageId = fixEmptyAndTrim(packageId);
        this.eventCount = eventCount == null ? 0 : Math.abs(eventCount);
        this.throttleMs = throttleMs == null ? 0 : Math.abs(throttleMs);
        this.seed = fixEmptyAndTrim(seed) == null ? null : seed.trim().toLowerCase(Locale.ROOT);
        this.categories = fixEmptyAndTrim(categories);
        this.extraParameters = fixEmptyAndTrim(extraParameters);
    }

    @Exported
    public boolean isScreenshotOnFailure() {
        return screenshotOnFailure;
    }

    @DataBoundSetter
    public void setScreenshotOnFailure(boolean screenshotOnFailure) {
        this.screenshotOnFailure = screenshotOnFailure;
    }

    @Override
    public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
            throws InterruptedException, IOException {
        final PrintStream logger = listener.getLogger();

        // Discover Android SDK
        AndroidSdk androidSdk = getAndroidSdk(build, launcher, listener);
        if (androidSdk == null) {
            return false;
        }

        // Build list of arguments for monkey
        StringBuilder cmdArgs = new StringBuilder();
        List<String> packageNamesLog = new ArrayList<String>();
        final String expandedPackageId = Utils.expandVariables(build, listener, packageId);
        addArguments(expandedPackageId, "-p", cmdArgs, packageNamesLog);

        List<String> categoryNamesLog = new ArrayList<String>();
        final String expandedCategory = Utils.expandVariables(build, listener, categories);
        addArguments(expandedCategory, "-c", cmdArgs, categoryNamesLog);

        final long seedValue = parseSeed(seed);
        final String expandedExtraParams = fixNull(Utils.expandVariables(build, listener, extraParameters));
        final String monkeyArgs = cmdArgs.toString() + " "  + expandedExtraParams;
        final String deviceIdentifier = getDeviceIdentifier(build, listener);
        final SdkCliCommand adbMonkeyCmd = SdkCliCommandFactory.getAdbShellCommandForAPILevel(0)
                .getMonkeyInputCommand(deviceIdentifier, seedValue, throttleMs, monkeyArgs, eventCount);

        // Determine output filename
        String outputFile;
        if (filename == null) {
            outputFile = DEFAULT_OUTPUT_FILENAME;
        } else {
            outputFile = Utils.expandVariables(build, listener, filename);
        }

        // Start monkeying around
        final FilePath workspace = build.getWorkspace();
        if (workspace == null) {
            throw new BuildNodeUnavailableException();
        }
        final OutputStream monkeyOutput = workspace.child(outputFile).write();
        try {
            log(logger, Messages.STARTING_MONKEY(packageNamesLog, eventCount, seedValue, categoryNamesLog));
            Utils.runAndroidTool(launcher, build.getEnvironment(TaskListener.NULL), monkeyOutput,
                    logger, androidSdk, adbMonkeyCmd, null);
        } finally {
            if (monkeyOutput != null) {
                monkeyOutput.close();
            }
        }

        if (screenshotOnFailure
                && !MonkeyRecorder.hasMonkeyFinished(workspace.child(outputFile).readToString())) {
            takeScreenshot(build, launcher, listener, androidSdk, deviceIdentifier,
                    workspace.child(getScreenshotFilename(outputFile)));
        }

        return true;
    }

    /** Saves what is on the screen. Only logs a problem, because it must not hide the result of the monkey. */
    private static void takeScreenshot(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener,
            AndroidSdk androidSdk, String deviceIdentifier, FilePath screenshot)
            throws IOException, InterruptedException {
        final PrintStream logger = listener.getLogger();
        final SdkCliCommand command = SdkCliCommandFactory.getAdbShellCommandForAPILevel(0)
                .getScreenshotCommand(deviceIdentifier);
        try (OutputStream output = screenshot.write()) {
            Utils.runAndroidTool(launcher, build.getEnvironment(TaskListener.NULL), output, logger,
                    androidSdk, command, null, SCREENSHOT_TIMEOUT_MS);
        }
        if (isPng(screenshot)) {
            log(logger, Messages.MONKEY_SCREENSHOT_SAVED(screenshot));
        } else {
            screenshot.delete();
            log(logger, Messages.MONKEY_SCREENSHOT_FAILED());
        }
    }

    /** Old devices write an error message to standard output instead of a picture. */
    private static boolean isPng(FilePath file) throws IOException, InterruptedException {
        try (InputStream input = file.read()) {
            return Arrays.equals(input.readNBytes(PNG_SIGNATURE.length), PNG_SIGNATURE);
        }
    }

    /** Puts the screenshot next to the output, for example {@code out/monkey.png} for {@code out/monkey.txt}. */
    static String getScreenshotFilename(String outputFile) {
        return outputFile.replaceFirst("\\.[^./\\\\]*$", "") + ".png";
    }

    /**
     * Turns a comma-separated string into a list of command line arguments.
     *
     * @param parameters The user-provided argument string, after variable expansion.
     * @param flag The command line flag to insert between each valid argument.
     * @param argsOut StringBuilder to append valid arguments to.
     * @param names List to append valid arguments to for later logging.
     */
    private static void addArguments(String parameters, String flag, StringBuilder argsOut, List<String> names) {
        // No input, nothing to do
        if (parameters == null) {
            return;
        }

        for (String arg : parameters.split(",")) {
            // Ignore empty values, or variables that failed to be expanded
            arg = fixEmptyAndTrim(arg);
            if (arg == null || arg.contains("$")) {
                continue;
            }

            // Append flag and the given argument to the list
            argsOut.append(' ');
            argsOut.append(flag);
            argsOut.append(' ');
            argsOut.append(arg);
            names.add(arg);
        }
    }

    private static long parseSeed(String seed) {
        long seedValue;
        if ("random".equals(seed)) {
            seedValue = getNextLongFromRandom();
        } else if ("timestamp".equals(seed)) {
            seedValue = System.currentTimeMillis();
        } else if (seed != null) {
            try {
                seedValue = Long.parseLong(seed);
            } catch (NumberFormatException e) {
                seedValue = 0;
            }
        } else {
            seedValue = 0;
        }
        return seedValue;
    }

    @SuppressFBWarnings(value = "DMI_RANDOM_USED_ONLY_ONCE")
    private static synchronized long getNextLongFromRandom() {
        if (random == null) {
            random = new Random();
        }
        return random.nextLong();
    }

    @Extension
    public static final class DescriptorImpl extends Descriptor<Builder> implements Serializable {

        private static final long serialVersionUID = 1L;

        public DescriptorImpl() {
            super(MonkeyBuilder.class);
            load();
        }

        @Override
        public boolean configure(final StaplerRequest req, final JSONObject formData) {
            save();
            return true;
        }

        @Override
        public String getHelpFile() {
            return Functions.getResourcePath() + "/plugin/android-emulator/help-runMonkey.html";
        }

        @Override
        public String getDisplayName() {
            return Messages.RUN_MONKEY();
        }

    }

}
