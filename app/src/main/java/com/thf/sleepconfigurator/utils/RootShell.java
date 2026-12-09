package com.thf.sleepconfigurator.utils;

import android.os.Process;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Runs the small privileged shell scripts used by the writer.
 *
 * <p>The app does not invoke {@code su}. On the target Reglink units a normal
 * app/terminal can execute these commands directly, so the script is always
 * passed to {@code sh -c}. If the process really lacks permission, the script
 * fails with a normal error and the UI reports it.</p>
 */
public final class RootShell {

    private static final long TIMEOUT_MS = 120000L;

    private RootShell() {
    }

    public static final class Result {
        private final int exitCode;
        private final String output;

        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
        }

        public int getExitCode() {
            return exitCode;
        }

        public String getOutput() {
            return output;
        }

        public boolean isSuccess() {
            return exitCode == 0;
        }
    }

    public static boolean isDirectRoot() {
        return Process.myUid() == 0;
    }

    /**
     * Runs a complete shell script directly. No su/su-manager is used.
     */
    public static Result runScript(String script) throws IOException, InterruptedException {
        if (script == null || script.trim().isEmpty()) {
            throw new IllegalArgumentException("script is empty");
        }
        return runCommand(new String[]{"sh", "-c", script});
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
            return new Result(exitCode, output.toString());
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
