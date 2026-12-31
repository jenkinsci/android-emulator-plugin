package hudson.plugins.android_emulator.sdk.cli;

import hudson.plugins.android_emulator.constants.AndroidKeyEvent;

/**
 * Commands which are run via 'adb shell' command on a specified device
 */
public interface AdbShellCommands {
    SdkCliCommand getListProcessesCommand(final String deviceSerial);

    SdkCliCommand getWaitForDeviceStartupCommand(final String deviceSerial);
    String getWaitForDeviceStartupExpectedAnswer();

    SdkCliCommand getClearMainLogCommand(final String deviceSerial);

    /**
     * @deprecated use {@link #getLogcatCommand(String, String)}
     */
    @Deprecated
    SdkCliCommand getSetLogCatFormatToTimeCommand(final String deviceSerial);

    /**
     * Prints the log of the device until the command is stopped.
     *
     * @param deviceSerial device to run adb command on
     * @param arguments what to pass to {@code logcat}, such as the format and filters
     */
    SdkCliCommand getLogcatCommand(final String deviceSerial, final String arguments);
    SdkCliCommand getLogMessageCommand(final String deviceSerial, final String logMessage);

    SdkCliCommand getSendKeyEventCommand(final String deviceSerial, final AndroidKeyEvent keyEvent);
    SdkCliCommand getSendBackKeyEventCommand(final String deviceSerial);

    SdkCliCommand getDismissKeyguardCommand(final String deviceSerial);

    SdkCliCommand getMonkeyInputCommand(final String deviceSerial,
            final long seedValue, final int throttleMs,
            final String extraArgs, final int eventCount);

    /** Writes a picture of the screen, in PNG format, to standard output. Needs Android 5.0 or later. */
    SdkCliCommand getScreenshotCommand(final String deviceSerial);
}
