package dev.vlfors.chainnews;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Keeps both the host and display awake for a paid benchmark and releases the lock on termination. */
final class BenchmarkSleepInhibitor implements AutoCloseable {
    private static final Duration STARTUP_GRACE = Duration.ofMillis(500);
    private static final Duration STOP_GRACE = Duration.ofSeconds(2);

    private final Process process;
    private final String mechanism;

    private BenchmarkSleepInhibitor(Process process, String mechanism) {
        this.process = process;
        this.mechanism = mechanism;
    }

    static BenchmarkSleepInhibitor acquire() {
        var os = System.getProperty("os.name", "unknown");
        var command = commandFor(os, ProcessHandle.current().pid());
        try {
            var process = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (process.waitFor(STARTUP_GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                var error = new String(process.getErrorStream().readNBytes(1_024), StandardCharsets.UTF_8).strip();
                throw new IllegalStateException("host sleep inhibition failed via " + mechanism(os) + " (exit="
                        + process.exitValue() + ")" + (error.isBlank() ? "" : ": " + error));
            }
            return new BenchmarkSleepInhibitor(process, mechanism(os));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("host sleep inhibition was interrupted", interrupted);
        } catch (IOException unavailable) {
            throw new IllegalStateException("host sleep inhibition is unavailable via " + mechanism(os), unavailable);
        }
    }

    Map<String, Object> report() {
        var active = process.isAlive();
        return Map.of(
                "required",
                true,
                "active",
                active,
                "sleepProtected",
                active,
                "displayProtected",
                active,
                "mechanism",
                mechanism);
    }

    static List<String> commandFor(String osName, long parentPid) {
        var os = osName.toLowerCase(Locale.ROOT);
        if (os.contains("linux")) {
            return List.of(
                    "systemd-inhibit",
                    "--what=sleep:idle",
                    "--who=ChainNews",
                    "--why=Paid causal benchmark in progress",
                    "--mode=block",
                    "sh",
                    "-c",
                    "while kill -0 \"$1\" 2>/dev/null; do "
                            + "gdbus call --timeout 5 --session --dest org.freedesktop.ScreenSaver "
                            + "--object-path /org/freedesktop/ScreenSaver "
                            + "--method org.freedesktop.ScreenSaver.SimulateUserActivity "
                            + ">/dev/null 2>&1 || true; sleep 20; done",
                    "chainnews-parent",
                    Long.toString(parentPid));
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return List.of("caffeinate", "-dimsu", "-w", Long.toString(parentPid));
        }
        if (os.contains("win")) {
            var script = "Add-Type -Name Power -Namespace ChainNews -MemberDefinition '"
                    + "[System.Runtime.InteropServices.DllImport(\"kernel32.dll\")] "
                    + "public static extern uint SetThreadExecutionState(uint esFlags);'; "
                    + "while (Get-Process -Id " + parentPid + " -ErrorAction SilentlyContinue) { "
                    + "[ChainNews.Power]::SetThreadExecutionState(0x80000003) | Out-Null; Start-Sleep -Seconds 15 }";
            return List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script);
        }
        throw new IllegalStateException("host sleep inhibition is unsupported on " + osName);
    }

    private static String mechanism(String osName) {
        var os = osName.toLowerCase(Locale.ROOT);
        if (os.contains("linux")) return "systemd-inhibit+ScreenSaver.SimulateUserActivity";
        if (os.contains("mac") || os.contains("darwin")) return "caffeinate";
        if (os.contains("win")) return "SetThreadExecutionState";
        return "unsupported";
    }

    @Override
    public void close() {
        if (!process.isAlive()) return;
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            if (!process.waitFor(STOP_GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        } catch (InterruptedException interrupted) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
