package com.thf.sleepconfigurator.utils;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Minimal ADB client for the device's own adbd.
 *
 * <p>The target Reglink firmware starts adbd on TCP port 5555 at every boot and
 * does not require an ADB key. This class connects to loopback / any local IPv4
 * address, opens the {@code shell:} service, and returns the command output.
 * It is used only as a local privilege transport; no adb binary is needed on
 * the device.</p>
 *
 * <p>It deliberately does not implement RSA authentication. If the device sends
 * an AUTH token, the connection fails with a clear message instead of trying to
 * bypass authentication.</p>
 */
public final class AdbShellClient {

    private static final int PORT = 5555;
    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 120000;
    private static final int MAX_PACKET = 1024 * 1024;
    private static final int A_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 4096;
    private static final byte[] EMPTY = new byte[0];

    private static final int A_CNXN = command("CNXN");
    private static final int A_AUTH = command("AUTH");
    private static final int A_OPEN = command("OPEN");
    private static final int A_OKAY = command("OKAY");
    private static final int A_CLSE = command("CLSE");
    private static final int A_WRTE = command("WRTE");
    private static final int A_FAIL = command("FAIL");

    private AdbShellClient() {
    }

    /**
     * Runs a script through local ADB. Success is inferred from the
     * {@code __OK__} / {@code __WRITE_OK__} markers emitted by SystemFileWriter.
     */
    public static RootShell.Result runScript(String script) throws IOException {
        IOException lastError = null;
        for (InetAddress address : candidateAddresses()) {
            Socket socket = null;
            try {
                socket = new Socket();
                socket.connect(new InetSocketAddress(address, PORT), CONNECT_TIMEOUT_MS);
                socket.setSoTimeout(READ_TIMEOUT_MS);
                socket.setTcpNoDelay(true);

                AdbConnection connection = new AdbConnection(socket);
                connection.connect();
                String output = connection.shell(script);
                connection.close();

                boolean ok = output.contains("__OK__") || output.contains("__WRITE_OK__");
                return new RootShell.Result(ok ? 0 : 1, output,
                        "local ADB " + address.getHostAddress() + ":" + PORT);
            } catch (IOException ex) {
                if (socket != null && socket.isConnected()) {
                    // We reached adbd but the protocol/auth handshake failed.
                    // Trying other interface addresses would hit the same daemon.
                    throw ex;
                }
                lastError = ex;
            } finally {
                closeQuietly(socket);
            }
        }
        throw new IOException("Local ADB not reachable on port 5555"
                + (lastError != null ? ": " + lastError.getMessage() : ""));
    }

    /**
     * Small diagnostic helper. Returns the output of id/getenforce/mount for
     * the local ADB shell.
     */
    public static RootShell.Result probe() throws IOException {
        return runScript("id; getenforce; echo __OK__");
    }

    private static List<InetAddress> candidateAddresses() {
        Set<InetAddress> result = new LinkedHashSet<InetAddress>();
        try {
            result.add(InetAddress.getByName("127.0.0.1"));
        } catch (Exception ignored) {
        }

        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    NetworkInterface networkInterface = interfaces.nextElement();
                    try {
                        if (!networkInterface.isUp()) {
                            continue;
                        }
                    } catch (Exception ignored) {
                        continue;
                    }
                    for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()) {
                        InetAddress address = interfaceAddress.getAddress();
                        if (address instanceof Inet4Address) {
                            result.add(address);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        List<InetAddress> list = new ArrayList<InetAddress>(result);
        Collections.sort(list, (left, right) ->
                left.getHostAddress().compareTo(right.getHostAddress()));
        return list;
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static int command(String text) {
        return (text.charAt(0) & 0xff)
                | ((text.charAt(1) & 0xff) << 8)
                | ((text.charAt(2) & 0xff) << 16)
                | ((text.charAt(3) & 0xff) << 24);
    }

    private static final class Packet {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] data;

        Packet(int command, int arg0, int arg1, byte[] data) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.data = data;
        }

        String text() {
            return new String(data, StandardCharsets.UTF_8).replace("\u0000", "");
        }
    }

    private static final class AdbConnection {
        private final Socket socket;
        private final DataInputStream input;
        private final OutputStream output;
        private final int localId = 1;
        private int remoteId = -1;

        AdbConnection(Socket socket) throws IOException {
            this.socket = socket;
            this.input = new DataInputStream(socket.getInputStream());
            this.output = socket.getOutputStream();
        }

