package com.thf.sleepconfigurator.utils;

import android.os.Process;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Small command runner for the privileged part of the app.
 *
 * <p>The app does not ship or manage a su implementation. If the app process is
 * already root it runs {@code sh -c}. Otherwise it asks the device's existing
 * root shell for exactly one script run. No custom su password or "su manager"
 * library is used.</p>
 */
public final class RootShell {

    private static final Pattern RC_PATTERN = Pattern.compile("__RC:(-?\\d+)");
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
     * Runs a complete shell script. Keep the script small and self-contained.
     */
    public static Result runScript(String script) throws IOException, InterruptedException {
        if (script == null || script.trim().isEmpty()) {
            throw new IllegalArgumentException("script is empty");
        }

        if (isDirectRoot()) {
            return runCommand(new String[]{"sh", "-c", script});
        }

        // One interactive su session. This avoids su -c portability problems and
        // does not ask for root twice if the user denies the first prompt.
        return runInteractiveSu(script);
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

    private static Result runInteractiveSu(String script) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("su");
        builder.redirectErrorStream(true);
        java.lang.Process process = builder.start();
        Thread watchdog = startTimeoutWatchdog(process);
        StringBuilder output = new StringBuilder();

        try {
            DataOutputStream out = new DataOutputStream(process.getOutputStream());
            out.write((script + "\necho __RC:$?\nexit\n").getBytes(StandardCharsets.UTF_8));
            out.flush();

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            String line;
            int parsedExit = 1;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
                Matcher matcher = RC_PATTERN.matcher(line);
                if (matcher.find()) {
                    try {
                        parsedExit = Integer.parseInt(matcher.group(1));
                    } catch (NumberFormatException ignored) {
                        parsedExit = 1;
                    }
                }
            }
            reader.close();
            out.close();

            int processExit = process.waitFor();
            if (processExit != 0 && parsedExit == 0) {
                parsedExit = processExit;
            }
            return new Result(parsedExit, output.toString());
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
