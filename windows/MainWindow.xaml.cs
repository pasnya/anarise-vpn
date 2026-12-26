using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Http;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading.Tasks;
using System.Windows;
using Microsoft.Web.WebView2.Core;
using Microsoft.Win32;

namespace Anarise
{
    public partial class MainWindow : Window
    {
        private Process? coreProcess = null;
        private readonly CoreProcessManager coreProcessManager = new();
        private Process? routingProcess = null;
        private readonly CoreProcessManager routingProcessManager = new();
        private bool isConnected = false;
        private string currentConfigLink = "";
        private List<string> configHistory = new List<string>();
        
        // Timer for connection stats
        private System.Windows.Threading.DispatcherTimer? statsTimer;
        private DateTime connectionStartTime;
        private double totalUploadBytes = 0;
        private double totalDownloadBytes = 0;
        private double currentUploadSpeed = 0;
        private double currentDownloadSpeed = 0;

        // Settings
        private bool killSwitch = false;
        private bool autostart = false;
        private bool english;
        private bool minimizeToTray = true;
        private bool autoreconnect = true;
        private System.Windows.Forms.NotifyIcon? trayIcon;
        private bool isExplicitExit = false;
        private bool bypassLan = true;
        private int socksPort = 20808;
        private int httpPort = 20809;
        private bool proxyAuthEnabled = true;
        private string geoRoutingRules = "";
        private int upstreamSocksPort;
        private int upstreamHttpPort;
        private string proxyUsername = LocalProxyCredentials.Create(10);
        private string proxyPassword = LocalProxyCredentials.Create();
        private bool vpnMode = false;
        private bool systemProxy = true;
        private const string AppVersion = "1.5.2";
        private const string RequiredXrayVersion = "26.7.11";
        // Binary downloads can be several dozen megabytes and may be throttled by
        // GitHub/CDN or a corporate proxy. HttpClient's default 100-second timeout
        // is too short for a first-time installation.
        private static readonly TimeSpan BinaryDownloadTimeout = TimeSpan.FromMinutes(15);
        private const int ExternalConfigBatchSize = 200;
        private const int ExternalTrafficBatchSize = 30;
        private bool externalScanInProgress;
        private CancellationTokenSource? externalScanCts;
        private Task? binariesSetupTask;
        private bool updateChecked;
        private readonly DesktopUpdateInstaller desktopUpdateInstaller = new();
        private int updateInstallStarted;
        private NetworkStateGuard networkStateGuard;
        private CancellationTokenSource? reconnectCts;
        private int reconnectAttempts;
        private bool reconnectInProgress;
        private readonly StatisticsService statisticsService = new();

        // TUN tunnel process
        private Process? tun2socksProcess = null;
        private string? savedDefaultGateway = null;
        private string? savedServerIp = null;
        private string? activePhysicalInterfaceName = null;
        private int connectionGeneration = 0;

        // Path variables
        private string appDataPath;
        private string binariesPath;
        private string configHistoryPath;
        private string settingsFilePath;
        private string externalCachePath;

        public MainWindow()
        {
            InitializeComponent();
            LoadAppIcon();

            appDataPath = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "AnariseVPN");
            binariesPath = Path.Combine(appDataPath, "binaries");
            configHistoryPath = Path.Combine(appDataPath, "history.json");
            settingsFilePath = Path.Combine(appDataPath, "settings.json");
            externalCachePath = Path.Combine(appDataPath, "external_cache.json");
            networkStateGuard = new NetworkStateGuard(appDataPath);

            Directory.CreateDirectory(appDataPath);
            transfer = new(PostToUi);
            subscriptions = new(appDataPath, () => configHistory, ApplySubscription, PostToUi);
            library = new(appDataPath, PostToUi);
            smart = new(library.Quality);
            Directory.CreateDirectory(binariesPath);

            networkStateGuard.RecoverInterruptedSession();
            KillOrphanedProcesses();
            CleanupRuntimeConfigFiles();
            // Remove stale rules left behind by an interrupted previous session.
            SystemProxyManager.SetBrowserQuicBlocked(false);
            SystemProxyManager.SetIpv6Blocked(false);
            SystemProxyManager.SetLanDnsBlocked(false);
            SystemProxyManager.SetKillSwitchBlocked(false);

            LoadSettings();
            if (vpnMode) systemProxy = false;
            if (autostart) SetAutostartRegistry(true);
            LoadHistory();
            SaveSettings();

            // Set up WebView2
            InitializeWebView();
            InitializeTrayIcon();

            this.StateChanged += (s, e) => {
                if (minimizeToTray && this.WindowState == WindowState.Minimized)
                {
                    this.Hide();
                }
            };

            // Clean up proxy on app close
            this.Closing += (s, e) => {
                if (!isExplicitExit && minimizeToTray)
                {
                    e.Cancel = true;
                    this.Hide();
                    return;
                }

                subscriptions.Stop();
                smart.Cancel();
                if (trayIcon != null)
                {
                    trayIcon.Visible = false;
                    trayIcon.Dispose();
                    trayIcon = null;
                }

                StopTun2Socks();
                StopTunnelCore();
                CleanupRuntimeConfigFiles();
                networkStateGuard.Restore();
                SystemProxyManager.DisableProxy();
                SystemProxyManager.SetChromiumQuicAllowed(true);
                SystemProxyManager.SetBrowserQuicBlocked(false);
                SystemProxyManager.SetIpv6Blocked(false);
                SystemProxyManager.SetLanDnsBlocked(false);
                SystemProxyManager.SetKillSwitchBlocked(false);
            };
        }

        private void InitializeTrayIcon()
        {
            try
            {
                var iconUri = new Uri("pack://application:,,,/Resources/icon.ico", UriKind.RelativeOrAbsolute);
                var streamInfo = Application.GetResourceStream(iconUri);
                System.Drawing.Icon? icon = streamInfo != null
                    ? new System.Drawing.Icon(streamInfo.Stream)
                    : System.Drawing.SystemIcons.Application;

                var menu = new System.Windows.Forms.ContextMenuStrip();
                menu.Items.Add("Открыть ANARISE", null, (_, _) => Dispatcher.Invoke(RestoreFromTray));
                menu.Items.Add(new System.Windows.Forms.ToolStripSeparator());
                menu.Items.Add("Выход", null, (_, _) => Dispatcher.Invoke(ExitApplication));

                trayIcon = new System.Windows.Forms.NotifyIcon
                {
                    Icon = icon,
                    Text = "ANARISE VPN",
                    ContextMenuStrip = menu,
                    Visible = true
                };
                trayIcon.DoubleClick += (_, _) => Dispatcher.Invoke(RestoreFromTray);
                trayIcon.MouseClick += (_, args) =>
                {
                    if (args.Button == System.Windows.Forms.MouseButtons.Left)
                    {
                        Dispatcher.Invoke(RestoreFromTray);
                    }
                };
            }
            catch { }
        }

        private void RestoreFromTray()
        {
            this.Show();
            if (this.WindowState == WindowState.Minimized)
            {
                this.WindowState = WindowState.Normal;
            }
            this.Activate();
        }

        private void ExitApplication()
        {
            isExplicitExit = true;
            this.Close();
        }

