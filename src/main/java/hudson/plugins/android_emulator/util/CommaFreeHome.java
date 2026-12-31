package hudson.plugins.android_emulator.util;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.FilePath;
import hudson.Functions;
import hudson.Util;
import hudson.model.Computer;
import hudson.model.Node;
import hudson.remoting.VirtualChannel;
import jenkins.MasterToSlaveFileCallable;

/**
 * Gives a home folder of the emulator a path without commas. The emulator puts
 * the paths of its files in an option of QEMU, where a comma ends the path.
 */
public final class CommaFreeHome {

    private static final Logger LOGGER = Logger.getLogger(CommaFreeHome.class.getName());

    private CommaFreeHome() {
    }

    /**
     * Returns the given folder, or a link to it if there is a comma in its path.
     * The link is in the root folder of the node, where other users can't
     * replace it, and later builds use it again.
     *
     * @param home the folder that has the .android folder in it
     * @return the same folder if it needs no link, or can't have one
     */
    public static FilePath of(@NonNull FilePath home) throws InterruptedException {
        if (home.getRemote().indexOf(',') < 0) {
            return home;
        }
        Computer computer = home.toComputer();
        Node node = computer == null ? null : computer.getNode();
        FilePath root = node == null ? null : node.getRootPath();
        if (root == null || root.getRemote().indexOf(',') >= 0) {
            return home;
        }
        FilePath links = root.child("android-emulator-homes");
        FilePath link = links.child(Util.getDigestOf(home.getRemote()));
        try {
            return home.act(new CreateLink(links.getRemote(), link.getName())) ? link : home;
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Could not link " + link + " to " + home, e);
            return home;
        }
    }

    private static final class CreateLink extends MasterToSlaveFileCallable<Boolean> {

        private static final long serialVersionUID = 1L;

        private final String folder;
        private final String name;

        CreateLink(String folder, String name) {
            this.folder = folder;
            this.name = name;
        }

        @Override
        public Boolean invoke(File home, VirtualChannel channel) throws IOException {
            if (Functions.isWindows()) {
                return false; // Links need a special permission there
            }
            Path target = home.toPath();
            Path links = Path.of(folder);
            Path link = links.resolve(name);
            Files.createDirectories(target);
            Files.createDirectories(links);
            try {
                Files.createSymbolicLink(link, target);
            } catch (FileAlreadyExistsException e) {
                if (!Files.isSymbolicLink(link) || !Files.readSymbolicLink(link).equals(target)) {
                    throw e;
                }
            }
            updateExistingAvds(target, link);
            return true;
        }

        /** An AVD from before the link has the path with the comma in its .ini file. */
        private void updateExistingAvds(Path home, Path link) throws IOException {
            Path avds = home.resolve(".android/avd");
            if (!Files.isDirectory(avds)) {
                return;
            }
            String oldPath = "path=" + home + "/";
            try (DirectoryStream<Path> files = Files.newDirectoryStream(avds, "*.ini")) {
                for (Path file : files) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    if (lines.stream().anyMatch(line -> line.startsWith(oldPath))) {
                        Files.write(file, lines.stream()
                                .map(line -> line.startsWith(oldPath)
                                        ? "path=" + link + "/" + line.substring(oldPath.length()) : line)
                                .collect(Collectors.toList()), StandardCharsets.UTF_8);
                    }
                }
            }
        }
    }
}
