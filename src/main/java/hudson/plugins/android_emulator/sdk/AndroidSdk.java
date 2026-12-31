package hudson.plugins.android_emulator.sdk;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.util.Map;

import com.google.common.annotations.VisibleForTesting;

import hudson.Util;
import hudson.plugins.android_emulator.util.ConfigFileUtils;
import hudson.util.VersionNumber;

public class AndroidSdk implements Serializable {

    private static final long serialVersionUID = 1L;

    /** First version in which snapshots were supported. */
    private static final int SDK_TOOLS_SNAPSHOTS = 9;

    /** First version in which we can automatically install individual SDK components. */
    private static final int SDK_AUTO_INSTALL = 14;

    /** First version in which we can programmatically install system images. */
    private static final int SDK_SYSTEM_IMAGE_INSTALL = 17;

    /** First version that recognises the "sys-img-[arch]-[tag]-[api]" format. */
    private static final int SDK_SYSTEM_IMAGE_NEW_FORMAT = 23;

    /** First version that ships the Android Emulator 2.0. */
    private static final int SDK_EMULATOR_V2 = 25;

    private static final String CMDLINE_TOOLS = "cmdline-tools";

    /** Where the Command-Line Tools can be, the directory that Google's tools use first. */
    private static final String[] CMD_TOOLS_BIN_DIRS = {
            ToolLocator.CMD_TOOLS_LATEST_BIN_DIR, ToolLocator.CMD_TOOLS_BIN_DIR
    };

    /** Describes the package that a directory of the SDK comes from. */
    private static final String SOURCE_PROPERTIES = "source.properties";

    /**
     * First version where the 'android' command is deprecated/removed
     * and fully replaced by 'avdmanager' and 'sdkmanager'
     */
    private static final String SDK_TOOLS_ANDROID_CMD_DEPRECATED = "25.3";

    /** First version that comes with the emulator 2.0 supporting the needed -ports, etc commands. */
    private static final int SDK_EMULATOR_V2_USABLE = 26;

    private final String sdkRoot;
    private final String sdkHome;
    private String sdkToolsPackage;
    private String sdkToolsVersion;
    private String sdkToolsBinDir = ToolLocator.TOOLS_BIN_DIR;

    public AndroidSdk(String root, String home) throws IOException {
        this.sdkRoot = root;
        this.sdkHome = home;
        if (hasKnownRoot()) {
            determineVersion();
        }
    }

    private void determineVersion() throws IOException {
        final File toolsProperties = new File(sdkRoot, ToolLocator.TOOLS_DIR + "/" + SOURCE_PROPERTIES);
        final String cmdLineToolsBinDir = findCommandLineTools();
        if (cmdLineToolsBinDir == null) {
            readPackage(toolsProperties);
            return;
        }

        if (toolsProperties.exists()) {
            readPackage(toolsProperties);
            if (useLegacySdkStructure()) {
                if (!hasTool("emulator/emulator", ".exe")) {
                    // The emulator is the one of the old SDK Tools, so use those for everything
                    return;
                }
                sdkToolsPackage = null;
                sdkToolsVersion = null;
            }
        }
        final File cmdLineToolsProperties =
                new File(new File(sdkRoot, cmdLineToolsBinDir).getParentFile(), SOURCE_PROPERTIES);
        if (cmdLineToolsProperties.exists()) {
            readPackage(cmdLineToolsProperties);
        }
        if (sdkToolsPackage == null) {
            sdkToolsPackage = CMDLINE_TOOLS;
        }
        sdkToolsBinDir = cmdLineToolsBinDir;
    }

    /** @return The directory in the SDK that has the Command-Line Tools, or {@code null} if it has none. */
    private String findCommandLineTools() {
        for (String directory : CMD_TOOLS_BIN_DIRS) {
            if (hasTool(directory + "/sdkmanager", ".bat")) {
                return directory;
            }
        }
        return null;
    }

    private boolean hasTool(String path, String windowsExtension) {
        return new File(sdkRoot, path).exists() || new File(sdkRoot, path + windowsExtension).exists();
    }