        private void LoadAppIcon()
        {
            try
            {
                var iconUri = new Uri("pack://application:,,,/Resources/icon.ico", UriKind.RelativeOrAbsolute);
                this.Icon = System.Windows.Media.Imaging.BitmapFrame.Create(iconUri);
            }
            catch
            {
                try
                {
                    string localIcon = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "Resources", "icon.ico");
                    if (File.Exists(localIcon))
                    {
                        this.Icon = System.Windows.Media.Imaging.BitmapFrame.Create(new Uri(localIcon));
                    }
                }
                catch { }
            }
        }

        private async void InitializeWebView()
        {
            try
            {
                // Set user data folder for WebView2 to appdata to keep profile persistent
                var env = await CoreWebView2Environment.CreateAsync(userDataFolder: Path.Combine(appDataPath, "webview_profile"));
                await webView.EnsureCoreWebView2Async(env);

                // Map local folders for secure offline file loading
                string wwwrootPath = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "wwwroot");
                if (!Directory.Exists(wwwrootPath))
                {
                    // Fallback to project root if running inside build environment
                    wwwrootPath = Path.GetFullPath(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "..", "..", "..", "wwwroot"));
                }
                
                webView.CoreWebView2.SetVirtualHostNameToFolderMapping("anarise.local", wwwrootPath, CoreWebView2HostResourceAccessKind.Allow);
                webView.Source = new Uri("https://anarise.local/index.html");

                webView.CoreWebView2.WebMessageReceived += OnWebViewMessageReceived;
            }
            catch (Exception ex)
            {
                MessageBox.Show("Ошибка инициализации WebView2: " + ex.Message + "\nУбедитесь, что WebView2 Runtime установлен.", "Ошибка");
            }
        }

        private async void OnWebViewMessageReceived(object? sender, CoreWebView2WebMessageReceivedEventArgs e)
        {
            try
            {
                var json = e.WebMessageAsJson;
                var node = JsonNode.Parse(json);
                string? action = node?["action"]?.ToString();

                if (string.IsNullOrEmpty(action)) return;

                switch (action)
                {
                    case "setTheme":
                        var choice = node?["theme"]?.ToString();
                        if (SettingsProfile.ValidTheme(choice))
                        {
                            theme = choice!;
                            SaveSettings();
                            PostToUi(new { action = "updateSettings", settings = new { theme } });
                        }
                        break;
                    case "importSettings":
                    case "exportSettings":
                    case "applySettings":
                    case "cancelSettings":
                        transfer.Run(action, ChooseSettingsFile, Snapshot, ApplyProfile,
                            isConnected || starting > 0 || reconnectInProgress || smart.Active || testingSpeed != 0);
                        break;
                    case "uiLanguage":
                        english = node?["language"]?.ToString() == "en";
                        if (trayIcon?.ContextMenuStrip is { } menu)
                        {
                            menu.Items[0].Text = english ? "Open ANARISE" : "Открыть ANARISE";
                            menu.Items[2].Text = english ? "Exit" : "Выход";
                        }
                        break;

                    case "appReady":
                        _ = subscriptions.StartAsync();
                        SyncSettingsAndHistory();
                        binariesSetupTask ??= CheckAndDownloadBinaries();
                        await binariesSetupTask;
                        CheckForUpdates();
                        break;

                    case "pasteFromClipboard":
                        PasteFromClipboard();
                        break;

                    case "importSubscription":
                        await subscriptions.RunAsync(action, node?["url"]?.ToString()?.Trim(), node?["enabled"]?.GetValue<bool>() ?? true);
                        break;
                    case "refreshSubscription":
                    case "toggleSubscription":
                    case "forgetSubscription":
                        await subscriptions.RunAsync(action, node?["id"]?.ToString());
                        break;
                    case "testSpeed":
                        if (node?["link"]?.ToString() is { Length: > 0 } speedLink)
                            await TestSpeedAsync(speedLink);
                        break;

                    case "selectConfig":
                        currentConfigLink = node?["link"]?.ToString() ?? "";
                        SaveSettings();
                        PostToUi(new { action = "updateSelectedConfig", link = currentConfigLink });
                        break;

                    case "findDuplicates":
                    case "findUnavailable":
                    case "cancelCleanup":
                    case "confirmCleanup":
                        library.Cleanup(action, configHistory, currentConfigLink, ApplySubscription,
                            smart.Forget, isConnected || starting > 0 || reconnectInProgress || smart.Active || testingSpeed != 0 || checking > 0 || externalScanInProgress);
                        break;

                    case "deleteConfig":
                        string? linkToDelete = node?["link"]?.ToString();
                        if (!string.IsNullOrEmpty(linkToDelete))
                        {
                            configHistory.Remove(linkToDelete);
                            smart.Forget(linkToDelete);
                            library.Sync(configHistory, linkToDelete, remove: true);
                            if (currentConfigLink == linkToDelete)
                            {
                                currentConfigLink = configHistory.FirstOrDefault() ?? "";
                                SaveSettings();
                                PostToUi(new { action = "updateSelectedConfig", link = currentConfigLink });
                            }
                            SaveHistory();
                            PostToUi(new { action = "updateHistory", history = configHistory });
                        }
                        break;

                    case "smartConnect":
                        if (!isConnected && !smart.Active)
                        {
                            reconnectCts?.Cancel();
                            await RunSmartAsync();
                        }
                        break;

                    case "connect":
                        smart.Cancel();
                        reconnectCts?.Cancel();
                        await StartConnection();
                        break;

                    case "disconnect":
                        smart.Cancel();
                        StopConnection();
                        break;

                    case "setConnectionMode":
                        SetConnectionMode(node?["mode"]?.ToString());
                        break;

                    case "getLibrary":
                        library.Sync(configHistory);
                        break;
                    case "toggleFavorite":
                        library.Sync(configHistory, node?["link"]?.ToString());
                        break;
                    case "checkServerPing":
                        string? linkToPing = node?["link"]?.ToString();
                        if (!string.IsNullOrEmpty(linkToPing))
                        {
                            _ = CheckPingAsync(linkToPing);
                        }
                        break;

                    case "checkAllPings":
                        _ = CheckAllPingsAsync();
                        break;

                    case "refreshExternal":
                        _ = RefreshExternalConfigsAsync();
                        break;

                    case "checkCustomExternalList":
                        _ = RefreshExternalConfigsAsync(
                            node?["url"]?.ToString(),
                            node?["content"]?.ToString(),
                            node?["name"]?.ToString());
                        break;

                    case "cancelExternal":
                        externalScanCts?.Cancel();
                        break;

                    case "saveSetting":
                        string? sName = node?["name"]?.ToString();
                        if (!string.IsNullOrEmpty(sName))
                        {
                            if (sName == "socksPort" || sName == "httpPort")
                            {
                                int portVal = node?["value"]?.AsValue().GetValue<int>() ?? 0;
                                UpdatePortSetting(sName, portVal);
                            }
                            else if (sName == "geoRoutingRules")
                            {
                                UpdateGeoRoutingRules(node?["value"]?.ToString() ?? "");
                            }
                            else
                            {
                                bool sVal = node?["value"]?.AsValue().GetValue<bool>() ?? false;
                                UpdateSetting(sName, sVal);
                            }
                        }
                        break;

                    case "copyToClipboard":
                        string? copyText = node?["text"]?.ToString();
                        if (!string.IsNullOrEmpty(copyText))
                        {
                            Clipboard.SetText(copyText);
                            PostToUi(new { action = "showToast", message = "Скопировано в буфер обмена" });
                        }
                        break;

                    case "openBrowser":
                        string? openUrl = node?["url"]?.ToString();
                        if (!string.IsNullOrEmpty(openUrl))
                        {
                            try
                            {
                                Process.Start(new ProcessStartInfo
                                {
                                    FileName = openUrl,
                                    UseShellExecute = true
                                });
                            }
                            catch (Exception ex)
                            {
                                LogToUi("Ошибка открытия браузера: " + ex.Message);
                            }
                        }
                        break;

                    case "installUpdate":
                        string? updateUrl = node?["url"]?.ToString();
                        string? updateSha256 = node?["sha256"]?.ToString();
                        if (!string.IsNullOrWhiteSpace(updateUrl) && Interlocked.CompareExchange(ref updateInstallStarted, 1, 0) == 0)
                        {
                            _ = InstallUpdateAsync(updateUrl, updateSha256);
                        }
                        break;
                }
            }
            catch (Exception ex)
            {
                LogToUi("WebView msg error: " + ex.Message);
            }
        }

        // --- CORE PROCESS EXECUTION ---
        private readonly SettingsTransfer transfer;
        private string theme = "light";
        private int starting;
        private readonly Subscriptions subscriptions;
        private readonly ServerLibrary library;
        private readonly SmartConnection smart;

        private Task RunSmartAsync(bool resume = false) =>
            smart.RunAsync(configHistory, VerifyProxyTrafficAsync, async link =>
            {
                if (!configHistory.Contains(link)) return false;
                currentConfigLink = link;
                PostToUi(new { action = "updateSelectedConfig", link });
                await StartConnection();
                return isConnected;
            }, PostToUi, resume);

        private async Task StartConnection()
        {
            Interlocked.Increment(ref starting);
            try { await StartCoreAsync(); }
            finally { Interlocked.Decrement(ref starting); }
        }

        private async Task StartCoreAsync()
        {
            binariesSetupTask ??= CheckAndDownloadBinaries();
            await binariesSetupTask;

            if (string.IsNullOrEmpty(currentConfigLink))
            {
                PostToUi(new { action = "showToast", message = "Пожалуйста, выберите или добавьте сервер!" });
                return;
            }

            int gen = System.Threading.Interlocked.Increment(ref connectionGeneration);

            PostToUi(new { action = "updateState", state = "CONNECTING" });
            LogToUi("Инициализация подключения...");

            try
            {
                StopTunnelCore();
                StopTun2Socks();
                CleanupRuntimeConfigFiles();
                networkStateGuard.Restore();
                SystemProxyManager.SetKillSwitchBlocked(false);
                KillOrphanedProcesses();
                networkStateGuard.Begin();

                if (!EnsureLocalPortsAvailable())
                {
                    LogToUi("Не удалось найти свободные локальные порты для прокси.");
                    if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "ports" });
                    return;
                }

                if (gen != connectionGeneration) return;

                string parsedConfig;
                try
                {
                    parsedConfig = LinkParser.Parse(currentConfigLink, socksPort, httpPort);
                }
                catch (Exception ex)
                {
                    LogToUi("Ошибка парсинга конфигурации: " + ex.Message);
                    if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "config" });
                    return;
                }

                if (gen != connectionGeneration) return;

                bool isHysteria = LinkParser.IsHysteria2Config(parsedConfig);
                bool isMieru = LinkParser.IsMieruConfig(parsedConfig);
                IReadOnlyList<GeoRoutingRule> configuredGeoRules;
                try { configuredGeoRules = GeoRouting.Parse(geoRoutingRules); }
                catch (FormatException ex)
                {
                    LogToUi("Ошибка geo-маршрутизации: " + ex.Message);
                    if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "rules" });
                    return;
                }
                bool requiresRoutingCore = configuredGeoRules.Count > 0 && (isHysteria || isMieru);
                if (configuredGeoRules.Count > 0)
                    LogToUi($"Загружено geo-правил: {configuredGeoRules.Count}.");
                bool useNativeXrayTun = vpnMode && !isHysteria && !isMieru;
                string executable = isMieru ? "mieru.exe" : (isHysteria ? "hysteria.exe" : "xray.exe");
                string exePath = Path.Combine(binariesPath, executable);
                string xrayPath = Path.Combine(binariesPath, "xray.exe");

                if (!isMieru && !isHysteria && !IsXrayVersionAtLeast(exePath, RequiredXrayVersion))
                {
                    LogToUi($"Для подключения требуется Xray {RequiredXrayVersion} или новее. Перезапустите приложение для обновления модулей.");
                    if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "module" });
                    return;
                }

                if (!File.Exists(exePath))
                {
                    LogToUi($"Критическая ошибка: файл ядра {executable} не найден по пути {exePath}");
                    if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "module" });
                    return;
                }

                if (requiresRoutingCore && !IsXrayVersionAtLeast(xrayPath, RequiredXrayVersion))
                {
                    LogToUi($"Geo-маршрутизация для Hysteria2/Mieru требует Xray {RequiredXrayVersion} или новее.");
                    if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "module" });
                    return;
                }

                // Resolve server domain to IP using DoH
                if (isMieru)
                {
                    try
                    {
                        var rawMieruConfig = JsonNode.Parse(parsedConfig)!.AsObject();
                        string? host = rawMieruConfig["server_host"]?.ToString();
                        string? port = rawMieruConfig["server_port"]?.ToString();
                        
                        if (!string.IsNullOrEmpty(host))
                        {
                            string resolvedIp = await ResolveDohAsync(host);
                            if (gen != connectionGeneration) return;
                            
                            rawMieruConfig["server"] = $"{resolvedIp}:{port}";
                            rawMieruConfig["server_host"] = resolvedIp;
                            parsedConfig = rawMieruConfig.ToJsonString();
                        }
                    }
                    catch (Exception ex)
                    {
                        LogToUi("Ошибка разрешения DNS для Mieru: " + ex.Message);
                        if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "dns" });
                        return;
                    }
                }
                else if (isHysteria)
                {
                    try
                    {
                        var rawHysteriaConfig = JsonNode.Parse(parsedConfig)!.AsObject();
                        string? host = rawHysteriaConfig["server_host"]?.ToString();
                        string? port = rawHysteriaConfig["server_port"]?.ToString();
                        
                        if (!string.IsNullOrEmpty(host))
                        {
                            string resolvedIp = await ResolveDohAsync(host);
                            if (gen != connectionGeneration) return;
                            
                            rawHysteriaConfig["server"] = $"{resolvedIp}:{port}";
                            rawHysteriaConfig["server_host"] = resolvedIp;
                            if (rawHysteriaConfig["sni"] == null || string.IsNullOrEmpty(rawHysteriaConfig["sni"]!.ToString()))
                            {
                                rawHysteriaConfig["sni"] = host;
                            }
                            parsedConfig = rawHysteriaConfig.ToJsonString();
                        }
                    }
                    catch (Exception ex)
                    {
                        LogToUi("Ошибка разрешения DNS для Hysteria: " + ex.Message);
                        if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "dns" });
                        return;
                    }
                }
                else
                {
                    try
                    {
                        var xrayConfig = JsonNode.Parse(parsedConfig)!.AsObject();
                        
                        // Force warning log level in Xray config to save CPU/memory and reduce log spam
                        if (xrayConfig["log"] == null)
                        {
                            xrayConfig["log"] = new JsonObject();
                        }
                        xrayConfig["log"]!.AsObject()["loglevel"] = "warning";

                        var outbounds = xrayConfig["outbounds"]?.AsArray();
                        if (outbounds != null && outbounds.Count > 0)
                        {
                            var proxyOutbound = outbounds[0]?.AsObject();
                            if (proxyOutbound != null)
                            {
                                var settings = proxyOutbound["settings"]?.AsObject();
                                if (settings != null)
                                {
                                    // VLESS/VMess use vnext
                                    if (settings["vnext"] != null && settings["vnext"]!.AsArray().Count > 0)
                                    {
                                        var vnextObj = settings["vnext"]?[0]?.AsObject();
                                        if (vnextObj != null && vnextObj["address"] != null)
                                        {
                                            string? host = vnextObj["address"]?.ToString();
                                            if (!string.IsNullOrEmpty(host))
                                            {
                                                string resolvedIp = await ResolveDohAsync(host);
                                                if (gen != connectionGeneration) return;
                                                
                                                vnextObj["address"] = resolvedIp;
                                            }
                                        }
                                    }
                                    // NaiveProxy/Trojan/Shadowsocks use servers
                                    else if (settings["servers"] != null && settings["servers"]!.AsArray().Count > 0)
                                    {
                                        var serverObj = settings["servers"]?[0]?.AsObject();
                                        if (serverObj != null && serverObj["address"] != null)
                                        {
                                            string? host = serverObj["address"]?.ToString();
                                            if (!string.IsNullOrEmpty(host))
                                            {
                                                string resolvedIp = await ResolveDohAsync(host);
                                                if (gen != connectionGeneration) return;
                                                
                                                serverObj["address"] = resolvedIp;
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (useNativeXrayTun)
                        {
                            string? outboundInterface = FindPhysicalOutboundInterface();
                            if (string.IsNullOrWhiteSpace(outboundInterface))
                            {
                                throw new InvalidOperationException("Не найден активный IPv4-интерфейс с физическим шлюзом.");
                            }

                            LogToUi($"Физический интерфейс VPN: {outboundInterface}");
                            AddNativeXrayTun(xrayConfig, outboundInterface);
                        }
                        parsedConfig = xrayConfig.ToJsonString();
                    }
                    catch (Exception ex)
                    {
                        LogToUi("Ошибка подготовки конфигурации Xray: " + ex.Message);
                        if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "config" });
                        return;
                    }
                }

                if (gen != connectionGeneration) return;

                // Extract server IP for VPN route exclusion
                savedServerIp = DesktopCoreServices.ExtractServerIp(parsedConfig);
                activePhysicalInterfaceName = FindPhysicalOutboundInterface();

                if (gen != connectionGeneration) return;

                // Write configuration file
                string configPath = Path.Combine(appDataPath,
                    isMieru ? "mieru_config.json" : (isHysteria ? "hysteria_config.json" : "xray_config.json"));
                string finalCoreConfig;
                if (requiresRoutingCore)
                {
                    (upstreamSocksPort, upstreamHttpPort) = FindRoutingUpstreamPorts();
                    finalCoreConfig = DesktopCoreServices.BuildRuntimeCoreConfig(parsedConfig, upstreamSocksPort, upstreamHttpPort, isMieru, isHysteria);
                }
                else
                {
                    finalCoreConfig = DesktopCoreServices.BuildRuntimeCoreConfig(parsedConfig, socksPort, httpPort, isMieru, isHysteria,
                        proxyAuthEnabled ? proxyUsername : null, proxyAuthEnabled ? proxyPassword : null);
                    if (!isHysteria && !isMieru)
                        finalCoreConfig = GeoRouting.ApplyToXrayConfig(finalCoreConfig, geoRoutingRules,
                            vpnMode ? activePhysicalInterfaceName : null);
                }
                File.WriteAllText(configPath, finalCoreConfig);

                if (gen != connectionGeneration) return;

                // Start process
                ProcessStartInfo psi = new ProcessStartInfo
                {
                    FileName = exePath,
                    Arguments = isMieru ? "run" : (isHysteria ? $"-c \"{configPath}\" client" : $"-c \"{configPath}\""),
                    WorkingDirectory = binariesPath,
                    CreateNoWindow = true,
                    UseShellExecute = false,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8,
                    StandardErrorEncoding = Encoding.UTF8
                };
                psi.Environment["GOMEMLIMIT"] = "50MiB";
                psi.Environment["GOGC"] = "30";
                if (isMieru)
                {
                    psi.Environment["MIERU_CONFIG_JSON_FILE"] = configPath;
                }

                LogToUi($"Запуск ядра: {executable}...");
                coreProcess = coreProcessManager.Start(psi, LogToUi, LogToUi);

                // Wait 1.5 seconds to verify if process is still running
                await Task.Delay(1500);
                if (gen != connectionGeneration) return;

                if (coreProcess.HasExited)
                {
                    LogToUi("Процесс ядра неожиданно завершился.");
                    PostToUi(new { action = "updateState", state = "ERROR", reason = "tunnel" });
                    return;
                }

                if (requiresRoutingCore)
                {
                    string routingConfigPath = Path.Combine(appDataPath, "geo_router_config.json");
                    string routingConfig = GeoRouting.BuildRouterConfig(socksPort, httpPort, upstreamSocksPort,
                        proxyAuthEnabled ? proxyUsername : null, proxyAuthEnabled ? proxyPassword : null, geoRoutingRules, activePhysicalInterfaceName);
                    File.WriteAllText(routingConfigPath, routingConfig);
                    var routerStartInfo = new ProcessStartInfo
                    {
                        FileName = xrayPath,
                        Arguments = $"-c \"{routingConfigPath}\"",
                        WorkingDirectory = binariesPath,
                        CreateNoWindow = true,
                        UseShellExecute = false,
                        RedirectStandardOutput = true,
                        RedirectStandardError = true,
                        StandardOutputEncoding = Encoding.UTF8,
                        StandardErrorEncoding = Encoding.UTF8
                    };
                    routerStartInfo.Environment["GOMEMLIMIT"] = "30MiB";
                    routerStartInfo.Environment["GOGC"] = "30";
                    routingProcess = routingProcessManager.Start(routerStartInfo, LogToUi, LogToUi);
                    await Task.Delay(1000);
                    if (gen != connectionGeneration) return;
                    if (routingProcess.HasExited)
                    {
                        LogToUi("Общий geo-маршрутизатор Xray неожиданно завершился.");
                        StopTunnelCore();
                        if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR", reason = "tunnel" });
                        return;
                    }
                    LogToUi("Общий geo-маршрутизатор активен для Hysteria2/Mieru.");
                }

                if (useNativeXrayTun)
                {
                    // Xray owns the Wintun adapter, routes, DNS and outbound
                    // interface binding. This avoids the Xray -> tun2socks ->
                    // local SOCKS loop and matches modern open clients.
                    LogToUi("VPN-туннель Xray активирован (IPv4, удалённый DNS).");
                }
                else if (vpnMode || (isMieru && systemProxy))
                {
                    if (isMieru && !vpnMode)
                    {
                        LogToUi("Mieru использует только SOCKS5 — запуск VPN-туннеля автоматически...");
                    }
                    LogToUi("Запуск VPN-туннеля (TUN)...");
                    bool tunStarted = await StartTun2Socks();
                    if (gen != connectionGeneration) return;

                    if (!tunStarted)
                    {
                        StopTun2Socks();
                        LogToUi("Не удалось запустить VPN-туннель.");
                        StopTunnelCore();
                        PostToUi(new { action = "updateState", state = "ERROR", reason = "tunnel" });
                        return;
                    }
                }
                else if (systemProxy)
                {
                    LogToUi("Настройка системного прокси...");
                    SystemProxyManager.SetProxy(true, $"127.0.0.1:{httpPort}", bypassLan);
                }
                else
                {
                    LogToUi($"Локальный прокси запущен: SOCKS5 127.0.0.1:{socksPort}, HTTP 127.0.0.1:{httpPort} (без системного прокси и TUN).");
                }

                // Apply immediately to already-running browsers and prevent IPv6
                // from bypassing the IPv4-only proxy/TUN route.
                if (vpnMode || systemProxy)
                {
                    SystemProxyManager.SetChromiumQuicAllowed(false);
                    bool quicBlocked = SystemProxyManager.SetBrowserQuicBlocked(true);
                    bool ipv6Blocked = SystemProxyManager.SetIpv6Blocked(true);
                    if (useNativeXrayTun || vpnMode || (isMieru && systemProxy))
                    {
                        SystemProxyManager.SetLanDnsBlocked(true);
                    }
                    if (!quicBlocked)
                    {
                        // Keep the connection usable, like Throne: Xray routing and the
                        // Chromium policy still provide QUIC fallback protection.
                        LogToUi("Предупреждение: правило браузерного QUIC не применено; используется защита ядра Xray.");
                    }
                    if (!ipv6Blocked)
                    {
                        // The VPN server itself is still IPv4-only (DoH A lookup). Do
                        // not fail a valid profile because a local firewall policy is
                        // managed by an antivirus or domain administrator.
                        LogToUi("Предупреждение: правило блокировки IPv6 не применено; транспорт VPN-сервера остаётся IPv4.");
                    }
                    if (quicBlocked && ipv6Blocked)
                    {
                        LogToUi("QUIC/HTTP3 отключён, соединение ограничено IPv4.");
                    }
                    else
                    {
                        LogToUi("Ядро запущено в IPv4-режиме; дополнительные правила Windows применены частично.");
                    }
                }

                if (gen != connectionGeneration) return;

                isConnected = true;
            if (smart.Active)
            {
                var port = socksPort;
                var user = proxyAuthEnabled ? proxyUsername : null;
                var password = proxyPassword;
                _ = smart.MonitorAsync(currentConfigLink,
                    token => ConnectionQuality.CheckAsync(port, user, password, token),
                    () => autoreconnect && NetworkInterface.GetIsNetworkAvailable(), LogToUi, () =>
                    {
                        if (!isConnected || gen != connectionGeneration || !smart.Active) return;
                        StopConnection(preserveKillSwitch: true);
                        ScheduleReconnect();
                    });
            }
                reconnectAttempts = 0;
                connectionStartTime = DateTime.Now;
                totalUploadBytes = 0;
                totalDownloadBytes = 0;
                statisticsService.Reset();

                PostToUi(new { action = "updateState", state = "CONNECTED" });
                LogToUi("Подключение установлено успешно!");

                // Start stats timer
                StartStatsTimer();

                // Fetch exit IP info
                _ = FetchExitIpInfoAsync();
            }
            catch (Exception ex)
            {
                StopTun2Socks();
                StopTunnelCore();
                CleanupRuntimeConfigFiles();
                networkStateGuard.Restore();
                SystemProxyManager.DisableProxy();
                SystemProxyManager.SetChromiumQuicAllowed(true);
                SystemProxyManager.SetBrowserQuicBlocked(false);
                SystemProxyManager.SetIpv6Blocked(false);
                SystemProxyManager.SetLanDnsBlocked(false);
                SystemProxyManager.SetKillSwitchBlocked(false);
                LogToUi("Ошибка запуска подключения: " + ex.Message);
                if (gen == connectionGeneration) PostToUi(new { action = "updateState", state = "ERROR" });
            }
        }

        private void StopConnection(bool preserveKillSwitch = false)
        {
            smart.StopMonitor();
            System.Threading.Interlocked.Increment(ref connectionGeneration);
            if (!preserveKillSwitch)
            {
                reconnectCts?.Cancel();
                reconnectInProgress = false;
            }
            PostToUi(new { action = "updateState", state = "DISCONNECTED" });
            LogToUi("Отключение...");

            StopStatsTimer();
            string? lastServerIp = savedServerIp;
            StopTun2Socks();
            StopTunnelCore();
            CleanupRuntimeConfigFiles();
            networkStateGuard.Restore();
            SystemProxyManager.DisableProxy();
            SystemProxyManager.SetChromiumQuicAllowed(true);
            SystemProxyManager.SetBrowserQuicBlocked(false);
            SystemProxyManager.SetIpv6Blocked(false);
            SystemProxyManager.SetLanDnsBlocked(false);
            if (preserveKillSwitch && killSwitch)
            {
                bool ksApplied = SystemProxyManager.SetKillSwitchBlocked(true, lastServerIp);
                if (ksApplied)
                {
                    LogToUi("Kill Switch активирован: интернет заблокирован до восстановления VPN.");
                }
            }
            else
            {
                SystemProxyManager.SetKillSwitchBlocked(false);
            }
            LogToUi("Соединение разорвано.");
        }

        private void StopTunnelCore()
        {
            routingProcessManager.Stop();
            routingProcess = null;
            coreProcessManager.Stop();
            coreProcess = null;
            isConnected = false;
        }

        private (int SocksPort, int HttpPort) FindRoutingUpstreamPorts()
        {
            var excluded = new HashSet<int> { socksPort, httpPort, 20810 };
            int socks = FindFreePort(31000, requireUdp: true, excluded);
            excluded.Add(socks);
            int http = FindFreePort(socks + 1, requireUdp: false, excluded);
            return (socks, http);
        }

        private static int FindFreePort(int start, bool requireUdp, HashSet<int> excluded)
        {
            for (int offset = 0; offset < 2000; offset++)
            {
                int candidate = 31000 + ((start - 31000 + offset) % 30000);
                if (!excluded.Contains(candidate) && DesktopCoreServices.IsLocalPortAvailable(candidate, requireUdp))
                    return candidate;
            }
            throw new InvalidOperationException("Не удалось найти свободный внутренний порт маршрутизатора.");
        }

        // --- TUN2SOCKS VPN TUNNEL ---
        private static string? FindPhysicalOutboundInterface()
        {
            var candidates = new List<(string Name, int Priority, long Speed)>();

            foreach (var networkInterface in NetworkInterface.GetAllNetworkInterfaces())
            {
                try
                {
                    if (networkInterface.OperationalStatus != OperationalStatus.Up ||
                        networkInterface.NetworkInterfaceType == NetworkInterfaceType.Loopback ||
                        networkInterface.NetworkInterfaceType == NetworkInterfaceType.Tunnel)
                    {
                        continue;
                    }

                    var properties = networkInterface.GetIPProperties();
                    bool hasIpv4Gateway = properties.GatewayAddresses.Any(gateway =>
                        gateway.Address.AddressFamily == AddressFamily.InterNetwork &&
                        !gateway.Address.Equals(IPAddress.Any) &&
                        !gateway.Address.Equals(IPAddress.None));
                    bool hasUsableIpv4 = properties.UnicastAddresses.Any(address =>
                        address.Address.AddressFamily == AddressFamily.InterNetwork &&
                        !IPAddress.IsLoopback(address.Address) &&
                        !address.Address.ToString().StartsWith("169.254.", StringComparison.Ordinal));

                    if (!hasIpv4Gateway || !hasUsableIpv4)
                    {
                        continue;
                    }

                    // A real default gateway is the important discriminator:
                    // host-only, TUN, Tailscale and similar virtual adapters do
                    // not have one. Prefer wired/PPP when several uplinks exist.
                    int priority = networkInterface.NetworkInterfaceType switch
                    {
                        NetworkInterfaceType.Ppp => 3,
                        NetworkInterfaceType.Ethernet => 2,
                        NetworkInterfaceType.GigabitEthernet => 2,
                        NetworkInterfaceType.FastEthernetFx => 2,
                        NetworkInterfaceType.FastEthernetT => 2,
                        NetworkInterfaceType.Wireless80211 => 1,
                        _ => 0
                    };
                    candidates.Add((networkInterface.Name, priority, networkInterface.Speed));
                }
                catch
                {
                    // Ignore adapters that disappear while Windows enumerates
                    // network state and continue with the remaining candidates.
                }
            }

            return candidates
                .OrderByDescending(candidate => candidate.Priority)
                .ThenByDescending(candidate => candidate.Speed)
                .Select(candidate => candidate.Name)
                .FirstOrDefault();
        }

        private static void AddNativeXrayTun(JsonObject xrayConfig, string outboundInterface)
        {
            var inbounds = xrayConfig["inbounds"]?.AsArray();
            if (inbounds == null)
            {
                inbounds = new JsonArray();
                xrayConfig["inbounds"] = inbounds;
            }

            // Xray configures the adapter atomically and binds every outbound
            // socket to the explicitly selected physical interface before
            // installing the default route. Its "auto" selector can prefer an
            // active host-only adapter on Windows and reset every connection.
            // Only IPv4 is advertised. Public resolvers are reached through the
            // tunnel, so Windows never falls back to the LAN/router DNS.
            inbounds.Insert(0, new JsonObject
            {
                ["tag"] = "tun-in",
                ["protocol"] = "tun",
                ["settings"] = new JsonObject
                {
                    ["name"] = "anarise-xray",
                    ["mtu"] = 1350,
                    ["gateway"] = new JsonArray("10.0.85.1/24"),
                    ["dns"] = new JsonArray("1.1.1.1", "8.8.8.8"),
                    ["autoSystemRoutingTable"] = new JsonArray("0.0.0.0/0"),
                    ["autoOutboundsInterface"] = outboundInterface
                },
                ["sniffing"] = new JsonObject
                {
                    ["enabled"] = true,
                    ["destOverride"] = new JsonArray("http", "tls", "quic"),
                    ["routeOnly"] = true
                }
            });
        }

        private async Task<bool> StartTun2Socks()
        {
            string tun2socksExe = Path.Combine(binariesPath, "tun2socks.exe");
            if (!File.Exists(tun2socksExe))
            {
                LogToUi("tun2socks.exe не найден. Запустите загрузку модулей.");
                return false;
            }

            try
            {
                savedDefaultGateway = GetDefaultGateway();
                LogToUi($"Шлюз по умолчанию: {savedDefaultGateway ?? "не определён"}");

                var psi = new ProcessStartInfo
                {
                    FileName = tun2socksExe,
                    Arguments = $"-device tun://anarise -proxy socks5://{(proxyAuthEnabled ? Uri.EscapeDataString(proxyUsername) + ":" + Uri.EscapeDataString(proxyPassword) + "@" : "")}127.0.0.1:{socksPort} -loglevel warn",
                    WorkingDirectory = binariesPath,
                    CreateNoWindow = true,
                    UseShellExecute = false,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8,
                    StandardErrorEncoding = Encoding.UTF8
                };
                psi.Environment["GOMEMLIMIT"] = "30MiB";
                psi.Environment["GOGC"] = "30";

                tun2socksProcess = new Process { StartInfo = psi };
                tun2socksProcess.EnableRaisingEvents = true;
                tun2socksProcess.OutputDataReceived += (s, ev) => { if (ev.Data != null) LogToUi("[tun] " + ev.Data); };
                tun2socksProcess.ErrorDataReceived += (s, ev) => { if (ev.Data != null) LogToUi("[tun] " + ev.Data); };

                tun2socksProcess.Start();
                tun2socksProcess.BeginOutputReadLine();
                tun2socksProcess.BeginErrorReadLine();

                // Wait for TUN adapter to initialize
                await Task.Delay(2000);
                if (tun2socksProcess.HasExited)
                {
                    LogToUi("tun2socks завершился неожиданно.");
                    return false;
                }

                // Configure TUN adapter IP
                if (!await RunNetshAsync("interface ipv4 set address name=\"anarise\" source=static address=10.0.85.1 mask=255.255.255.0"))
                {
                    LogToUi("Не удалось назначить IPv4-адрес адаптеру anarise.");
                    return false;
                }
                await Task.Delay(500);

                if (!await RunNetshAsync("interface ipv4 set dnsservers name=\"anarise\" static address=1.1.1.1 register=none validate=no"))
                {
                    LogToUi("Не удалось назначить удалённый DNS адаптеру anarise.");
                    return false;
                }
                await RunNetshAsync("interface ipv4 add dnsservers name=\"anarise\" address=8.8.8.8 index=2 validate=no", ignoreError: true);

                // Route VPN server IP directly through real gateway
                if (!string.IsNullOrEmpty(savedServerIp) && !string.IsNullOrEmpty(savedDefaultGateway))
                {
                    await RunRouteAsync($"delete {savedServerIp}", ignoreError: true);
                    if (!await RunRouteAsync($"add {savedServerIp} mask 255.255.255.255 {savedDefaultGateway} metric 2"))
                    {
                        LogToUi("Не удалось исключить VPN-сервер из туннельного маршрута.");
                        return false;
                    }
                }
                else
                {
                    LogToUi("Не удалось определить IPv4-шлюз для обходного маршрута VPN-сервера.");
                    return false;
                }

                // Set default route through TUN
                await RunNetshAsync("interface ipv4 delete route 0.0.0.0/1 \"anarise\" 10.0.85.1", ignoreError: true);
                await RunNetshAsync("interface ipv4 delete route 128.0.0.0/1 \"anarise\" 10.0.85.1", ignoreError: true);
                bool lowerRouteAdded = await RunNetshAsync("interface ipv4 add route 0.0.0.0/1 \"anarise\" 10.0.85.1 metric=5");
                bool upperRouteAdded = await RunNetshAsync("interface ipv4 add route 128.0.0.0/1 \"anarise\" 10.0.85.1 metric=5");
                if (!lowerRouteAdded || !upperRouteAdded)
                {
                    LogToUi("Не удалось установить IPv4-маршруты VPN-туннеля.");
                    return false;
                }

                LogToUi("VPN-туннель активирован.");
                return true;
            }
            catch (Exception ex)
            {
                LogToUi("Ошибка запуска tun2socks: " + ex.Message);
                return false;
            }
        }

        private void StopTun2Socks()
        {
            var proc = tun2socksProcess;
            try
            {
                // Remove routes
                if (!string.IsNullOrEmpty(savedServerIp) && !string.IsNullOrEmpty(savedDefaultGateway))
                {
                    _ = RunRouteAsync($"delete {savedServerIp}", ignoreError: true);
                }
                _ = RunNetshAsync("interface ip delete route 0.0.0.0/1 \"anarise\" 10.0.85.1", ignoreError: true);
                _ = RunNetshAsync("interface ip delete route 128.0.0.0/1 \"anarise\" 10.0.85.1", ignoreError: true);

                if (proc != null && !proc.HasExited)
                {
                    proc.Kill(true);
                    proc.WaitForExit(3000);
                }
            }
            catch { }
            finally
            {
                if (tun2socksProcess == proc)
                {
                    tun2socksProcess = null;
                }
                proc?.Dispose();
                savedServerIp = null;
                savedDefaultGateway = null;
            }
        }

        private void KillOrphanedProcesses()
        {
            try
            {
                string[] processNames = { "xray", "tun2socks", "hysteria", "mieru" };
                foreach (var name in processNames)
                {
                    foreach (var proc in Process.GetProcessesByName(name))
                    {
                        try
                        {
                            string? mainModulePath = null;
                            try
                            {
                                mainModulePath = proc.MainModule?.FileName;
                            }
                            catch { }

                            // If we could read the path and it is in our binaries path, kill it
                            if (mainModulePath != null && mainModulePath.StartsWith(binariesPath, StringComparison.OrdinalIgnoreCase))
                            {
                                proc.Kill(true);
                                proc.WaitForExit(2000);
                            }
                        }
                        catch { }
                        finally
                        {
                            proc.Dispose();
                        }
                    }
                }
            }
            catch { }
        }

        private bool EnsureLocalPortsAvailable()
        {
            try
            {
                int originalSocksPort = socksPort;
                int originalHttpPort = httpPort;

                if (!DesktopCoreServices.IsLocalPortAvailable(socksPort, requireUdp: true))
                {
                    socksPort = DesktopCoreServices.FindAvailableLocalPort(20808, requireUdp: true, excludedPort: httpPort);
                    LogToUi($"SOCKS-порт {originalSocksPort} занят. Автоматически выбран порт {socksPort}.");
                }

                if (httpPort == socksPort || !DesktopCoreServices.IsLocalPortAvailable(httpPort, requireUdp: false))
                {
                    httpPort = DesktopCoreServices.FindAvailableLocalPort(20809, requireUdp: false, excludedPort: socksPort);
                    LogToUi($"HTTP-порт {originalHttpPort} занят. Автоматически выбран порт {httpPort}.");
                }

                if (socksPort != originalSocksPort || httpPort != originalHttpPort)
                {
                    SaveSettings();
                    PostToUi(new
                    {
                        action = "updateSettings",
                        settings = new
                        {
                            killSwitch,
                            autostart,
                            autoreconnect,
                            bypassLan,
                            socksPort,
                            httpPort,
                            proxyAuthEnabled,
                            proxyUsername,
                            proxyPassword,
                            geoRoutingRules,
                            vpnMode,
                            systemProxy
                        }
                    });
                }

                return true;
            }
            catch (Exception ex)
            {
                LogToUi("Ошибка проверки локальных портов: " + ex.Message);
                return false;
            }
        }

        private async Task<bool> RunNetshAsync(string arguments, bool ignoreError = false)
        {
            try
            {
                var psi = new ProcessStartInfo
                {
                    FileName = "netsh",
                    Arguments = arguments,
                    CreateNoWindow = true,
                    UseShellExecute = false,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true
                };
                using var proc = Process.Start(psi);
                if (proc == null) return false;
                var stdoutTask = proc.StandardOutput.ReadToEndAsync();
                var stderrTask = proc.StandardError.ReadToEndAsync();
                await proc.WaitForExitAsync();
                string output = (await stdoutTask).Trim();
                string error = (await stderrTask).Trim();
                if (proc.ExitCode != 0)
                {
                    if (!ignoreError) LogToUi($"netsh error ({proc.ExitCode}): {error}\n{output}".Trim());
                    return false;
                }
                return true;
            }
            catch (Exception ex)
            {
                if (!ignoreError) LogToUi("netsh error: " + ex.Message);
                return false;
            }
        }

        private async Task<bool> RunRouteAsync(string arguments, bool ignoreError = false)
        {
            try
            {
                var psi = new ProcessStartInfo
                {
                    FileName = "route",
                    Arguments = arguments,
                    CreateNoWindow = true,
                    UseShellExecute = false,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true
                };
                using var proc = Process.Start(psi);
                if (proc == null) return false;
                var stdoutTask = proc.StandardOutput.ReadToEndAsync();
                var stderrTask = proc.StandardError.ReadToEndAsync();
                await proc.WaitForExitAsync();
                string output = (await stdoutTask).Trim();
                string error = (await stderrTask).Trim();
                if (proc.ExitCode != 0)
                {
                    if (!ignoreError) LogToUi($"route error ({proc.ExitCode}): {error}\n{output}".Trim());
                    return false;
                }
                return true;
            }
            catch (Exception ex)
            {
                if (!ignoreError) LogToUi("route error: " + ex.Message);
                return false;
            }
        }

        private string? GetDefaultGateway()
        {
            try
            {
                var nics = System.Net.NetworkInformation.NetworkInterface.GetAllNetworkInterfaces();
                foreach (var nic in nics)
                {
                    if (nic.OperationalStatus != System.Net.NetworkInformation.OperationalStatus.Up) continue;
                    if (nic.NetworkInterfaceType == System.Net.NetworkInformation.NetworkInterfaceType.Loopback) continue;
                    if (nic.Name.Contains("anarise", StringComparison.OrdinalIgnoreCase)) continue;

                    var props = nic.GetIPProperties();
                    foreach (var gw in props.GatewayAddresses)
                    {
                        if (gw.Address.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork)
                        {
                            return gw.Address.ToString();
                        }
                    }
                }
            }
            catch { }
            return null;
        }

        // --- STATISTICS TICKER ---
        private void StartStatsTimer()
        {
            if (statsTimer == null)
            {
                statsTimer = new System.Windows.Threading.DispatcherTimer();
                statsTimer.Interval = TimeSpan.FromSeconds(1);
                statsTimer.Tick += StatsTimer_Tick;
            }
            statsTimer.Start();
        }

        private void StopStatsTimer()
        {
            statsTimer?.Stop();
        }

        private void StatsTimer_Tick(object? sender, EventArgs e)
        {
            if (!isConnected) return;

            if (!CoreHealthMonitor.IsHealthy(coreProcess, tun2socksProcess, vpnMode && tun2socksProcess != null) ||
                (routingProcess != null && routingProcess.HasExited))
            {
                LogToUi("VPN-ядро или tun2socks неожиданно завершилось.");
                StopConnection(preserveKillSwitch: true);
                ScheduleReconnect();
                return;
            }

            try
            {
                var allNics = NetworkInterface.GetAllNetworkInterfaces();
                var targetNic = allNics.FirstOrDefault(n => n.Name.Contains("anarise", StringComparison.OrdinalIgnoreCase)
                                    && n.OperationalStatus == OperationalStatus.Up);

                if (targetNic == null && !string.IsNullOrEmpty(activePhysicalInterfaceName))
                {
                    targetNic = allNics.FirstOrDefault(n => string.Equals(n.Name, activePhysicalInterfaceName, StringComparison.OrdinalIgnoreCase)
                                    && n.OperationalStatus == OperationalStatus.Up);
                }

                if (targetNic != null)
                {
                    var stats = targetNic.GetIPv4Statistics();
                    long bytesSent = stats.BytesSent;
                    long bytesReceived = stats.BytesReceived;

                    var snapshot = statisticsService.Update(bytesSent, bytesReceived);
                    currentUploadSpeed = snapshot.UploadSpeed;
                    currentDownloadSpeed = snapshot.DownloadSpeed;
                }
                else
                {
                    currentUploadSpeed = 0;
                    currentDownloadSpeed = 0;
                }
            }
            catch
            {
                currentUploadSpeed = 0;
                currentDownloadSpeed = 0;
            }

            totalDownloadBytes += currentDownloadSpeed;
            totalUploadBytes += currentUploadSpeed;

            var duration = (DateTime.Now - connectionStartTime).TotalSeconds;

            PostToUi(new
            {
                action = "updateStats",
                uploadSpeed = (long)currentUploadSpeed,
                downloadSpeed = (long)currentDownloadSpeed,
                totalUpload = (long)totalUploadBytes,
                totalDownload = (long)totalDownloadBytes,
                duration = (long)duration
            });
        }

        private void ScheduleReconnect()
        {
            if (!autoreconnect || string.IsNullOrWhiteSpace(currentConfigLink))
            {
                smart.Cancel();
                return;
            }
            if (reconnectInProgress) return;
            if (reconnectAttempts >= 3)
            {
                LogToUi("Автопереподключение остановлено после 3 попыток.");
                return;
            }

            reconnectAttempts++;
            reconnectInProgress = true;
            reconnectCts?.Cancel();
            reconnectCts = new CancellationTokenSource();
            var token = reconnectCts.Token;
            var delaySeconds = (int)Math.Pow(2, reconnectAttempts);

            _ = Task.Run(async () =>
            {
                try
                {
                    await Task.Delay(TimeSpan.FromSeconds(delaySeconds), token);
                    await Dispatcher.InvokeAsync(async () =>
                    {
                        reconnectInProgress = false;
                        if (!token.IsCancellationRequested && !isConnected)
                        {
                            if (smart.HasBackup) await RunSmartAsync(resume: true);
                            else
                            {
                                smart.Cancel();
                                await StartConnection();
                            }
                        }
                    });
                }
                catch (OperationCanceledException) { }
                catch (Exception ex) { LogToUi("Ошибка автопереподключения: " + ex.Message); }
                finally { reconnectInProgress = false; }
            });
            LogToUi($"Автопереподключение через {delaySeconds} с (попытка {reconnectAttempts}/3).");
        }

        // --- EXIT IP CHECKER ---
        private async Task FetchExitIpInfoAsync()
        {
            var exitIp = await DesktopCoreServices.FetchExitIpInfoAsync(socksPort, LogToUi,
                proxyAuthEnabled ? proxyUsername : null, proxyAuthEnabled ? proxyPassword : null);
            if (exitIp != null)
            {
                PostToUi(new { action = "updateExitIp", exitIp = exitIp });
            }
        }

        // --- DNS OVER HTTPS (DoH) RESOLUTION ---
        private Task<string> ResolveDohAsync(string hostname) =>
            DesktopCoreServices.ResolveDohAsync(hostname, LogToUi);

        // --- PING TESTING ---
        private Task<long> MeasurePingAsync(string link) =>
            DesktopCoreServices.MeasureTcpPingAsync(link);
        private async Task CheckPingAsync(string link)
        {
            PostToUi(new { action = "updatePingLoading", link = link, loading = true });
            Interlocked.Increment(ref checking);
            ServerProbeResult result;
            try
            {
                result = await VerifyProxyTrafficAsync(link);
                if (!result.IsUsable) library.Checked(link, result.Status);
            }
            finally { Interlocked.Decrement(ref checking); }
            if (result.IsUsable || result.Status is ProbeStatus.Timeout or ProbeStatus.NetworkError or ProbeStatus.UnexpectedResponse)
                library.Quality.Record(link, result.IsUsable);
            PostToUi(new { action = "updatePing", link = link, latency = result.Latency, verificationStatus = result.Label });
        }

        private async Task CheckAllPingsAsync()
        {
            var tasks = configHistory.Select(link => CheckPingAsync(link)).ToArray();
            await Task.WhenAll(tasks);
        }

        // A TCP handshake alone accepts many expired or incorrectly configured
        // public profiles. Start an isolated core and require real proxy traffic.
        private readonly System.Threading.SemaphoreSlim validationSlots = new(3, 3);
        private async Task<ServerProbeResult> VerifyProxyTrafficAsync(string link)
        {
            if (isConnected) return new(ProbeStatus.Busy);
            await validationSlots.WaitAsync();
            try
            {
                binariesSetupTask ??= CheckAndDownloadBinaries();
                await binariesSetupTask;
                if (isConnected) return new(ProbeStatus.Busy);
                var result = await new ServerProbe(binariesPath, appDataPath).CheckAsync(link);
                if (result.IsUsable) library.Checked(link, result.Status);
                return result;
            }
            finally { validationSlots.Release(); }
        }
        // --- EXTERNAL CONFIGS FETCH ---
        private async Task RefreshExternalConfigsAsync(string? customUrl = null, string? customContent = null, string? customName = null)
        {
            if (externalScanInProgress) return;
            if (isConnected)
            {
                PostToUi(new { action = "updateExternalStatus", statusText = "Отключите VPN перед проверкой внешнего списка" });
                return;
            }
            externalScanInProgress = true;
            externalScanCts?.Cancel();
            externalScanCts = new CancellationTokenSource();
            var scanToken = externalScanCts.Token;
            try
            {
                PostToUi(new { action = "updateExternalScanning", scanning = true });
                PostToUi(new { action = "updateExternalConfigs", configs = new object[0] });
                PostToUi(new { action = "updateExternalStatus", statusText = "Подготовка VPN-модулей..." });
                binariesSetupTask ??= CheckAndDownloadBinaries();
                await binariesSetupTask;
                if (!new[] { "xray.exe", "hysteria.exe", "mieru.exe" }.Any(name => File.Exists(Path.Combine(binariesPath, name))))
                {
                    PostToUi(new { action = "updateExternalStatus", statusText = "Проверка недоступна: VPN-модули не установлены. Подробности в логах." });
                    return;
                }
                SourceLoadResult loaded;
                int totalSources;
                if (!string.IsNullOrWhiteSpace(customUrl))
                {
                    PostToUi(new { action = "updateExternalStatus", statusText = "Загрузка списка по ссылке..." });
                    loaded = await ExternalSourceLoader.FetchCustomUrlAsync(customUrl, LogToUi);
                    totalSources = 1;
                }
                else if (customContent != null)
                {
                    string label = string.IsNullOrWhiteSpace(customName) ? "файл" : customName.Trim();
                    PostToUi(new { action = "updateExternalStatus", statusText = $"Чтение списка из {label}..." });
                    loaded = ExternalSourceLoader.ParseCustomContent(customContent, label, LogToUi);
                    totalSources = 1;
                }
                else
                {
                    PostToUi(new { action = "updateExternalStatus", statusText = "Загрузка свежих списков GitHub..." });
                    var sources = ExternalSources.Load(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "external-sources.json"));
                    loaded = await ExternalSourceLoader.FetchAsync(sources, LogToUi);
                    totalSources = sources.Count;
                }
                var uniqueLinks = loaded.Links;
                if (uniqueLinks.Count == 0)
                {
                    PostToUi(new { action = "updateExternalConfigs", configs = new object[0] });
                    PostToUi(new { action = "updateExternalStatus", statusText = $"Не удалось получить поддерживаемые конфигурации: источников с ошибками {loaded.FailedSources}/{totalSources}. Подробности в логах." });
                    return;
                }
                var live = new System.Collections.Concurrent.ConcurrentBag<ExternalScanCandidate>();
                var scanResult = await ExternalConfigScanner.ScanAsync(
                    uniqueLinks, MeasurePingAsync, VerifyProxyTrafficAsync,
                    checkedCount => PostToUi(new { action = "updateExternalStatus", statusText = $"Проверка конфигураций ({checkedCount}/{uniqueLinks.Count}); источников: {loaded.LoadedSources}/{totalSources}..." }),
                    trafficCount => PostToUi(new { action = "updateExternalStatus", statusText = $"Проверка HTTPS через VPN (проверено: {trafficCount}, найдено: {live.Count})..." }),
                    configBatchSize: ExternalConfigBatchSize, trafficBatchSize: ExternalTrafficBatchSize,
                    onVerified: candidate =>
                    {
                        live.Add(candidate);
                        PostToUi(new { action = "updateExternalConfigs", configs = live.OrderBy(c => c.Latency).Select(c => new
                        { link = c.Link, latency = c.Latency, verificationStatus = new ServerProbeResult(c.Status).Label, verifiedAt = c.VerifiedAt }).ToList() });
                    },
                    cancellationToken: scanToken);
                var sortedConfigs = scanResult.WorkingConfigs.Select(c => new
                { link = c.Link, latency = c.Latency, verificationStatus = new ServerProbeResult(c.Status).Label, verifiedAt = c.VerifiedAt }).ToList();
                var checkedAt = scanResult.WorkingConfigs.Select(c => c.VerifiedAt ?? DateTimeOffset.UtcNow).DefaultIfEmpty(DateTimeOffset.UtcNow).Min();
                try { File.WriteAllText(externalCachePath, JsonSerializer.Serialize(new { checkedAt, configs = sortedConfigs })); } catch { }
                PostToUi(new { action = "updateExternalConfigs", configs = sortedConfigs, checkedAt });
                int full = scanResult.WorkingConfigs.Count(c => c.Status == ProbeStatus.Verified);
                int partial = scanResult.WorkingConfigs.Count - full;
                string errors = string.Join(", ", scanResult.ErrorCounts.Select(kv => $"{new ServerProbeResult(kv.Key).Label}: {kv.Value}"));
                if (errors.Length > 0) LogToUi("Результаты проверки: " + errors);
                int localErrors = scanResult.ErrorCounts.Where(kv => kv.Key is ProbeStatus.MissingEngine or ProbeStatus.EngineStartFailed or ProbeStatus.Busy).Sum(kv => kv.Value);
                string status = sortedConfigs.Count > 0 ? $"Трафик подтверждён: {full}, частичная доступность: {partial}"
                    : localErrors > 0 ? $"Трафик не подтверждён; ошибок проверки: {localErrors}. Подробности в логах."
                    : "Рабочий HTTPS-трафик не подтверждён";
                PostToUi(new { action = "updateExternalStatus", statusText = status + $" (проверено: {scanResult.TrafficChecks}/{uniqueLinks.Count}; источников: {loaded.LoadedSources}/{totalSources})" });
            }
            catch (OperationCanceledException)
            {
                LogToUi("Проверка внешних списков остановлена пользователем.");
                PostToUi(new { action = "updateExternalStatus", statusText = "Проверка остановлена пользователем." });
            }
            catch (Exception ex)
            {
                LogToUi("Проверка внешних списков: " + ex.GetType().Name);
                PostToUi(new { action = "updateExternalStatus", statusText = "Ошибка проверки внешних списков. Подробности в логах." });
            }
            finally
            {
                externalScanInProgress = false;
                PostToUi(new { action = "updateExternalScanning", scanning = false });
            }
        }
        private string? ChooseSettingsFile(bool save)
        {
            Microsoft.Win32.FileDialog picker = save
                ? new Microsoft.Win32.SaveFileDialog { FileName = "Anarise-settings.json", AddExtension = true }
                : new Microsoft.Win32.OpenFileDialog();
            picker.Filter = english ? "ANARISE settings (*.json)|*.json" : "Настройки ANARISE (*.json)|*.json";
            picker.DefaultExt = ".json";
            return picker.ShowDialog(this) == true ? picker.FileName : null;
        }

        private SettingsProfile Snapshot() => new()
        {
            Format = "anarise-settings", Version = 1, Theme = theme,
            KillSwitch = killSwitch, Autostart = autostart, Autoreconnect = autoreconnect,
            GeoRoutingRules = geoRoutingRules,
            Desktop = new()
            {
                Mode = vpnMode ? "tun" : (systemProxy ? "systemProxy" : "proxyOnly"), SocksPort = socksPort, HttpPort = httpPort,
                BypassLan = bypassLan, ProxyAuthEnabled = proxyAuthEnabled, MinimizeToTray = minimizeToTray
            }
        };

        private void AssignProfile(SettingsProfile profile)
        {
            theme = profile.Theme;
            killSwitch = profile.KillSwitch;
            autostart = profile.Autostart;
            autoreconnect = profile.Autoreconnect;
            geoRoutingRules = profile.GeoRoutingRules;
            if (profile.Desktop is not { } d) return;
            vpnMode = d.Mode == "tun";
            systemProxy = d.Mode == "systemProxy";
            socksPort = d.SocksPort;
            httpPort = d.HttpPort;
            bypassLan = d.BypassLan;
            proxyAuthEnabled = d.ProxyAuthEnabled;
            minimizeToTray = d.MinimizeToTray ?? minimizeToTray;
        }

        private void ApplyProfile(SettingsProfile profile)
        {
            var old = Snapshot();
            AssignProfile(profile);
            try { SaveSettings(); }
            catch { AssignProfile(old); throw; }
            if (old.Autostart != autostart) SetAutostartRegistry(autostart);
            if (old.KillSwitch && !killSwitch) SystemProxyManager.SetKillSwitchBlocked(false);
            SyncSettingsAndHistory();
        }

        private void ApplySubscription(List<string> links)
        {
            SecureStorage.Write(configHistoryPath, JsonSerializer.Serialize(links));
            configHistory.Clear();
            configHistory.AddRange(links);
            if (!isConnected && !links.Contains(currentConfigLink))
            {
                currentConfigLink = links.FirstOrDefault() ?? "";
                SaveSettings();
                PostToUi(new { action = "updateSelectedConfig", link = currentConfigLink });
            }
            PostToUi(new { action = "updateHistory", history = configHistory });
        }

        private int checking;
            private int testingSpeed;

        private async Task TestSpeedAsync(string link)
        {
            if (Interlocked.Exchange(ref testingSpeed, 1) != 0) return;
            ServerProbeResult result = new(ProbeStatus.Busy);
            try
            {
                if (isConnected || smart.Active) return;
                binariesSetupTask ??= CheckAndDownloadBinaries();
                await binariesSetupTask;
                await validationSlots.WaitAsync();
                try
                {
                    if (!isConnected && !smart.Active)
                        result = await new ServerProbe(binariesPath, appDataPath).CheckAsync(link, speed: true);
                }
                finally { validationSlots.Release(); }
            }
            catch { result = new(ProbeStatus.EngineStartFailed); }
            finally
            {
                Interlocked.Exchange(ref testingSpeed, 0);
                if (result.Mbps > 0) library.Checked(link, ProbeStatus.Verified);
                PostToUi(new { action = "speedResult", link, mbps = result.Mbps, error = result.Label });
            }
        }

        // --- CLIPBOARD PASTE ---
        private void PasteFromClipboard()
        {
            if (!Clipboard.ContainsText())
            {
                PostToUi(new { action = "showToast", message = "Буфер обмена пуст" });
                return;
            }

            string text = Clipboard.GetText().Trim();
            if (text.StartsWith("vless://") || text.StartsWith("vmess://") || text.StartsWith("naive+https://") || text.StartsWith("hysteria2://") || text.StartsWith("hy2://") || text.StartsWith("mieru://") || text.StartsWith("mierus://") || text.Contains("type: mieru") || text.Contains("type: \"mieru\"") || text.Contains("type: 'mieru'"))
            {
                if (!configHistory.Contains(text))
                {
                    configHistory.Insert(0, text);
                    SaveHistory();
                    currentConfigLink = text;
                    SaveSettings();
                    PostToUi(new { action = "updateSelectedConfig", link = currentConfigLink });
                    PostToUi(new { action = "updateHistory", history = configHistory });
                    PostToUi(new { action = "showToast", message = "Конфигурация добавлена!" });
                }
                else
                {
                    currentConfigLink = text;
                    SaveSettings();
                    PostToUi(new { action = "updateSelectedConfig", link = currentConfigLink });
                    PostToUi(new { action = "showToast", message = "Конфигурация выбрана!" });
                }
            }
            else
            {
                PostToUi(new { action = "showToast", message = "Неподдерживаемый формат ссылки в буфере обмена" });
            }
        }

        // --- BINARY AUTO-DOWNLOADER ---
        private async Task CheckAndDownloadBinaries()
        {
            TrustedBinaryManifest manifest;
            try
            {
                manifest = TrustedBinaryManifest.Load(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "trusted-binaries.json"));
            }
            catch (Exception ex)
            {
                LogToUi("Загрузка модулей остановлена: доверенный manifest недоступен или поврежден: " + ex.Message);
                PostToUi(new { action = "downloadProgress", downloading = false, progress = 0 });
                return;
            }

            var xrayArtifact = manifest.GetRequired("xray");
            var hysteriaArtifact = manifest.GetRequired("hysteria");
            var mieruArtifact = manifest.GetRequired("mieru");
            var tun2SocksArtifact = manifest.GetRequired("tun2socks");
            var wintunArtifact = manifest.GetRequired("wintun");
            var trustedInstallState = LoadTrustedInstallState();

            string xrayExe = Path.Combine(binariesPath, "xray.exe");
            string hysteriaExe = Path.Combine(binariesPath, "hysteria.exe");
            string tun2socksExe = Path.Combine(binariesPath, "tun2socks.exe");
            string wintunDll = Path.Combine(binariesPath, "wintun.dll");
            string mieruExe = Path.Combine(binariesPath, "mieru.exe");

            bool needsXray = !IsTrustedInstalled("xray", xrayExe, xrayArtifact, trustedInstallState)
                || !File.Exists(Path.Combine(binariesPath, "geoip.dat"))
                || !File.Exists(Path.Combine(binariesPath, "geosite.dat"))
                || !IsXrayVersionAtLeast(xrayExe, RequiredXrayVersion);
            bool needsHysteria = !IsTrustedInstalled("hysteria", hysteriaExe, hysteriaArtifact, trustedInstallState);
            bool needsTun2Socks = !IsTrustedInstalled("tun2socks", tun2socksExe, tun2SocksArtifact, trustedInstallState);
            bool needsWintun = !IsTrustedInstalled("wintun", wintunDll, wintunArtifact, trustedInstallState);
            bool needsMieru = !IsTrustedInstalled("mieru", mieruExe, mieruArtifact, trustedInstallState);

            if (needsXray || needsHysteria || needsTun2Socks || needsWintun || needsMieru)
            {
                PostToUi(new { action = "downloadProgress", downloading = true, progress = 0 });
                LogToUi("Запуск процесса загрузки недостающих модулей...");

                try
                {
                    // Calculate progress segments based on what needs downloading
                    int segments = (needsXray ? 1 : 0) + (needsHysteria ? 1 : 0) + (needsTun2Socks ? 1 : 0) + (needsWintun ? 1 : 0) + (needsMieru ? 1 : 0);
                    int segSize = 100 / segments;
                    int pos = 0;

                    if (needsXray)
                    {
                        LogToUi("Загрузка Xray-core...");
                        string xrayZip = Path.Combine(appDataPath, "xray.zip");
                        await DownloadVerifiedArtifactWithProgress(xrayArtifact, xrayZip, pos, pos + segSize);

                        LogToUi("Распаковка Xray-core...");
                        await Task.Run(() => {
                            ZipFile.ExtractToDirectory(xrayZip, binariesPath, true);
                        });
                        File.Delete(xrayZip);
                        if (!IsXrayVersionAtLeast(xrayExe, RequiredXrayVersion))
                        {
                            throw new InvalidDataException($"Установлена неподдерживаемая версия Xray; требуется {RequiredXrayVersion} или новее.");
                        }
                        MarkTrustedInstalled("xray", xrayArtifact, trustedInstallState);
                        SaveTrustedInstallState(trustedInstallState);
                        LogToUi("Xray-core успешно установлен.");
                        pos += segSize;
                    }

                    if (needsHysteria)
                    {
                        LogToUi("Загрузка Hysteria2...");
                        await DownloadVerifiedArtifactWithProgress(hysteriaArtifact, hysteriaExe, pos, pos + segSize);
                        MarkTrustedInstalled("hysteria", hysteriaArtifact, trustedInstallState);
                        SaveTrustedInstallState(trustedInstallState);
                        LogToUi("Hysteria2 успешно установлен.");
                        pos += segSize;
                    }

                    if (needsMieru)
                    {
                        LogToUi("Загрузка Mieru...");
                        string mieruZip = Path.Combine(appDataPath, "mieru.zip");
                        await DownloadVerifiedArtifactWithProgress(mieruArtifact, mieruZip, pos, pos + segSize);

                        LogToUi("Распаковка Mieru...");
                        await Task.Run(() => {
                            ZipFile.ExtractToDirectory(mieruZip, binariesPath, true);
                        });
                        File.Delete(mieruZip);
                        MarkTrustedInstalled("mieru", mieruArtifact, trustedInstallState);
                        SaveTrustedInstallState(trustedInstallState);
                        LogToUi("Mieru успешно установлен.");
                        pos += segSize;
                    }

                    if (needsTun2Socks)
                    {
                        LogToUi("Загрузка tun2socks (VPN-туннель)...");
                        string tunZip = Path.Combine(appDataPath, "tun2socks.zip");
                        await DownloadVerifiedArtifactWithProgress(tun2SocksArtifact, tunZip, pos, pos + segSize);
                        
                        LogToUi("Распаковка tun2socks...");
                        await Task.Run(() => {
                            ZipFile.ExtractToDirectory(tunZip, binariesPath, true);
                            // Rename to consistent name
                            string extracted = Path.Combine(binariesPath, "tun2socks-windows-amd64.exe");
                            if (File.Exists(extracted) && !File.Exists(tun2socksExe))
                            {
                                File.Move(extracted, tun2socksExe);
                            }
                        });
                        File.Delete(tunZip);
                        MarkTrustedInstalled("tun2socks", tun2SocksArtifact, trustedInstallState);
                        SaveTrustedInstallState(trustedInstallState);
                        LogToUi("tun2socks успешно установлен.");
                        pos += segSize;
                    }

                    if (needsWintun)
                    {
                        LogToUi("Загрузка Wintun (драйвер TUN)...");
                        string wintunZip = Path.Combine(appDataPath, "wintun.zip");
                        await DownloadVerifiedArtifactWithProgress(wintunArtifact, wintunZip, pos, pos + segSize);
                        
                        LogToUi("Распаковка Wintun...");
                        await Task.Run(() => {
                            using (ZipArchive archive = ZipFile.OpenRead(wintunZip))
                            {
                                var entry = archive.GetEntry("wintun/bin/amd64/wintun.dll");
                                if (entry != null)
                                {
                                    entry.ExtractToFile(wintunDll, true);
                                }
                                else
                                {
                                    throw new FileNotFoundException("wintun.dll not found in wintun-0.14.1.zip");
                                }
                            }
                        });
                        File.Delete(wintunZip);
                        MarkTrustedInstalled("wintun", wintunArtifact, trustedInstallState);
                        SaveTrustedInstallState(trustedInstallState);
                        LogToUi("Wintun успешно установлен.");
                    }

                    PostToUi(new { action = "downloadProgress", downloading = false, progress = 100 });
                    LogToUi("Установка модулей полностью завершена!");
                }
                catch (Exception ex)
                {
                    LogToUi("Ошибка скачивания файлов: " + ex.Message);
                    MessageBox.Show("Ошибка скачивания модулей:\n" + ex.Message, "Ошибка");
                    PostToUi(new { action = "downloadProgress", downloading = false, progress = 0 });
                }
            }

        }

        private static bool IsXrayVersionAtLeast(string executablePath, string requiredVersion)
        {
            if (!File.Exists(executablePath) || !Version.TryParse(requiredVersion, out var minimum))
                return false;

            try
            {
                var psi = new ProcessStartInfo
                {
                    FileName = executablePath,
                    Arguments = "version",
                    CreateNoWindow = true,
                    UseShellExecute = false,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true
                };
                using var process = Process.Start(psi);
                if (process == null) return false;
                string output = process.StandardOutput.ReadToEnd();
                process.WaitForExit(5000);
                if (process.ExitCode != 0) return false;

                const string marker = "Xray ";
                int start = output.IndexOf(marker, StringComparison.OrdinalIgnoreCase);
                if (start < 0) return false;
                start += marker.Length;
                int end = output.IndexOfAny(new[] { ' ', '\r', '\n' }, start);
                string rawVersion = end > start ? output.Substring(start, end - start) : output.Substring(start);
                return Version.TryParse(rawVersion.TrimStart('v'), out var installed) && installed >= minimum;
            }
            catch
            {
                return false;
            }
        }

        private async Task DownloadFileWithProgress(string url, string destination, int startPercentage, int endPercentage)
        {
            using var handler = new HttpClientHandler
            {
                AutomaticDecompression = DecompressionMethods.All
            };
            using (var client = new HttpClient(handler)
            {
                Timeout = BinaryDownloadTimeout
            })
            {
                client.DefaultRequestHeaders.UserAgent.ParseAdd("ANARISE-VPN-WindowsClient/1.4");
                using (var response = await client.GetAsync(url, HttpCompletionOption.ResponseHeadersRead))
                {
                    response.EnsureSuccessStatusCode();
                    var totalBytes = response.Content.Headers.ContentLength ?? -1L;
                    var canReportProgress = totalBytes != -1;

                    using (var fileStream = new FileStream(destination, FileMode.Create, FileAccess.Write, FileShare.None, 8192, true))
                    {
                        using (var stream = await response.Content.ReadAsStreamAsync())
                        {
                            var buffer = new byte[8192];
                            var totalRead = 0L;
                            var bytesRead = 0;

                            while ((bytesRead = await stream.ReadAsync(buffer, 0, buffer.Length)) > 0)
                            {
                                await fileStream.WriteAsync(buffer, 0, bytesRead);
                                totalRead += bytesRead;

                                if (canReportProgress)
                                {
                                    double percentage = (double)totalRead / totalBytes;
                                    double relativePercentage = startPercentage + (percentage * (endPercentage - startPercentage));
                                    PostToUi(new { action = "downloadProgress", downloading = true, progress = (int)relativePercentage });
                                }
                            }
                        }
                    }
                }
            }
        }

        private void CleanupRuntimeConfigFiles()
        {
            foreach (var fileName in new[] { "xray_config.json", "hysteria_config.json", "mieru_config.json", "geo_router_config.json" })
            {
                try
                {
                    var path = Path.Combine(appDataPath, fileName);
                    if (File.Exists(path)) File.Delete(path);
                }
                catch { }
            }
        }

        private async Task DownloadVerifiedArtifactWithProgress(
            TrustedBinaryArtifact artifact,
            string destination,
            int startPercentage,
            int endPercentage)
        {
            string temporaryPath = destination + ".part";
            try
            {
                if (File.Exists(temporaryPath))
                    File.Delete(temporaryPath);

                await DownloadFileWithProgress(artifact.Url, temporaryPath, startPercentage, endPercentage);
                BinaryIntegrity.VerifySha256(temporaryPath, artifact.Sha256);

                // The temporary file is on the same volume as the destination,
                // so replacement is atomic from the application's perspective.
                File.Move(temporaryPath, destination, true);
                LogToUi($"Проверка SHA-256 пройдена: {Path.GetFileName(destination)}");
            }
            finally
            {
                if (File.Exists(temporaryPath))
                    File.Delete(temporaryPath);
            }
        }

        private Dictionary<string, string> LoadTrustedInstallState()
        {
            var path = Path.Combine(appDataPath, "trusted-installation.json");
            if (!File.Exists(path))
                return new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

            try
            {
                return JsonSerializer.Deserialize<Dictionary<string, string>>(File.ReadAllText(path))
                    ?? new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            }
            catch
            {
                return new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            }
        }

        private bool IsTrustedInstalled(
            string name,
            string outputPath,
            TrustedBinaryArtifact artifact,
            IReadOnlyDictionary<string, string> state)
        {
            return File.Exists(outputPath)
                && state.TryGetValue(name, out var installedHash)
                && installedHash.Equals(artifact.Sha256, StringComparison.OrdinalIgnoreCase);
        }

        private void MarkTrustedInstalled(
            string name,
            TrustedBinaryArtifact artifact,
            IDictionary<string, string> state)
        {
            state[name] = artifact.Sha256;
        }

        private void SaveTrustedInstallState(IReadOnlyDictionary<string, string> state)
        {
            var path = Path.Combine(appDataPath, "trusted-installation.json");
            var temporaryPath = path + ".part";
            File.WriteAllText(temporaryPath, JsonSerializer.Serialize(state));
            File.Move(temporaryPath, path, true);
        }

        // --- SETTINGS STORAGE & SYNC ---
        private void LoadSettings()
        {
            if (!SecureStorage.TryRead(settingsFilePath, out var json))
            {
                json = TryMigratePlaintext(settingsFilePath);
            }

            if (json != null)
            {
                try
                {
                    var settings = JsonSerializer.Deserialize<Dictionary<string, object>>(json);
                    if (settings != null)
                    {
                        if (settings.TryGetValue("theme", out var style) && SettingsProfile.ValidTheme(style?.ToString())) theme = style!.ToString()!;
                        if (settings.TryGetValue("currentConfigLink", out var valLink)) currentConfigLink = valLink?.ToString() ?? "";
                        if (settings.TryGetValue("killSwitch", out var valKs) && valKs != null) killSwitch = Convert.ToBoolean(valKs.ToString());
                        if (settings.TryGetValue("autostart", out var valAs) && valAs != null) autostart = Convert.ToBoolean(valAs.ToString());
                        if (settings.TryGetValue("minimizeToTray", out var valMt) && valMt != null) minimizeToTray = Convert.ToBoolean(valMt.ToString());
                        if (settings.TryGetValue("autoreconnect", out var valAr) && valAr != null) autoreconnect = Convert.ToBoolean(valAr.ToString());
                        if (settings.TryGetValue("bypassLan", out var valBl) && valBl != null) bypassLan = Convert.ToBoolean(valBl.ToString());
                        if (settings.TryGetValue("socksPort", out var valSp) && valSp != null) socksPort = Convert.ToInt32(valSp.ToString());
                        if (settings.TryGetValue("httpPort", out var valHp) && valHp != null) httpPort = Convert.ToInt32(valHp.ToString());
                        if (settings.TryGetValue("proxyAuthEnabled", out var auth) && auth != null) proxyAuthEnabled = Convert.ToBoolean(auth.ToString());
                        if (settings.TryGetValue("proxyUsername", out var username) && username != null) proxyUsername = username.ToString() ?? proxyUsername;
                        if (settings.TryGetValue("proxyPassword", out var password) && password != null) proxyPassword = password.ToString() ?? proxyPassword;
                        if (settings.TryGetValue("geoRoutingRules", out var geoRules) && geoRules != null) geoRoutingRules = geoRules.ToString() ?? "";
                        if (settings.TryGetValue("vpnMode", out var valVm) && valVm != null) vpnMode = Convert.ToBoolean(valVm.ToString());
                        if (settings.TryGetValue("systemProxy", out var valSp2) && valSp2 != null) systemProxy = Convert.ToBoolean(valSp2.ToString());
                    }
                }
                catch { }
            }
        }

        private void SaveSettings()
        {
            var settings = new Dictionary<string, object>
            {
                ["currentConfigLink"] = currentConfigLink,
                ["theme"] = theme,
                ["killSwitch"] = killSwitch,
                ["autostart"] = autostart,
                ["minimizeToTray"] = minimizeToTray,
                ["autoreconnect"] = autoreconnect,
                ["bypassLan"] = bypassLan,
                ["socksPort"] = socksPort,
                ["httpPort"] = httpPort,
                ["proxyAuthEnabled"] = proxyAuthEnabled,
                ["proxyUsername"] = proxyUsername,
                ["proxyPassword"] = proxyPassword,
                ["geoRoutingRules"] = geoRoutingRules,
                ["vpnMode"] = vpnMode,
                ["systemProxy"] = systemProxy
            };
            SecureStorage.Write(settingsFilePath, JsonSerializer.Serialize(settings));
        }

        private void LoadHistory()
        {
            if (!SecureStorage.TryRead(configHistoryPath, out var json))
            {
                json = TryMigratePlaintext(configHistoryPath);
            }

            if (json != null)
            {
                try
                {
                    configHistory = JsonSerializer.Deserialize<List<string>>(json) ?? new List<string>();
                }
                catch { }
            }
        }

        private void SaveHistory()
        {
            SecureStorage.Write(configHistoryPath, JsonSerializer.Serialize(configHistory));
        }

        private static string? TryMigratePlaintext(string path)
        {
            try
            {
                if (!File.Exists(path)) return null;
                var plaintext = File.ReadAllText(path);
                SecureStorage.Write(path, plaintext);
                return plaintext;
            }
            catch
            {
                return null;
            }
        }

        private void SyncSettingsAndHistory()
        {
            var settingsObj = new
            {
                appVersion = AppVersion,
                theme,
                killSwitch = killSwitch,
                autostart = autostart,
                minimizeToTray = minimizeToTray,
                autoreconnect = autoreconnect,
                bypassLan = bypassLan,
                socksPort = socksPort,
                httpPort = httpPort,
                proxyAuthEnabled = proxyAuthEnabled,
                proxyUsername = proxyUsername,
                proxyPassword = proxyPassword,
                geoRoutingRules = geoRoutingRules,
                vpnMode = vpnMode,
                systemProxy = systemProxy
            };

            PostToUi(new { action = "updateSettings", settings = settingsObj });
            PostToUi(new { action = "updateHistory", history = configHistory });
            PostToUi(new { action = "updateSelectedConfig", link = currentConfigLink });

            // Old cache formats and expired results never appear as live servers.
            if (File.Exists(externalCachePath))
            {
                try
                {
                    var cache = JsonNode.Parse(File.ReadAllText(externalCachePath));
                    var checkedAt = cache?["checkedAt"]?.GetValue<DateTimeOffset>();
                    if (checkedAt.HasValue && DateTimeOffset.UtcNow - checkedAt.Value < TimeSpan.FromMinutes(15))
                    {
                        PostToUi(new { action = "updateExternalConfigs", configs = cache!["configs"], checkedAt });
                        PostToUi(new { action = "updateExternalStatus", statusText = "Сохранённая проверка: " + checkedAt.Value.ToLocalTime().ToString("HH:mm") });
                    }
                }
                catch { }
            }
            // Wait brief moment and load status
            PostToUi(new { action = "updateState", state = isConnected ? "CONNECTED" : "DISCONNECTED" });
        }

        private void UpdateSetting(string name, bool val)
        {
            switch (name)
            {
                case "killSwitch":
                    killSwitch = val;
                    if (!val)
                    {
                        SystemProxyManager.SetKillSwitchBlocked(false);
                    }
                    break;
                case "autostart":
                    autostart = val;
                    SetAutostartRegistry(val);
                    break;
                case "minimizeToTray":
                    minimizeToTray = val;
                    break;
                case "autoreconnect":
                    autoreconnect = val;
                    break;
                case "bypassLan":
                    bypassLan = val;
                    if (isConnected && !vpnMode && systemProxy)
                    {
                        SystemProxyManager.SetProxy(true, $"127.0.0.1:{httpPort}", bypassLan);
                    }
                    break;
                case "vpnMode":
                    vpnMode = val;
                    break;
                case "systemProxy":
                    systemProxy = val;
                    if (isConnected && !vpnMode)
                    {
                        if (val)
                        {
                            SystemProxyManager.SetProxy(true, $"127.0.0.1:{httpPort}", bypassLan);
                        }
                        else
                        {
                            SystemProxyManager.DisableProxy();
                        }
                    }
                    break;
                case "proxyAuthEnabled":
                    proxyAuthEnabled = val;
                    if (isConnected)
                    {
                        LogToUi("Аутентификация применяется при следующем подключении.");
                    }
                    break;
            }
            SaveSettings();
        }

        private void UpdatePortSetting(string name, int val)
        {
            if (val < 1 || val > 65535) return;
            switch (name)
            {
                case "socksPort": socksPort = val; break;
                case "httpPort": httpPort = val; break;
            }
            SaveSettings();
        }

        private void SetConnectionMode(string? mode)
        {
            if (isConnected)
            {
                PostToUi(new { action = "showToast", message = "Отключите VPN, чтобы сменить режим" });
                return;
            }

            if (string.Equals(mode, "tun", StringComparison.OrdinalIgnoreCase))
            {
                vpnMode = true;
                systemProxy = false;
            }
            else if (string.Equals(mode, "systemProxy", StringComparison.OrdinalIgnoreCase))
            {
                vpnMode = false;
                systemProxy = true;
            }
            else if (string.Equals(mode, "proxyOnly", StringComparison.OrdinalIgnoreCase))
            {
                vpnMode = false;
                systemProxy = false;
            }
            else
            {
                return;
            }

            SaveSettings();
            PostToUi(new { action = "updateSettings", settings = new { vpnMode, systemProxy } });
        }

        private void UpdateGeoRoutingRules(string value)
        {
            try
            {
                GeoRouting.Parse(value);
                geoRoutingRules = value;
                SaveSettings();
                if (isConnected) LogToUi("Geo-правила сохранены и применятся при следующем подключении.");
            }
            catch (FormatException ex)
            {
                LogToUi("Geo-правила не сохранены: " + ex.Message);
                PostToUi(new { action = "showToast", message = "Проверьте формат geo-правил" });
                PostToUi(new { action = "updateSettings", settings = new { geoRoutingRules } });
            }
        }

        private const string AutostartTaskName = "AnariseVPN";

        private void SetAutostartRegistry(bool enable)
        {
            try
            {
                // Always clean up the legacy Run key: Windows silently blocks
                // requireAdministrator apps from launching via HKCU\...\Run.
                try
                {
                    using RegistryKey? rk = Registry.CurrentUser.OpenSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\Run", true);
                    rk?.DeleteValue("AnariseVPN", false);
                }
                catch { }

                if (!enable)
                {
                    RunSchtasks($"/Delete /TN \"{AutostartTaskName}\" /F");
                    return;
                }

                string? exePath = Process.GetCurrentProcess().MainModule?.FileName;
                if (string.IsNullOrEmpty(exePath))
                {
                    LogToUi("Ошибка установки автозапуска: не удалось определить путь к исполняемому файлу.");
                    return;
                }

                string exeDir = Path.GetDirectoryName(exePath) ?? "";
                string userId = System.Security.Principal.WindowsIdentity.GetCurrent().Name;
                string escapedUser = System.Security.SecurityElement.Escape(userId);
                string escapedExe = System.Security.SecurityElement.Escape(exePath);
                string escapedDir = System.Security.SecurityElement.Escape(exeDir);

                string xml = $"""
                    <?xml version="1.0" encoding="UTF-16"?>
                    <Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
                      <Triggers>
                        <LogonTrigger>
                          <Enabled>true</Enabled>
                          <UserId>{escapedUser}</UserId>
                          <Delay>PT5S</Delay>
                        </LogonTrigger>
                      </Triggers>
                      <Principals>
                        <Principal id="Author">
                          <UserId>{escapedUser}</UserId>
                          <LogonType>InteractiveToken</LogonType>
                          <RunLevel>HighestAvailable</RunLevel>
                        </Principal>
                      </Principals>
                      <Settings>
                        <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
                        <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
                        <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
                        <AllowHardTerminate>true</AllowHardTerminate>
                        <StartWhenAvailable>true</StartWhenAvailable>
                        <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
                        <Enabled>true</Enabled>
                      </Settings>
                      <Actions Context="Author">
                        <Exec>
                          <Command>{escapedExe}</Command>
                          <WorkingDirectory>{escapedDir}</WorkingDirectory>
                        </Exec>
                      </Actions>
                    </Task>
                    """;

                string tempXml = Path.Combine(Path.GetTempPath(), $"anarise-autostart-{Guid.NewGuid():N}.xml");
                try
                {
                    File.WriteAllText(tempXml, xml, Encoding.Unicode);
                    var (exitCode, output) = RunSchtasks($"/Create /TN \"{AutostartTaskName}\" /XML \"{tempXml}\" /F");
                    if (exitCode != 0)
                    {
                        LogToUi($"Ошибка установки автозапуска (schtasks код {exitCode}): {output.Trim()}");
                    }
                }
                finally
                {
                    try { if (File.Exists(tempXml)) File.Delete(tempXml); } catch { }
                }
            }
            catch (Exception ex)
            {
                LogToUi("Ошибка установки автозапуска: " + ex.Message);
            }
        }

        private static (int ExitCode, string Output) RunSchtasks(string arguments)
        {
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), "schtasks.exe"),
                    Arguments = arguments,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true
                }
            };
            proc.Start();
            string stdout = proc.StandardOutput.ReadToEnd();
            string stderr = proc.StandardError.ReadToEnd();
            proc.WaitForExit(10000);
            return (proc.ExitCode, string.IsNullOrWhiteSpace(stderr) ? stdout : stderr);
        }

        private void CheckForUpdates()
        {
            if (updateChecked) return;
            updateChecked = true;

            _ = Task.Run(async () =>
            {
                try
                {
                    using (HttpClient client = new HttpClient())
                    {
                        client.DefaultRequestHeaders.UserAgent.ParseAdd("AnariseVPN-WindowsClient");
                        client.Timeout = TimeSpan.FromSeconds(10);
                        
                        using var response = await client.GetAsync("https://api.github.com/repos/pasnya/anarise-vpn/releases?per_page=10");
                        if (response.IsSuccessStatusCode)
                        {
                            string jsonString = await response.Content.ReadAsStringAsync();
                            var updateResult = UpdateVersionHelper.FindNewerRelease(jsonString, AppVersion, "windows");
                            if (updateResult != null)
                            {
                                await Dispatcher.InvokeAsync(() =>
                                {
                                    PostToUi(new { action = "updateAvailable", version = updateResult.LatestVersion, url = updateResult.DownloadUrl, sha256 = updateResult.Sha256 });
                                });
                            }
                        }
                    }
                }
                catch (Exception ex)
                {
                    Debug.WriteLine("Update check failed: " + ex.Message);
                }
            });
        }

        private async Task InstallUpdateAsync(string url, string? sha256)
        {
            try
            {
                PostToUi(new { action = "updateInstallProgress", message = "Подключение к серверу обновлений…" });
                await desktopUpdateInstaller.InstallAsync(url, sha256, (percent, message) =>
                {
                    PostToUi(new { action = "updateInstallProgress", message = $"{message} ({percent}%)" });
                });
                PostToUi(new { action = "updateInstallStarting", message = "Установщик запущен. Приложение сейчас перезапустится…" });
                await Task.Delay(300);
                await Dispatcher.InvokeAsync(() =>
                {
                    isExplicitExit = true;
                    if (trayIcon != null)
                    {
                        trayIcon.Visible = false;
                        trayIcon.Dispose();
                        trayIcon = null;
                    }
                    Application.Current?.Shutdown();
                });
            }
            catch (Exception ex)
            {
                Interlocked.Exchange(ref updateInstallStarted, 0);
                LogToUi("Не удалось установить обновление: " + ex.Message);
                PostToUi(new { action = "updateInstallFailed", message = "Не удалось установить обновление: " + ex.Message });
            }
        }

        // --- WEBVIEW2 COMMUNICATION UTILS ---
        private void PostToUi(object obj)
        {
            this.Dispatcher.Invoke(() => {
                if (webView != null && webView.CoreWebView2 != null)
                {
                    string json = JsonSerializer.Serialize(obj);
                    webView.CoreWebView2.PostWebMessageAsJson(json);
                }
            });
        }

        private void LogToUi(string message)
        {
            string cleanMsg = message.Replace("\n", " ").Replace("\r", " ").Trim();
            if (string.IsNullOrEmpty(cleanMsg)) return;

            // Format date time prefix
            string logLine = $"[{DateTime.Now:HH:mm:ss}] {cleanMsg}";
            PostToUi(new { action = "addLog", log = logLine });
        }
    }


}
