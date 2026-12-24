import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class TcpLifecycleDemo {
    private static final int IO_TIMEOUT_MS = 3_000;
    private static final int IDLE_READ_TIMEOUT_MS = 150;
    private static final int EXCHANGE_TIMEOUT_MS = 5_000;
    private static final int MAX_PAYLOAD_BYTES = 256;

    public static void main(String[] args) throws Exception {
        var loopback = InetAddress.getLoopbackAddress();
        try (var listener = new ServerSocket(); var client = new Socket(Proxy.NO_PROXY)) {
            listener.bind(new InetSocketAddress(loopback, 0));
            listener.setSoTimeout(IO_TIMEOUT_MS);
            client.connect(listener.getLocalSocketAddress(), IO_TIMEOUT_MS);
            try (var peer = listener.accept()) {
                // SO_TIMEOUT does not bound writes or a whole frame. The main thread owns both
                // sockets and closes them on any failure, unblocking I/O if the budget expires.
                var exchange = new FutureTask<Void>(() -> {
                    verifyLifecycle(client, peer);
                    return null;
                });
                Thread.startVirtualThread(exchange);
                try {
                    exchange.get(EXCHANGE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                } finally {
                    exchange.cancel(true);
                }
            }
        }
        System.out.println("PASS TcpLifecycleDemo: two frames, idle read recovery, half-close with reverse reply");
    }

    private static void verifyLifecycle(Socket client, Socket peer) throws IOException {
        client.setSoTimeout(IO_TIMEOUT_MS);
        peer.setSoTimeout(IO_TIMEOUT_MS);
        // The sockets own these streams. Closing an individual socket stream would close its socket.
        var requests = new DataInputStream(peer.getInputStream());
        var replies = new DataInputStream(client.getInputStream());
        expectIdleReadTimeout(peer, requests);

        // One write, two application frames; no assumption about TCP segment boundaries.
        client.getOutputStream().write(encodeFrames("order:1", "订单:2"));
        check("order:1".equals(readFrame(requests)), "Unexpected first frame after idle timeout");
        check("订单:2".equals(readFrame(requests)), "Unexpected second frame on the same connection");

        client.shutdownOutput();
        check(requests.read() == -1, "Peer should read EOF after the client shuts down its output");
        peer.getOutputStream().write(encodeFrames("received:2"));
        check("received:2".equals(readFrame(replies)), "Client should still receive the reverse reply");
        peer.shutdownOutput();
        check(replies.read() == -1, "Client should read EOF after the peer shuts down its output");
    }

    private static void expectIdleReadTimeout(Socket peer, DataInputStream requests) throws IOException {
        peer.setSoTimeout(IDLE_READ_TIMEOUT_MS);
        try {
            int value = requests.read();
            throw new AssertionError("Expected an idle read timeout, got " + value);
        } catch (SocketTimeoutException expected) {
            // No request bytes have been sent, so no partial frame has been consumed.
        } finally {
            peer.setSoTimeout(IO_TIMEOUT_MS);
        }
    }

    private static byte[] encodeFrames(String... messages) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            for (String message : messages) {
                byte[] payload = message.getBytes(StandardCharsets.UTF_8);
                validateLength(payload.length);
                out.writeInt(payload.length);
                out.write(payload);
            }
        }
        return bytes.toByteArray();
    }

    private static String readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        validateLength(length);
        byte[] payload = new byte[length];
        in.readFully(payload);
        return new String(payload, StandardCharsets.UTF_8);
    }

    private static void validateLength(int length) throws IOException {
        if (length < 1 || length > MAX_PAYLOAD_BYTES) {
            throw new IOException("Invalid frame length: " + length);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
