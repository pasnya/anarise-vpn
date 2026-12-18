using System.IO;
using System.Net;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Anarise;

internal sealed class ConnectionQuality(string directory)
{
    internal event Action<string, Sample>? Changed;

    internal record Sample(long Success = 0, long Failure = 0, int Penalty = 0)
    {
        public Sample Add(bool ok) => new(Success + (ok ? 1 : 0), Failure + (ok ? 0 : 1),
            (Penalty * 3 + (ok ? 0 : 1000)) / 4);
    }

    private string FileFor(string link) => Path.Combine(directory, "quality",
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(link))) + ".json");

    internal Sample Read(string link)
    {
        try { return JsonSerializer.Deserialize<Sample>(File.ReadAllText(FileFor(link))) ?? new(); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException) { return new(); }
    }

    internal void Forget(string link)
    {
        try { File.Delete(FileFor(link)); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
    }

    internal void Record(string link, bool ok)
    {
        lock (this)
        {
            try
            {
                var path = FileFor(link);
                Directory.CreateDirectory(Path.GetDirectoryName(path)!);
                var sample = Read(link).Add(ok);
                File.WriteAllText(path + ".tmp", JsonSerializer.Serialize(sample));
                File.Move(path + ".tmp", path, true);
                Changed?.Invoke(link, sample);
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException) { }
        }
    }

    internal static async Task<bool> CheckAsync(int port, string? username, string password,
        CancellationToken token)
    {
        var proxy = new WebProxy($"socks5://127.0.0.1:{port}");
        if (username != null) proxy.Credentials = new NetworkCredential(username, password);
        using var client = new HttpClient(new HttpClientHandler
        {
            Proxy = proxy, UseProxy = true, AllowAutoRedirect = false, UseCookies = false
        }) { Timeout = TimeSpan.FromSeconds(5), MaxResponseContentBufferSize = 128 };
        foreach (var target in ServerProbe.Targets)
        {
            token.ThrowIfCancellationRequested();
            try
            {
                using var response = await client.GetAsync(target.Url, token);
                if (ServerProbe.IsExpectedResponse(target, (int)response.StatusCode,
                    await response.Content.ReadAsStringAsync(token))) return true;
            }
            catch (HttpRequestException) { }
            catch (OperationCanceledException) when (!token.IsCancellationRequested) { }
        }
        return false;
    }
}
