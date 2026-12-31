package jenkins.plugin.android.emulator;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.FilePath;
import hudson.remoting.VirtualChannel;
import java.io.IOException;
import java.io.Serializable;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import jenkins.security.MasterToSlaveCallable;

/**
 * Free ports for one emulator. They are reserved until {@link #close()}, so that two emulators that
 * start at the same time do not get the same ones. After that the emulator itself uses them.
 */
final class EmulatorPorts implements AutoCloseable {

    /** The range where {@code adb} expects emulators starts here. Each one uses two ports. */
    private static final int FIRST_CONSOLE_PORT = 5554;
    private static final int LAST_CONSOLE_PORT = 5680;
    private static final int FIRST_REPORT_PORT = 55000;
    private static final int LAST_REPORT_PORT = 55100;

    /** Reserved ports of each node. Lock the set to use it, so that a slow node does not block the others. */
    private static final Map<VirtualChannel, Set<Integer>> RESERVED = new WeakHashMap<>();

    private final Set<Integer> reserved;
    private final int consolePort;
    private final int reportPort;

    private EmulatorPorts(Set<Integer> reserved, int[] ports) {
        this.reserved = reserved;
        this.consolePort = ports[0];
        this.reportPort = ports[1];
    }

    static EmulatorPorts reserve(@NonNull FilePath workspace) throws IOException, InterruptedException {
        Set<Integer> reserved;
        synchronized (RESERVED) {
            reserved = RESERVED.computeIfAbsent(workspace.getChannel(), c -> new HashSet<>());
        }
        synchronized (reserved) {
            EmulatorPorts ports = new EmulatorPorts(reserved, workspace.act(new FindFreePorts(new HashSet<>(reserved))));
            reserved.add(ports.consolePort);
            reserved.add(ports.reportPort);
            return ports;
        }
    }

    int getConsolePort() {
        return consolePort;
    }

    int getAdbPort() {
        return consolePort + 1;
    }

    /** The port where the emulator reports that it has started. */
    int getReportPort() {
        return reportPort;
    }

    @Override
    public void close() {
        synchronized (reserved) {
            reserved.remove(consolePort);
            reserved.remove(reportPort);
        }
    }

    private static final class FindFreePorts extends MasterToSlaveCallable<int[], IOException>
            implements Serializable {

        private static final long serialVersionUID = 1L;

        private final HashSet<Integer> reserved;

        private FindFreePorts(HashSet<Integer> reserved) {
            this.reserved = reserved;
        }

        @Override
        public int[] call() throws IOException {
            return new int[] {find(FIRST_CONSOLE_PORT, LAST_CONSOLE_PORT, 2), find(FIRST_REPORT_PORT, LAST_REPORT_PORT, 1)};
        }

        private int find(int first, int last, int count) throws IOException {
            for (int port = first; port <= last; port += count) {
                if (!reserved.contains(port) && isFree(port) && (count == 1 || isFree(port + 1))) {
                    return port;
                }
            }
            throw new IOException(Messages.noFreePort(first, last));
        }

        private static boolean isFree(int port) {
            try (ServerSocket socket = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
                return true;
            } catch (IOException inUse) {
                return false;
            }
        }
    }
}
