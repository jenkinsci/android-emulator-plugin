package hudson.plugins.android_emulator;

import hudson.util.ProcessTree;
import hudson.util.ProcessTree.OSProcess;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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
        List<ProcessHandle> killed = new ArrayList<>();
        for (OSProcess process : ProcessTree.get()) {
            if (cookie.equals(process.getEnvironmentVariables().get(COOKIE))) {
                ProcessHandle.of(process.getPid()).ifPresent(handle -> {
                    handle.destroyForcibly();
                    killed.add(handle);
                });
            }
        }
        // The ports and the files of the emulator are only free once the processes are gone
        CompletableFuture.allOf(killed.stream().map(ProcessHandle::onExit).toArray(CompletableFuture[]::new))
                .completeOnTimeout(null, 5, TimeUnit.SECONDS).join();
        return null;
    }
}
