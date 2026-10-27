using System;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;

// Speaks SingleInstance's DataInputStream protocol without starting another JVM.
internal static class InstanceHandoff {
    static void WriteUtf(Stream stream, string value) {
        using (MemoryStream bytes = new MemoryStream()) {
            // Java modified UTF-8 encodes UTF-16 code units, including surrogate pairs.
            foreach (char c in value) {
                if (c >= 1 && c <= 127) bytes.WriteByte((byte)c);
                else if (c <= 2047) {
                    bytes.WriteByte((byte)(0xc0 | (c >> 6)));
                    bytes.WriteByte((byte)(0x80 | (c & 63)));
                } else {
                    bytes.WriteByte((byte)(0xe0 | (c >> 12)));
                    bytes.WriteByte((byte)(0x80 | ((c >> 6) & 63)));
                    bytes.WriteByte((byte)(0x80 | (c & 63)));
                }
            }
            if (bytes.Length > 65535) throw new IOException("Launch path is too long.");
            stream.WriteByte((byte)(bytes.Length >> 8)); stream.WriteByte((byte)bytes.Length);
            bytes.Position = 0; bytes.CopyTo(stream);
        }
    }
    public static bool TryForward(string[] args) {
        string rom = "", state = ""; bool positional = false;
        for (int i = 0; i < args.Length; i++) {
            string arg = args[i];
            if (!positional && arg == "--") { positional = true; continue; }
            if (!positional && (arg == "--rom" || arg == "--state")) {
                if (++i == args.Length) return false;
                if (arg == "--rom") { if (rom.Length != 0) return false; rom = args[i]; }
                else { if (state.Length != 0) return false; state = args[i]; }
            } else {
                if ((!positional && arg.StartsWith("-")) || rom.Length != 0) return false;
                rom = arg;
            }
        }
        if (state.Length != 0 && rom.Length == 0) return false;
        try {
            string user = Environment.UserName + "|" + Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            byte[] hash;
            using (MD5 md5 = MD5.Create()) hash = md5.ComputeHash(Encoding.UTF8.GetBytes(user));
            hash[6] = (byte)((hash[6] & 15) | 0x30); hash[8] = (byte)((hash[8] & 63) | 0x80);
            string hex = BitConverter.ToString(hash).Replace("-", "").ToLowerInvariant();
            string id = hex.Substring(0, 8) + "-" + hex.Substring(8, 4) + "-" + hex.Substring(12, 4) + "-" + hex.Substring(16, 4) + "-" + hex.Substring(20);
            string endpoint = Path.Combine(Path.GetTempPath(), "KernelN64-" + id + ".instance");
            int port; string token;
            using (FileStream file = new FileStream(endpoint, FileMode.Open, FileAccess.Read, FileShare.ReadWrite)) {
                // Byte zero is locked by the owner on Windows. Never read it.
                file.Position = 1;
                byte[] data = new byte[42]; int count = 0, n;
                while (count < data.Length && (n = file.Read(data, count, data.Length - count)) > 0) count += n;
                if (count != data.Length || data[0] != 0 || data[1] != 0 || data[4] != 0 || data[5] != 36) return false;
                port = (data[2] << 8) | data[3];
                token = Encoding.ASCII.GetString(data, 6, 36);
                Guid parsed; if (port == 0 || !Guid.TryParseExact(token, "D", out parsed)) return false;
            }
            using (TcpClient client = new TcpClient(AddressFamily.InterNetwork)) {
                IAsyncResult connecting = client.BeginConnect(IPAddress.Loopback, port, null, null);
                using (System.Threading.WaitHandle wait = connecting.AsyncWaitHandle) {
                    if (!wait.WaitOne(100)) return false;
                    client.EndConnect(connecting);
                }
                client.NoDelay = true; client.ReceiveTimeout = 1500; client.SendTimeout = 1500;
                using (NetworkStream stream = client.GetStream()) {
                    // Send one packet rather than separate tiny writes for every character.
                    using (MemoryStream request = new MemoryStream()) {
                        WriteUtf(request, token); WriteUtf(request, rom); WriteUtf(request, state);
                        request.Position = 0; request.CopyTo(stream); stream.Flush();
                    }
                    int accepted = stream.ReadByte();
                    if (accepted == 0) throw new InvalidOperationException("The existing KernelN64 window rejected the launch request.");
                    return accepted == 1;
                }
            }
        } catch (IOException) { return false; }
        catch (SocketException) { return false; }
        catch (UnauthorizedAccessException) { return false; }
        catch (CryptographicException) { return false; }
    }
}
