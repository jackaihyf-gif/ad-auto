package dev.adauto.fixture;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.NetworkCapabilities;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

// Executed under the actual target or control UID on an isolated emulator.
final class DnsProbe {
    static void run(Context context, String name) {
        String result;
        try {
            ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            boolean vpn = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            result = "vpn=" + vpn + " allow=" + system("example.com") + " ad=" + system("ad.zijieapi.com");
            if (name.equals("on")) result += " tcp=" + tcp();
        } catch (Exception e) {
            result = "ERROR " + e;
        }
        try (FileOutputStream out = context.openFileOutput("dns-" + name, Context.MODE_PRIVATE)) {
            out.write(result.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    private static int system(String host) throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 29) {
            try {
                InetAddress.getAllByName(host);
                return 0;
            } catch (UnknownHostException e) {
                return 3;
            }
        }
        CompletableFuture<Integer> result = new CompletableFuture<>();
        DnsResolver.getInstance().rawQuery(null, host, 1, 1,
                DnsResolver.FLAG_NO_CACHE_STORE | DnsResolver.FLAG_NO_CACHE_LOOKUP,
                Runnable::run, null, new DnsResolver.Callback<byte[]>() {
                    public void onAnswer(byte[] data, int code) { result.complete(code); }
                    public void onError(DnsResolver.DnsException e) { result.completeExceptionally(e); }
                });
        return result.get(10, TimeUnit.SECONDS);
    }

    private static int tcp() throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("192.0.2.2", 53), 3000);
            socket.setSoTimeout(4000);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream query = new DataOutputStream(bytes);
            for (int word : new int[]{0x1234, 0x0100, 1, 0, 0, 0}) query.writeShort(word);
            for (String label : "ad.zijieapi.com".split("\\.")) {
                query.writeByte(label.length()); query.writeBytes(label);
            }
            query.writeByte(0); query.writeShort(1); query.writeShort(1);
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            output.writeShort(bytes.size()); bytes.writeTo(output); output.flush();
            DataInputStream input = new DataInputStream(socket.getInputStream());
            byte[] response = new byte[input.readUnsignedShort()];
            input.readFully(response);
            if (response.length < 12 || response[0] != 0x12 || response[1] != 0x34) throw new IOException("Bad TCP DNS reply");
            return response[3] & 15;
        }
    }
}
