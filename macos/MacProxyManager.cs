using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading.Tasks;

namespace Anarise;

public sealed class MacProxySettingsSnapshot
{
    public string Service { get; set; } = "Wi-Fi";
    public bool WebProxyEnabled { get; set; }
    public bool SecureWebProxyEnabled { get; set; }
    public bool SocksProxyEnabled { get; set; }
    public string WebProxyServer { get; set; } = "";
    public int WebProxyPort { get; set; }
    public string SecureWebProxyServer { get; set; } = "";
    public int SecureWebProxyPort { get; set; }
    public string SocksProxyServer { get; set; } = "";
    public int SocksProxyPort { get; set; }
    public string[]? ProxyBypassDomains { get; set; }
    public string[]? OriginalDnsServers { get; set; }
}

public static class MacProxyManager
{
    internal static Func<string, string, bool>? CommandSuccessRunnerOverride { get; set; }
    private static readonly object SyncLock = new();
    private static string? cachedActiveService;

    public static string GetActiveService()
    {
        lock (SyncLock)
        {
            if (!string.IsNullOrEmpty(cachedActiveService))
                return cachedActiveService;

            cachedActiveService = DetectActiveService();
            return cachedActiveService ?? "Wi-Fi";
        }
    }

    // A tunnel interface is never the physical uplink. Binding the direct
    // outbound or the route to the VPN server to one sends that traffic back
    // into the tunnel, which loops it through tun2socks and the core forever.
    internal static bool IsTunnelInterface(string? name) =>
        !string.IsNullOrWhiteSpace(name)
        && (name.StartsWith("utun", StringComparison.OrdinalIgnoreCase)
            || name.StartsWith("tun", StringComparison.OrdinalIgnoreCase)
            || name.StartsWith("ipsec", StringComparison.OrdinalIgnoreCase)
            || name.StartsWith("ppp", StringComparison.OrdinalIgnoreCase));

    public static (string InterfaceName, string? GatewayIp) GetDefaultRouteInfo()
    {
        // `route -n get default` looks up the route to 0.0.0.0, and the tunnel
        // installs 0.0.0.0/1, which is more specific than the real default
        // route. While the tunnel is up — or when its routes survived an
        // unclean exit — that command answers utun85, so ask the routing table
        // for the actual default entries instead and skip tunnel interfaces.
        var (netstatIface, netstatGateway) = ReadDefaultRouteFromNetstat();
        if (!string.IsNullOrWhiteSpace(netstatIface))
            return (netstatIface!, netstatGateway);

        try
        {
            var routeOutput = RunCommand("/sbin/route", "-n get default");
            var ifaceMatch = Regex.Match(routeOutput, @"interface:\s+([a-zA-Z0-9]+)");
            var gwMatch = Regex.Match(routeOutput, @"gateway:\s+([0-9\.]+)");

            string iface = ifaceMatch.Success ? ifaceMatch.Groups[1].Value.Trim() : "en0";
            string? gw = gwMatch.Success ? gwMatch.Groups[1].Value.Trim() : null;
            if (IsTunnelInterface(iface))
                return ("en0", null);
            return (iface, gw);
        }
        catch
        {
            return ("en0", null);
        }
    }

    private static (string? InterfaceName, string? GatewayIp) ReadDefaultRouteFromNetstat()
    {
        try
        {
            // Destination  Gateway        Flags  Netif  Expire
            // default      192.168.31.1   UGScg  en0
            string output = RunCommand("/usr/sbin/netstat", "-rn -f inet");
            foreach (string rawLine in output.Replace("\r", "").Split('\n'))
            {
                string[] columns = rawLine.Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
                if (columns.Length < 2 || columns[0] != "default") continue;

                string? iface = columns.FirstOrDefault(column => Regex.IsMatch(column, @"^[a-z]+[0-9]+$"));
                if (iface == null || IsTunnelInterface(iface)) continue;

                string? gateway = Regex.IsMatch(columns[1], @"^[0-9]+(\.[0-9]+){3}$") ? columns[1] : null;
                return (iface, gateway);
            }
        }
        catch
        {
            // Fall through to the route(8) lookup below.
        }

        return (null, null);
    }

