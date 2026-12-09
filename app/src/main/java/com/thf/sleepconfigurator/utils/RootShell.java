package com.thf.sleepconfigurator.utils;

import android.os.Process;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Runs the small privileged shell scripts used by the writer.
 *
 * <p>The app does not invoke {@code su}. It tries the direct {@code sh -c}
 * route first. If that process does not have write/remount permission, it uses
 * the head unit's local ADB daemon on port 5555 (loopback or any local IPv4
 * address), which is open by default on these Reglink units.</p>
 */
public final class RootShell {

    private static final long TIMEOUT_MS = 120000L;

    private RootShell() {
    }

    public static final class Result {
        private final int exitCode;
        private final String output;
        private final String transport;

        public Result(int exitCode, String output) {
            this(exitCode, output, "unknown");
        }

        public Result(int exitCode, String output, String transport) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.transport = transport == null ? "unknown" : transport;
        }

        public int getExitCode() {
            return exitCode;
        }

        public String getOutput() {
            return output;
        }

        public String getTransport() {
            return transport;
        }

        public boolean isSuccess() {
            return exitCode == 0;
        }
    }

    public static boolean isDirectRoot() {
        return Process.myUid() == 0;
    }

    /**
     * Runs a complete shell script through the first transport that succeeds:
     * direct {@code sh -c}, then local ADB on port 5555. No su is invoked.
     */
    public static Result runScript(String script) throws IOException, InterruptedException {
        if (script == null || script.trim().isEmpty()) {
            throw new IllegalArgumentException("script is empty");
        }

        Result direct;
        try {
            direct = runCommand(new String[]{"sh", "-c", script});
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            direct = new Result(1, "direct sh interrupted: " + ex.getMessage(),
                    "direct sh -c");
        } catch (IOException ex) {
            direct = new Result(1, "direct sh failed: " + ex.getMessage(),
                    "direct sh -c");
        }
        if (direct.isSuccess()) {
            return direct;
        }

        RootShell.Result adb = null;
        IOException adbError = null;
        try {
            adb = AdbShellClient.runScript(script);
        } catch (IOException ex) {
            adbError = ex;
        }
        if (adb != null && adb.isSuccess()) {
            return adb;
        }

        StringBuilder combined = new StringBuilder();
        combined.append("Direct sh -c:\n");
        combined.append(direct.getOutput().trim());
        combined.append("\n\n");
        if (adb != null) {
            combined.append("Local ADB 5555:\n");
            combined.append(adb.getOutput().trim());
        } else {
            combined.append("Local ADB 5555: ");
            combined.append(adbError != null ? adbError.getMessage() : "not available");
        }
        return new Result(1, combined.toString(), "direct sh + local ADB");
    }

    private static Result runCommand(String[] command) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        java.lang.Process process = builder.start();
        Thread watchdog = startTimeoutWatchdog(process);
        StringBuilder output = new StringBuilder();

        try {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
            }
            reader.close();

            int exitCode = process.waitFor();
            return new Result(exitCode, output.toString(), "direct sh -c");
        } finally {
            watchdog.interrupt();
            process.destroy();
        }
    }

    private static Thread startTimeoutWatchdog(final java.lang.Process process) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(TIMEOUT_MS);
                    process.destroy();
                } catch (InterruptedException ignored) {
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
