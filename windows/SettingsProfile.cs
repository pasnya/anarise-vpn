using System.IO;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Anarise;

// This is deliberately separate from the private settings file, which also contains credentials.
internal sealed record DesktopOptions
{
    public required string Mode { get; init; }
    public required int SocksPort { get; init; }
    public required int HttpPort { get; init; }
    public required bool BypassLan { get; init; }
    public required bool ProxyAuthEnabled { get; init; }
    public bool? MinimizeToTray { get; init; }
}

internal sealed record SettingsProfile
{
    public required string Format { get; init; }
    public required int Version { get; init; }
    public required string Theme { get; init; }
    public required bool KillSwitch { get; init; }
    public required bool Autostart { get; init; }
    public required bool Autoreconnect { get; init; }
    public required string GeoRoutingRules { get; init; }
    public DesktopOptions? Desktop { get; init; }

    private static readonly JsonSerializerOptions Options = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
        WriteIndented = true
    };

    public static bool ValidTheme(string? value) => value is "light" or "dark" or "system";

    public SettingsProfile Validated()
    {
        if (Format != "anarise-settings" || Version != 1 || !ValidTheme(Theme) ||
            GeoRoutingRules == null || GeoRoutingRules.Length > 16384) throw new InvalidDataException();
        if (Desktop is { } d && (d.Mode is not ("tun" or "systemProxy" or "proxyOnly") ||
            d.SocksPort is < 1 or > 65535 || d.HttpPort is < 1 or > 65535 || d.HttpPort == d.SocksPort))
            throw new InvalidDataException();
        var rules = GeoRouting.Parse(GeoRoutingRules);
        return this with { GeoRoutingRules = string.Join("\n", rules.Select(r => $"{r.Matcher}={r.OutboundTag}")) };
    }

    public string Encode() => JsonSerializer.Serialize(Validated(), Options);
    public static SettingsProfile Decode(string json) =>
        (JsonSerializer.Deserialize<SettingsProfile>(json, Options) ?? throw new InvalidDataException()).Validated();

    public static SettingsProfile Read(string path)
    {
        using var input = File.OpenRead(path);
        if (input.Length > 262144) throw new InvalidDataException();
        using var reader = new StreamReader(input);
        return Decode(reader.ReadToEnd());
    }
}

internal sealed class SettingsTransfer(Action<object> post)
{
    private SettingsProfile? pending;

    public void Run(string command, Func<bool, string?> chooseFile, Func<SettingsProfile> snapshot,
        Action<SettingsProfile> apply, bool busy)
    {
        void Notify(string message) => post(new { action = "showToast", message });
        try
        {
            switch (command)
            {
                case "exportSettings":
                    var json = snapshot().Encode();
                    if (chooseFile(true) is { Length: > 0 } output)
                    {
                        File.WriteAllText(output, json);
                        Notify("Настройки экспортированы");
                    }
                    break;
                case "importSettings":
                    pending = null;
                    if (busy) { Notify("Перед импортом отключите VPN"); return; }
                    if (chooseFile(false) is { Length: > 0 } input)
                    {
                        pending = SettingsProfile.Read(input);
                        post(new { action = "settingsPreview", profile = JsonNodeForPreview(pending) });
                    }
                    break;
                case "cancelSettings":
                    pending = null;
                    break;
                case "applySettings":
                    var profile = pending;
                    pending = null;
                    if (profile == null) return;
                    if (busy) { Notify("Перед импортом отключите VPN"); return; }
                    apply(profile);
                    Notify("Настройки применены");
                    break;
            }
        }
        catch (Exception)
        {
            pending = null;
            Notify(command == "importSettings" ? "Не удалось прочитать профиль. Проверьте формат и версию файла." :
                "Не удалось сохранить настройки");
        }
    }

    private static JsonElement JsonNodeForPreview(SettingsProfile profile) =>
        JsonSerializer.Deserialize<JsonElement>(profile.Encode());
}