    private static string? DetectActiveService()
    {
        try
        {
            var (iface, _) = GetDefaultRouteInfo();

            var orderOutput = RunCommand("/usr/sbin/networksetup", "-listnetworkserviceorder");
            var lines = orderOutput.Split('\n');
            string? currentService = null;

            foreach (var line in lines)
            {
                var serviceMatch = Regex.Match(line, @"\(\d+\)\s+(.+)");
                if (serviceMatch.Success)
                {
                    currentService = serviceMatch.Groups[1].Value.Trim();
                }
                else if (currentService != null && line.Contains($"Device: {iface}"))
                {
                    return currentService;
                }
            }
        }
        catch
        {
            // Fallback default
        }

        return "Wi-Fi";
    }

    public static MacProxySettingsSnapshot CaptureSettings()
    {
        var service = GetActiveService();
        var snapshot = new MacProxySettingsSnapshot { Service = service };
        var web = RunCommand("/usr/sbin/networksetup", $"-getwebproxy \"{service}\"");
        var secure = RunCommand("/usr/sbin/networksetup", $"-getsecurewebproxy \"{service}\"");
        var socks = RunCommand("/usr/sbin/networksetup", $"-getsocksfirewallproxy \"{service}\"");
        var bypass = RunCommand("/usr/sbin/networksetup", $"-getproxybypassdomains \"{service}\"");
        if (new[] { web, secure, socks, bypass }.Any(output => output.StartsWith("Error:", StringComparison.OrdinalIgnoreCase)))
            throw new IOException("Не удалось сохранить текущие настройки системного прокси macOS.");

        snapshot.WebProxyEnabled = web.Contains("Enabled: Yes");
        snapshot.SecureWebProxyEnabled = secure.Contains("Enabled: Yes");
        snapshot.SocksProxyEnabled = socks.Contains("Enabled: Yes");
        (snapshot.WebProxyServer, snapshot.WebProxyPort) = ParseProxyEndpoint(web);
        (snapshot.SecureWebProxyServer, snapshot.SecureWebProxyPort) = ParseProxyEndpoint(secure);
        (snapshot.SocksProxyServer, snapshot.SocksProxyPort) = ParseProxyEndpoint(socks);
        snapshot.ProxyBypassDomains = bypass.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries)
            .Select(value => value.Trim())
            .Where(value => !string.IsNullOrWhiteSpace(value) && !value.Contains("aren't any", StringComparison.OrdinalIgnoreCase))
            .ToArray();
        snapshot.OriginalDnsServers = GetDnsServers(service);

