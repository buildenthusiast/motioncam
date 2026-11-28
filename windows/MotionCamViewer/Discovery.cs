using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;

namespace MotionCamViewer;

/// <summary>Намира телефона в мрежата: праща "MOTIONCAM?" до всички, телефонът отговаря.</summary>
public static class Discovery
{
    public const int Port = 8089;

    public static async Task<string> FindAsync(int timeoutMs = 2500)
    {
        using var udp = new UdpClient(0);
        udp.EnableBroadcast = true;
        var msg = Encoding.UTF8.GetBytes("MOTIONCAM?");
        var targets = new List<IPAddress> { IPAddress.Broadcast };
        targets.AddRange(DirectedBroadcasts());
        for (int round = 0; round < 3; round++)
        {
            foreach (var t in targets)
            {
                try { await udp.SendAsync(msg, msg.Length, new IPEndPoint(t, Port)); } catch { }
            }
            using var cts = new CancellationTokenSource(timeoutMs / 3);
            try
            {
                while (true)
                {
                    var r = await udp.ReceiveAsync(cts.Token);
                    var text = Encoding.UTF8.GetString(r.Buffer).Trim();
                    if (!text.StartsWith("MOTIONCAM ")) continue;
                    var parts = text.Split(' ');
                    var port = parts.Length > 1 && int.TryParse(parts[1], out var p) ? p : 8080;
                    return $"{r.RemoteEndPoint.Address}:{port}";
                }
            }
            catch (OperationCanceledException) { }
            catch (SocketException) { }
        }
        return null;
    }

    static IEnumerable<IPAddress> DirectedBroadcasts()
    {
        var list = new List<IPAddress>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork || ua.IPv4Mask == null) continue;
                    var ip = ua.Address.GetAddressBytes();
                    var mask = ua.IPv4Mask.GetAddressBytes();
                    var b = new byte[4];
                    for (int i = 0; i < 4; i++) b[i] = (byte)(ip[i] | ~mask[i]);
                    list.Add(new IPAddress(b));
                }
            }
        }
        catch { }
        return list;
    }
}
