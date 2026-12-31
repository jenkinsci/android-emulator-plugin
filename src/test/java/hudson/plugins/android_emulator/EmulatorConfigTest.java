package hudson.plugins.android_emulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import hudson.plugins.android_emulator.sdk.Tool;
import org.junit.jupiter.api.Test;

class EmulatorConfigTest {

    // JENKINS-26338
    @Test
    void shouldSelectExecutor64WhenPassedAsExecutorAndAvdIsSelected() {
        EmulatorConfig emulatorConfigWithAvdName =
                EmulatorConfig.create("hudson_en-US_160_WVGA_android-21", "5.0", "160", "WVGA", "", "", false, false,
                        false, "", "", "", "", "emulator64-arm", "");
        assertEquals(Tool.EMULATOR64_ARM, emulatorConfigWithAvdName.getExecutable());
    }

    @Test
    void shouldSelectExecutor64WhenPassedAsExecutorAndAvdIsEmpty() {
        EmulatorConfig emulatorConfigWithNoAvdName =
                EmulatorConfig.create("", "5.0", "160", "WVGA", "", "", false, false, false, "", "", "", "",
                        "emulator64-arm", "");
        assertEquals(Tool.EMULATOR64_ARM, emulatorConfigWithNoAvdName.getExecutable());
    }

    @Test
    void resolutionIsOptional() {
        for (String resolution : new String[] {null, "", " "}) {
            assertEquals("hudson_en-US_160_default_android-34_x86_64_pixel", avdName(resolution));
        }
        assertEquals("hudson_en-US_160_WVGA_android-34_x86_64_pixel", avdName("wvga"));
        assertNull(avdName("huge"));
    }

    private static String avdName(String resolution) {
        return EmulatorConfig.getAvdName(null, "android-34", "160", resolution, null, "x86_64", "pixel", null);
    }

}
