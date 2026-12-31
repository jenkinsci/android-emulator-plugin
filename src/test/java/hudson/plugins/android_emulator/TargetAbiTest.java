package hudson.plugins.android_emulator;

import static org.assertj.core.api.Assertions.assertThat;

import hudson.util.FormValidation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Checks which values the job configuration accepts as target ABI. */
@WithJenkins
class TargetAbiTest {

    @ParameterizedTest
    @ValueSource(strings = {"arm64-v8a", "google_apis/arm64-v8a", "armeabi-v7a", "x86_64"})
    void acceptsKnownAbi(String abi, JenkinsRule j) {
        assertThat(check(j, abi)).isEqualTo(FormValidation.Kind.OK);
    }

    @Test
    void rejectsUnknownAbi(JenkinsRule j) {
        assertThat(check(j, "arm65")).isEqualTo(FormValidation.Kind.ERROR);
    }

    private static FormValidation.Kind check(JenkinsRule j, String abi) {
        return j.jenkins.getDescriptorByType(AndroidEmulator.DescriptorImpl.class).doCheckTargetAbi(abi).kind;
    }
}
