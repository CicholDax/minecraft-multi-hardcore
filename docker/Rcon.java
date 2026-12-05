import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Minimal RCON client: java -cp /opt/mc/rcon Rcon <command...> (wrapped by rcon.sh)
 * Connects to the server in the same container with the password in /data/.rcon-password.
 */
public class Rcon {
    private static final int LOGIN = 3;
    private static final int COMMAND = 2;

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("usage: rcon.sh <command>");
            System.exit(2);
        }
        String password = Files.readString(Path.of("/data/.rcon-password")).trim();
        String command = String.join(" ", args);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 25575), 5000);
            socket.setSoTimeout(10000);
            OutputStream out = socket.getOutputStream();
            DataInputStream in = new DataInputStream(socket.getInputStream());

            send(out, 1, LOGIN, password);
            if (readPacket(in).id == -1) {
                System.err.println("RCON login failed");
                System.exit(1);
            }
            send(out, 2, COMMAND, command);
            String body = readPacket(in).body;
            if (!body.isEmpty()) {
                System.out.println(body.replaceAll("§.", ""));
            }
        }
    }

    private record Packet(int id, String body) {}

    private static void send(OutputStream out, int id, int type, String body) throws IOException {
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(14 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(10 + payload.length).putInt(id).putInt(type).put(payload).put((byte) 0).put((byte) 0);
        out.write(buf.array());
        out.flush();
    }

    private static Packet readPacket(DataInputStream in) throws IOException {
        int length = Integer.reverseBytes(in.readInt());
        byte[] data = new byte[length];
        in.readFully(data);
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int id = buf.getInt();
        buf.getInt(); // type
        String body = new String(data, 8, Math.max(0, length - 10), StandardCharsets.UTF_8);
        return new Packet(id, body);
    }
}