    private void readPackage(File propertiesFile) throws IOException {
        final Map<String, String> toolsProperties = ConfigFileUtils.parseConfigFile(propertiesFile);
        sdkToolsPackage = Util.fixEmptyAndTrim(toolsProperties.get("Pkg.Path"));
        if (sdkToolsPackage != null) {
            int indexOf = sdkToolsPackage.indexOf(';');
            if (indexOf != -1) {
                sdkToolsPackage = sdkToolsPackage.substring(0, indexOf);
            }
        }
        sdkToolsVersion = Util.fixEmptyAndTrim(toolsProperties.get("Pkg.Revision"));
    }

    public boolean hasKnownRoot() {
        return this.sdkRoot != null;
    }

    public String getSdkRoot() {
        return this.sdkRoot;
    }

    public boolean hasKnownHome() {
        return this.sdkHome != null;
    }

    public String getSdkHome() {
        return this.sdkHome;
    }

    /** @return The directory of {@code sdkmanager} and {@code avdmanager}, relative to the SDK root. */
    public String getSdkToolsBinDir() {
        return this.sdkToolsBinDir;
    }

    public String getSdkToolsVersion() {
        return this.sdkToolsVersion;
    }

    @VisibleForTesting
    void setSdkToolsVersion(String version) {
        sdkToolsVersion = version;
    }

    /** @return The major version number of the SDK tools being used, or {@code 0} if unknown. */
    public int getSdkToolsMajorVersion() {
        if (sdkToolsVersion == null) {
            return 0;
        }
        // We create this object on-demand rather than holding on to it, as VersionNumber is not Serializable
        return new VersionNumber(sdkToolsVersion).getDigitAt(0);
    }

    /**
     * Determines if the AndroidSdk supports creation of snapshots to enable persistence,
     * currently in Android Emulator v2.0 the usage of snapshots leads to an error on creation
     * of the virtual device. So this option is currently disabled.
     * @return {@code true} if this SDK supports snapshots in AVD creation
     */
    public boolean supportsSnapshots() {
        return getSdkToolsMajorVersion() >= SDK_TOOLS_SNAPSHOTS && !supportsEmulatorV2Full();
    }

    public boolean supportsComponentInstallation() {
        return hasCommandLineTools() || getSdkToolsMajorVersion() >= SDK_AUTO_INSTALL;
    }

    public boolean supportsSystemImageInstallation() {
        return hasCommandLineTools() || getSdkToolsMajorVersion() >= SDK_SYSTEM_IMAGE_INSTALL;
    }

    public boolean supportsSystemImageNewFormat() {
        return hasCommandLineTools() || getSdkToolsMajorVersion() >= SDK_SYSTEM_IMAGE_NEW_FORMAT;
    }

    /** @return {@code true} if this SDK ships the Android Emulator 2.0. */
    public boolean supportsEmulatorV2() {
        return hasCommandLineTools() || getSdkToolsMajorVersion() >= SDK_EMULATOR_V2;
    }

    /**
     * @return {@code true} if this SDK ships the Android Emulator 2.0 which supports all needed
     *  command line options used by the plugin.
     */
    public boolean supportsEmulatorV2Full() {
        return hasCommandLineTools() || getSdkToolsMajorVersion() >= SDK_EMULATOR_V2_USABLE;
    }

    /** @return {@code true} if this SDK has an emulator that supports the "-engine" flag. */
    public boolean supportsEmulatorEngineFlag() {
        return supportsEmulatorV2();
    }

    /**
     * @return {@code true} if this SDK has an emulator that supports the "-engine" flag (uses the Android
     * Emulator 2.0) but the version does not support the needed CLI arguments (-ports, -prop, report-console).
     */
    public boolean forceClassicEmulatorEngine() {
        return supportsEmulatorEngineFlag() && !supportsEmulatorV2Full();
    }

    public boolean hasCommandLineTools() {
        return CMDLINE_TOOLS.equals(sdkToolsPackage);
    }

    public boolean isAndroidCmdDeprecated() {
        return !useLegacySdkStructure();
    }

    public boolean useLegacySdkStructure() {
        if (sdkToolsVersion == null || hasCommandLineTools()) {
            return false;
        }
        final VersionNumber sdk = new VersionNumber(sdkToolsVersion);
        return sdk.isOlderThan(new VersionNumber(SDK_TOOLS_ANDROID_CMD_DEPRECATED));
    }

}