        return snapshot;
    }

    public static string[] GetDnsServers(string? service = null)
    {
        service ??= GetActiveService();
        try
        {
            var dnsOut = RunCommand("/usr/sbin/networksetup", $"-getdnsservers \"{service}\"");
            if (string.IsNullOrWhiteSpace(dnsOut) ||
                dnsOut.Contains("There aren't any DNS Servers", StringComparison.OrdinalIgnoreCase))
            {
                return Array.Empty<string>();
            }

            return dnsOut
                .Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries)
                .Select(s => s.Trim())
                .Where(s => System.Net.IPAddress.TryParse(s, out _))
                .ToArray();
        }
        catch
        {
            return Array.Empty<string>();
        }
    }

    public static bool RestoreDnsServers(string? service = null, string[]? originalDnsServers = null)
    {
        service ??= GetActiveService();
        try
        {
            string dnsArgs = (originalDnsServers != null && originalDnsServers.Length > 0)
                ? string.Join(" ", originalDnsServers)
                : "Empty";
            return RunCommandSucceeded("/usr/sbin/networksetup", $"-setdnsservers \"{service}\" {dnsArgs}") &&
                RunCommandSucceeded("/usr/bin/dscacheutil", "-flushcache");
        }
        catch
        {
            return false;
        }
    }

    public static bool RestoreSettings(MacProxySettingsSnapshot snapshot)
    {
        var service = snapshot.Service;
        try
        {
            bool restored = RestoreProxy(snapshot, "web", snapshot.WebProxyServer, snapshot.WebProxyPort, snapshot.WebProxyEnabled);
            restored &= RestoreProxy(snapshot, "secureweb", snapshot.SecureWebProxyServer, snapshot.SecureWebProxyPort, snapshot.SecureWebProxyEnabled);
            restored &= RestoreProxy(snapshot, "socksfirewall", snapshot.SocksProxyServer, snapshot.SocksProxyPort, snapshot.SocksProxyEnabled);
            var bypassArgs = snapshot.ProxyBypassDomains is { Length: > 0 }
                ? string.Join(" ", snapshot.ProxyBypassDomains.Select(value => $"\"{value.Replace("\"", "") }\""))
                : "Empty";
            restored &= RunCommandSucceeded("/usr/sbin/networksetup", $"-setproxybypassdomains \"{service}\" {bypassArgs}");

            restored &= RestoreDnsServers(service, snapshot.OriginalDnsServers);
            return restored;
        }
        catch
        {
            return false;
        }
    }

    private static (string Server, int Port) ParseProxyEndpoint(string output)
    {
        var server = Regex.Match(output, @"(?m)^Server:\s*(.+?)\s*$");
        var port = Regex.Match(output, @"(?m)^Port:\s*(\d+)\s*$");
        return (server.Success ? server.Groups[1].Value.Trim() : "", port.Success && int.TryParse(port.Groups[1].Value, out var value) ? value : 0);
    }

    private static bool RestoreProxy(MacProxySettingsSnapshot snapshot, string kind, string server, int port, bool enabled)
    {
        string service = snapshot.Service;
        string stateFlag = kind switch
        {
            "web" => "-setwebproxystate",
            "secureweb" => "-setsecurewebproxystate",
            _ => "-setsocksfirewallproxystate"
        };
        string setFlag = kind switch
        {
            "web" => "-setwebproxy",
            "secureweb" => "-setsecurewebproxy",
            _ => "-setsocksfirewallproxy"
        };

        bool ok = true;
        if (!string.IsNullOrWhiteSpace(server) && port is > 0 and <= 65535)
            ok &= RunCommandSucceeded("/usr/sbin/networksetup", $"{setFlag} \"{service}\" \"{server.Replace("\"", "") }\" {port} off");
        ok &= RunCommandSucceeded("/usr/sbin/networksetup", $"{stateFlag} \"{service}\" {(enabled ? "on" : "off")}");
        return ok;
    }

    public static bool SetProxy(bool enabled, int socksPort = 20808, int httpPort = 20809, bool bypassLan = true, bool enableHttpProxy = true, string? username = null, string? password = null)
    {
        var service = GetActiveService();

        try
        {
            var cmds = new System.Collections.Generic.List<string>();
            if (enabled)
            {
                if (enableHttpProxy)
                {
                    string authArgs = !string.IsNullOrWhiteSpace(username) && !string.IsNullOrEmpty(password)
                        ? $" on \"{username}\" \"{password}\"" : "";
                    cmds.Add($"/usr/sbin/networksetup -setwebproxy \"{service}\" 127.0.0.1 {httpPort}{authArgs}");
                    cmds.Add($"/usr/sbin/networksetup -setsecurewebproxy \"{service}\" 127.0.0.1 {httpPort}{authArgs}");
                    cmds.Add($"/usr/sbin/networksetup -setwebproxystate \"{service}\" on");
                    cmds.Add($"/usr/sbin/networksetup -setsecurewebproxystate \"{service}\" on");
                }
                else
                {
                    cmds.Add($"/usr/sbin/networksetup -setwebproxystate \"{service}\" off");
                    cmds.Add($"/usr/sbin/networksetup -setsecurewebproxystate \"{service}\" off");
                }

                string socksAuthArgs = !string.IsNullOrWhiteSpace(username) && !string.IsNullOrEmpty(password)
                    ? $" on \"{username}\" \"{password}\"" : "";
                cmds.Add($"/usr/sbin/networksetup -setsocksfirewallproxy \"{service}\" 127.0.0.1 {socksPort}{socksAuthArgs}");
                cmds.Add($"/usr/sbin/networksetup -setsocksfirewallproxystate \"{service}\" on");

                if (bypassLan)
                {
                    cmds.Add($"/usr/sbin/networksetup -setproxybypassdomains \"{service}\" 127.0.0.1 localhost 192.168.0.0/16 10.0.0.0/8 172.16.0.0/12 *.local");
                }
            }
            else
            {
                cmds.Add($"/usr/sbin/networksetup -setwebproxystate \"{service}\" off");
                cmds.Add($"/usr/sbin/networksetup -setsecurewebproxystate \"{service}\" off");
                cmds.Add($"/usr/sbin/networksetup -setsocksfirewallproxystate \"{service}\" off");
            }

            string combined = string.Join(" && ", cmds);
            return RunPrivilegedShell(combined);
        }
        catch (Exception ex)
        {
            Console.WriteLine($"[MacProxyManager] Failed to set proxy: {ex.Message}");
            return false;
        }
    }

    public static bool SetKillSwitchBlocked(bool blocked, string? allowedServerIp = null)
    {
        try
        {
            string confPath = "/tmp/anarise_killswitch.pf";
            if (blocked)
            {
                var allowed = "127.0.0.1, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16";
                if (!string.IsNullOrWhiteSpace(allowedServerIp) && allowedServerIp != "127.0.0.1")
                {
                    allowed += $", {allowedServerIp.Trim()}";
                }

                // Prevent DNS leak to LAN routers (192.168.x.1:53, 10.x.x.1:53) while Kill Switch is active
                string rules =
                    "block drop out quick proto { tcp, udp } to { 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 } port 53\n" +
                    $"block drop out quick proto {{ tcp, udp }} to ! {{ {allowed} }}\n";
                File.WriteAllText(confPath, rules);

                if (!RunPrivilegedShell($"/sbin/pfctl -a anarise_ks -f {confPath} -e")) return false;
            }
            else
            {
                if (!RunPrivilegedShell("/sbin/pfctl -a anarise_ks -F all")) return false;
                if (File.Exists(confPath))
                {
                    try { File.Delete(confPath); } catch { }
                }
            }
            return true;
        }
        catch (Exception ex)
        {
            Console.WriteLine($"[MacProxyManager] Failed to set kill switch: {ex.Message}");
            return false;
        }
    }

    private static string[]? savedTunDnsServers;
    private static string? savedScopedRouteInterface;

    public static bool ConfigureTunRoutes(string utunName, string? serverIp, string? defaultGateway)
    {
        try
        {
            string service = GetActiveService();
            savedTunDnsServers ??= GetDnsServers(service);

            var cmds = new System.Collections.Generic.List<string>
            {
                $"/sbin/ifconfig {utunName} 10.0.85.1 10.0.85.2 netmask 255.255.255.0 mtu 1350 up"
            };

            if (!string.IsNullOrWhiteSpace(serverIp))
            {
                cmds.Add($"/sbin/route delete -host {serverIp} >/dev/null 2>&1 || true");
                if (!string.IsNullOrWhiteSpace(defaultGateway))
                {
                    cmds.Add($"/sbin/route add -host {serverIp} {defaultGateway}");
                }
                else
                {
                    var (defIface, _) = GetDefaultRouteInfo();
                    if (!string.IsNullOrWhiteSpace(defIface) && !IsTunnelInterface(defIface))
                    {
                        cmds.Add($"/sbin/route add -host {serverIp} -interface {defIface}");
                    }
                    else
                    {
                        // Pinning the server route to the tunnel would loop the
                        // tunnel through itself; better to leave the existing
                        // route in place than to install a broken one.
                        Console.WriteLine("[MacProxyManager] No physical interface for the server route; keeping the current one.");
                    }
                }
            }

            cmds.Add($"/sbin/route delete -net 0.0.0.0/1 -interface {utunName} >/dev/null 2>&1 || /sbin/route delete -net 0.0.0.0/1 >/dev/null 2>&1 || true");
            cmds.Add($"/sbin/route delete -net 128.0.0.0/1 -interface {utunName} >/dev/null 2>&1 || /sbin/route delete -net 128.0.0.0/1 >/dev/null 2>&1 || true");
            cmds.Add($"/sbin/route add -net 0.0.0.0/1 -interface {utunName}");
            cmds.Add($"/sbin/route add -net 128.0.0.0/1 -interface {utunName}");

            // Geo rules that send traffic out directly rely on the core binding
            // the socket to the physical interface (IP_BOUND_IF). macOS then
            // restricts the route lookup to routes scoped to that interface, and
            // a Mac with a single uplink has none: the plain default route is
            // unscoped, so every such connect fails with ENETUNREACH. Install a
            // scoped copy of the default route for the uplink, which only
            // interface-bound sockets ever use.
            var (scopedIface, scopedGateway) = GetDefaultRouteInfo();
            scopedGateway = !string.IsNullOrWhiteSpace(defaultGateway) ? defaultGateway : scopedGateway;
            if (!string.IsNullOrWhiteSpace(scopedIface) && !IsTunnelInterface(scopedIface)
                && !string.IsNullOrWhiteSpace(scopedGateway))
            {
                savedScopedRouteInterface = scopedIface;
                cmds.Add($"/sbin/route delete -ifscope {scopedIface} default >/dev/null 2>&1 || true");
                cmds.Add($"/sbin/route add -ifscope {scopedIface} default {scopedGateway} >/dev/null 2>&1 || true");
            }
            else
            {
                Console.WriteLine("[MacProxyManager] No physical uplink with a gateway; geo rules routed directly may not work.");
            }
            // Switch macOS DNS to public resolvers routed inside the utun tunnel
            // so queries never bypass the tunnel to the local LAN router (e.g. 192.168.1.1).
            cmds.Add($"/usr/sbin/networksetup -setdnsservers \"{service}\" 1.1.1.1 8.8.8.8");
            cmds.Add("/usr/bin/dscacheutil -flushcache >/dev/null 2>&1 || true");
            cmds.Add("/usr/bin/killall -HUP mDNSResponder >/dev/null 2>&1 || true");

            string combined = string.Join(" && ", cmds);
            return RunPrivilegedShell(combined);
        }
        catch
        {
            return false;
        }
    }

    public static bool CleanupTunRoutes(string? serverIp)
    {
        try
        {
            string service = GetActiveService();
            string dnsRestoreArgs = (savedTunDnsServers != null && savedTunDnsServers.Length > 0)
                ? string.Join(" ", savedTunDnsServers)
                : "Empty";

            var cmds = new System.Collections.Generic.List<string>
            {
                // tun2socks runs as root, so a user-level kill cannot reach it.
                // Take it down inside this privileged shell: otherwise a copy
                // left by an unclean exit keeps utun85 alive and immediately
                // re-creates the routes we are deleting here.
                "/usr/bin/killall -9 tun2socks >/dev/null 2>&1 || true",
                "/sbin/route delete -net 0.0.0.0/1 -interface utun85 >/dev/null 2>&1 || /sbin/route delete -net 0.0.0.0/1 >/dev/null 2>&1 || true",
                "/sbin/route delete -net 128.0.0.0/1 -interface utun85 >/dev/null 2>&1 || /sbin/route delete -net 128.0.0.0/1 >/dev/null 2>&1 || true",
                $"/usr/sbin/networksetup -setdnsservers \"{service}\" {dnsRestoreArgs} >/dev/null 2>&1 || true",
                "/usr/bin/dscacheutil -flushcache >/dev/null 2>&1 || true",
                "/usr/bin/killall -HUP mDNSResponder >/dev/null 2>&1 || true"
            };

            // Drop the scoped default route added for the uplink. It duplicates
            // the plain default route and only interface-bound sockets use it,
            // so a leftover is harmless — still, do not leave it behind.
            string? scopedIface = savedScopedRouteInterface;
            if (string.IsNullOrWhiteSpace(scopedIface))
            {
                var (currentIface, _) = GetDefaultRouteInfo();
                if (!IsTunnelInterface(currentIface)) scopedIface = currentIface;
            }
            if (!string.IsNullOrWhiteSpace(scopedIface))
            {
                cmds.Add($"/sbin/route delete -ifscope {scopedIface} default >/dev/null 2>&1 || true");
                savedScopedRouteInterface = null;
            }

            if (!string.IsNullOrWhiteSpace(serverIp))
            {
                cmds.Add($"/sbin/route delete -host {serverIp} >/dev/null 2>&1 || true");
            }

            bool success = RunPrivilegedShell(string.Join(" ; ", cmds));
            savedTunDnsServers = null;
            return success;
        }
        catch { return false; }
    }

    public static bool SetAutostartLaunchAgent(bool enable)
    {
        try
        {
            string launchAgentsDir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
                "Library", "LaunchAgents");
            string plistPath = Path.Combine(launchAgentsDir, "com.anarise.vpn.plist");

            if (!enable)
            {
                if (File.Exists(plistPath))
                {
                    File.Delete(plistPath);
                }
                return true;
            }

            Directory.CreateDirectory(launchAgentsDir);
            string exePath = Process.GetCurrentProcess().MainModule?.FileName
                ?? Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "Anarise");

            string plistContent = $"""
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
                <plist version="1.0">
                <dict>
                    <key>Label</key>
                    <string>com.anarise.vpn</string>
                    <key>ProgramArguments</key>
                    <array>
                        <string>{System.Security.SecurityElement.Escape(exePath)}</string>
                    </array>
                    <key>RunAtLoad</key>
                    <true/>
                </dict>
                </plist>
                """;
            File.WriteAllText(plistPath, plistContent);
            return true;
        }
        catch (Exception ex)
        {
            Console.WriteLine($"[MacProxyManager] SetAutostartLaunchAgent error: {ex.Message}");
            return false;
        }
    }

    public static string? ReadClipboardText()
    {
        try
        {
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = "/usr/bin/pbpaste",
                    RedirectStandardOutput = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };
            proc.Start();
            string text = proc.StandardOutput.ReadToEnd();
            proc.WaitForExit(2000);
            return text;
        }
        catch
        {
            return null;
        }
    }

    public static bool WriteClipboardText(string text)
    {
        try
        {
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = "/usr/bin/pbcopy",
                    RedirectStandardInput = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };
            proc.Start();
            proc.StandardInput.Write(text);
            proc.StandardInput.Close();
            proc.WaitForExit(2000);
            return proc.ExitCode == 0;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>
    /// Runs a command as root.
    ///
    /// Some of these commands carry the local proxy password (networksetup takes it
    /// as an argument). The command text therefore never becomes a process argument
    /// of ours: it is written to a script only this user can read, and the one-line
    /// AppleScript that runs it is fed to osascript through stdin. Otherwise the
    /// password would sit in the argument list of osascript for as long as the
    /// authorization dialog stays open, where `ps` shows it to every local process.
    /// </summary>
    public static bool RunPrivilegedShell(string shellCommand)
    {
        string? scriptPath = null;
        try
        {
            scriptPath = WritePrivilegedScript(shellCommand);
            if (scriptPath == null)
            {
                Console.Error.WriteLine("[MacProxyManager] Could not stage the privileged command.");
                return false;
            }

            // Check if already root
            var idOut = RunCommand("/usr/bin/id", "-u").Trim();
            if (idOut == "0")
            {
                using var rootProc = new Process
                {
                    StartInfo = new ProcessStartInfo
                    {
                        FileName = "/bin/sh",
                        ArgumentList = { scriptPath },
                        UseShellExecute = false,
                        CreateNoWindow = true
                    }
                };
                rootProc.Start();
                rootProc.WaitForExit(30000);
                return !rootProc.HasExited ? StopAndFail(rootProc) : rootProc.ExitCode == 0;
            }

            // The script path is ours and contains no quotes; see WritePrivilegedScript.
            string appleScript = $"do shell script \"/bin/sh '{scriptPath}'\" with administrator privileges";
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = "/usr/bin/osascript",
                    RedirectStandardInput = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };
            proc.Start();
            proc.StandardInput.Write(appleScript);
            proc.StandardInput.Close();
            var standardOutput = proc.StandardOutput.ReadToEndAsync();
            var standardError = proc.StandardError.ReadToEndAsync();
            if (!proc.WaitForExit(120000))
            {
                proc.Kill(true);
                Console.Error.WriteLine("[MacProxyManager] Administrator authorization timed out.");
                return false;
            }
            Task.WaitAll(standardOutput, standardError);
            if (proc.ExitCode != 0)
            {
                string details = standardError.Result.Trim();
                Console.Error.WriteLine($"[MacProxyManager] Privileged command failed (osascript {proc.ExitCode}): {details}");
            }
            return proc.ExitCode == 0;
        }
        catch (Exception ex)
        {
            Console.Error.WriteLine($"[MacProxyManager] Privileged command could not be started: {ex.Message}");
            return false;
        }
        finally
        {
            if (scriptPath != null)
            {
                try { File.Delete(scriptPath); } catch { }
            }
        }
    }

    /// <summary>
    /// Stages the command in ~/.anarise as a file only this user can read and write.
    /// Returns null when the path would need quoting, which would make the AppleScript
    /// wrapper ambiguous, or when the file cannot be written.
    /// </summary>
    private static string? WritePrivilegedScript(string shellCommand)
    {
        try
        {
            string dir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".anarise");
            Directory.CreateDirectory(dir);
            if (OperatingSystem.IsMacOS())
                File.SetUnixFileMode(dir, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
            string path = Path.Combine(dir, $"privileged-{Guid.NewGuid():N}.sh");
            if (path.Contains('\'') || path.Contains('"') || path.Contains('\\')) return null;

            File.WriteAllText(path, "#!/bin/sh\n" + shellCommand + "\n");
            if (OperatingSystem.IsMacOS())
                File.SetUnixFileMode(path, UnixFileMode.UserRead | UnixFileMode.UserWrite);
            return path;
        }
        catch (Exception ex)
        {
            Console.Error.WriteLine($"[MacProxyManager] Could not stage a privileged script: {ex.Message}");
            return null;
        }
    }

    public static string RunCommand(string binary, string arguments)
    {
        try
        {
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = binary,
                    Arguments = arguments,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };
            proc.Start();
            string output = proc.StandardOutput.ReadToEnd();
            proc.WaitForExit(3000);
            return output;
        }
        catch (Exception ex)
        {
            return $"Error: {ex.Message}";
        }
    }

    private static bool RunCommandSucceeded(string binary, string arguments)
    {
        if (CommandSuccessRunnerOverride != null)
            return CommandSuccessRunnerOverride(binary, arguments);

        try
        {
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = binary,
                    Arguments = arguments,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };
            proc.Start();
            _ = proc.StandardOutput.ReadToEnd();
            _ = proc.StandardError.ReadToEnd();
            proc.WaitForExit();
            return proc.ExitCode == 0;
        }
        catch { return false; }
    }

    private static bool StopAndFail(Process process)
    {
        try { process.Kill(true); } catch { }
        return false;
    }
}
