package jenkins.plugin.android.emulator.sdk.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import jenkins.plugin.android.emulator.sdk.cli.SDKPackages.SDKPackage;

class SDKManagerCLIBuilderTest {

    @Test
    void test_list_parse() throws Exception {
        try (InputStream is = this.getClass().getResourceAsStream("sdkmanager_list.out")) {
            SDKPackages packages = new SDKManagerCLIBuilder.ListPackagesParser().parse(is);
            assertThat(packages.getAvailable()).isNotEmpty().hasSize(236).allMatch(p -> p.getId() != null, "Name is null");
            assertThat(packages.getInstalled()).isNotEmpty().hasSize(6).allMatch(p -> p.getId() != null, "Name is null");
            assertThat(packages.getUpdates()).isNotEmpty().hasSize(1).allMatch(p -> p.getId() != null, "Name is null");
        }
    }

    @Test
    void listOfCommandLineTools24IsParsed() throws Exception {
        try (InputStream is = this.getClass().getResourceAsStream("sdkmanager_24_list.out")) {
            SDKPackages packages = new SDKManagerCLIBuilder.ListPackagesParser().parse(is);

            assertThat(packages.getInstalled()).extracting(SDKPackage::getId).containsExactly(
                    "build-tools;34.0.0", "cmdline-tools;latest", "emulator", "platform-tools",
                    "platforms;android-34", "system-images;android-34;default;x86_64");
            assertThat(packages.getInstalled().get(2).getVersion()).isEqualTo(new Version("37.3.10"));
            assertThat(packages.getInstalled().get(2).getDescription()).isEqualTo("Android Emulator");
            assertThat(packages.getAvailable()).hasSize(170);
            assertThat(packages.getAvailable()).filteredOn(p -> "build-tools;28.0.0-rc1".equals(p.getId()))
                    .singleElement().satisfies(p -> assertThat(p.getVersion().getQualifier()).isEqualTo("rc.1"));
            assertThat(packages.getUpdates()).isEmpty();
        }
    }

    @Test
    void emptySdkHasNoInstalledPackages() throws Exception {
        String output = "Installed packages:\n  (no installed packages)\nAvailable packages:\n"
                + "  emulator    37.3.10    Android Emulator\n";

        SDKPackages packages = new SDKManagerCLIBuilder.ListPackagesParser()
                .parse(new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8)));

        assertThat(packages.getInstalled()).isEmpty();
        assertThat(packages.getAvailable()).extracting(SDKPackage::getId).containsExactly("emulator");
    }

    @Test
    void test_sort_packages() {
        SDKPackage p1 = new SDKPackage();
        p1.setId("test");
        p1.setVersion(new Version("1.0.0 rc1"));

        SDKPackage p2 = new SDKPackage();
        p2.setId("test");
        p2.setVersion(new Version("1.0.0"));

        SDKPackage p3 = new SDKPackage();
        p3.setId("notest");
        p3.setVersion(new Version("1.0.0 rc1"));

        assertThat(p1).isLessThan(p2).isGreaterThan(p3);
    }
}
