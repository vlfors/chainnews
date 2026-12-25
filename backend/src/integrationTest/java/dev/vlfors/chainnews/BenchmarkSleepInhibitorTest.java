package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BenchmarkSleepInhibitorTest {
    @Test
    void linuxInhibitorBlocksSleepAndResetsDisplayIdleUntilTheParentExits() {
        assertThat(BenchmarkSleepInhibitor.commandFor("Linux", 42))
                .contains("systemd-inhibit", "--what=sleep:idle", "--mode=block", "42")
                .containsSubsequence("--mode=block", "sh", "-c")
                .anyMatch(argument ->
                        argument.contains("ScreenSaver.SimulateUserActivity") && argument.contains("kill -0"));
    }

    @Test
    void macInhibitorFollowsTheParentProcess() {
        assertThat(BenchmarkSleepInhibitor.commandFor("Mac OS X", 42))
                .containsExactly("caffeinate", "-dimsu", "-w", "42");
    }

    @Test
    void windowsInhibitorRequiresSystemAndDisplayAvailability() {
        assertThat(BenchmarkSleepInhibitor.commandFor("Windows 11", 42))
                .contains("powershell.exe", "-NoProfile", "-NonInteractive", "-Command")
                .anyMatch(argument -> argument.contains("SetThreadExecutionState(0x80000003)"));
    }

    @Test
    void unknownOperatingSystemFailsClosed() {
        assertThatThrownBy(() -> BenchmarkSleepInhibitor.commandFor("Plan 9", 42))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unsupported");
    }
}
