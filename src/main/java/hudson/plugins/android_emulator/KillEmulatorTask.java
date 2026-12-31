package hudson.plugins.android_emulator;

import hudson.util.ProcessTree;
import hudson.util.ProcessTree.OSProcess;
import jenkins.security.MasterToSlaveCallable;

/** Kills the processes of one emulator by force, on the machine where they run. */
final class KillEmulatorTask extends MasterToSlaveCallable<Void, RuntimeException> {

    /** Environment variable that marks the processes of an emulator. Child processes inherit it. */
    static final String COOKIE = "JENKINS_ANDROID_EMULATOR_COOKIE";

    private static final long serialVersionUID = 1L;

    private final String cookie;

    KillEmulatorTask(String cookie) {
        this.cookie = cookie;
    }

    @Override
    public Void call() {
        for (OSProcess process : ProcessTree.get()) {
            if (cookie.equals(process.getEnvironmentVariables().get(COOKIE))) {
                ProcessHandle.of(process.getPid()).ifPresent(ProcessHandle::destroyForcibly);
            }
        }
        return null;
    }
}