        void connect() throws IOException {
            send(A_CNXN, A_VERSION, MAX_PAYLOAD,
                    "host::\u0000".getBytes(StandardCharsets.US_ASCII));

            while (true) {
                Packet packet = readPacket();
                if (packet.command == A_CNXN) {
                    return;
                }
                if (packet.command == A_AUTH) {
                    throw new IOException(
                            "ADB on port 5555 requires authentication (AUTH token); "
                                    + "this app supports only unprotected local ADB");
                }
                if (packet.command == A_FAIL) {
                    throw new IOException("ADB connection refused: " + packet.text());
                }
            }
        }

        String shell(String script) throws IOException {
            send(A_OPEN, localId, 0,
                    ("shell:" + script + "\u0000").getBytes(StandardCharsets.UTF_8));

            ByteArrayOutputStream data = new ByteArrayOutputStream();
            boolean closed = false;
            try {
                while (!closed) {
                    Packet packet = readPacket();
                    if (packet.command == A_OKAY) {
                        if (packet.arg1 == localId) {
                            remoteId = packet.arg0;
                        }
                    } else if (packet.command == A_WRTE) {
                        if (remoteId < 0) {
                            remoteId = packet.arg0;
                        }
                        data.write(packet.data);
                        // Acknowledge so adbd can send the next chunk.
                        send(A_OKAY, localId, remoteId, EMPTY);
                    } else if (packet.command == A_CLSE) {
                        if (remoteId < 0) {
                            remoteId = packet.arg0;
                        }
                        closeStream();
                        closed = true;
                    } else if (packet.command == A_FAIL) {
                        throw new IOException("ADB shell failed: " + packet.text());
                    }
                }
            } catch (EOFException ex) {
                // Some adbd builds close the socket without a final CLSE.
                // Use the output received so far; the marker check decides success.
                if (data.size() == 0) {
                    throw ex;
                }
            }
            return new String(data.toByteArray(), StandardCharsets.UTF_8);
        }

        private void closeStream() {
            try {
                send(A_CLSE, localId, remoteId, EMPTY);
            } catch (IOException ignored) {
            }
        }

        void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }

        private void send(int command, int arg0, int arg1, byte[] data) throws IOException {
            if (data == null) {
                data = EMPTY;
            }
            byte[] header = new byte[24];
            putInt(header, 0, command);
            putInt(header, 4, arg0);
            putInt(header, 8, arg1);
            putInt(header, 12, data.length);
            putInt(header, 16, checksum(data));
            putInt(header, 20, command ^ 0xffffffff);
            output.write(header);
            output.write(data);
            output.flush();
        }

        private Packet readPacket() throws IOException {
            byte[] header = new byte[24];
            readFully(header);
            int command = getInt(header, 0);
            int arg0 = getInt(header, 4);
            int arg1 = getInt(header, 8);
            int length = getInt(header, 12);
            int magic = getInt(header, 20);

            if (magic != (command ^ 0xffffffff)) {
                throw new IOException("ADB packet magic check failed");
            }
            if (length < 0 || length > MAX_PACKET) {
                throw new IOException("ADB packet length out of range: " + length);
            }
            byte[] data = new byte[length];
            readFully(data);
            return new Packet(command, arg0, arg1, data);
        }

        private void readFully(byte[] buffer) throws IOException {
            int offset = 0;
            while (offset < buffer.length) {
                int read = input.read(buffer, offset, buffer.length - offset);
                if (read < 0) {
                    throw new EOFException("ADB connection closed");
                }
                offset += read;
            }
        }
    }

    private static int checksum(byte[] data) {
        long sum = 0;
        for (byte value : data) {
            sum += value & 0xff;
        }
        return (int) (sum & 0xffffffffL);
    }

    private static void putInt(byte[] buffer, int offset, int value) {
        buffer[offset] = (byte) (value & 0xff);
        buffer[offset + 1] = (byte) ((value >> 8) & 0xff);
        buffer[offset + 2] = (byte) ((value >> 16) & 0xff);
        buffer[offset + 3] = (byte) ((value >> 24) & 0xff);
    }

    private static int getInt(byte[] buffer, int offset) {
        return (buffer[offset] & 0xff)
                | ((buffer[offset + 1] & 0xff) << 8)
                | ((buffer[offset + 2] & 0xff) << 16)
                | ((buffer[offset + 3] & 0xff) << 24);
    }
}
