using System.IO;
using System.Net.Http;
using System.Text.Json;

namespace Anarise;

internal sealed class Subscriptions(string directory, Func<List<string>> history,
    Action<List<string>> apply, Action<object> post, Func<string, Task<string>>? download = null)
{
    internal sealed record Feed(string Id, string Url, long Updated, bool Enabled, string[] Links, bool Failed = false);
    private sealed record State(List<Feed> Feeds, HashSet<string> Owned);
    private readonly string path = Path.Combine(directory, "subscriptions.dat");
    private readonly CancellationTokenSource lifetime = new();
    private readonly SemaphoreSlim gate = new(1);
    private int started;
    private State state = new([], []);
    private bool loaded;
    private static long Now => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    public async Task StartAsync()
    {
        if (Interlocked.Exchange(ref started, 1) != 0) return;
        using var timer = new PeriodicTimer(TimeSpan.FromMinutes(15));
        try
        {
            do { await RunAsync("due"); }
            while (await timer.WaitForNextTickAsync(lifetime.Token));
        }
        catch (OperationCanceledException) { }
    }

    public void Stop() => lifetime.Cancel();

    private void Publish() => post(new { action = "subscriptions", feeds = state.Feeds.Select(f => new
    {
        id = f.Id, host = new Uri(f.Url).Host, enabled = f.Enabled, updated = f.Updated,
        count = f.Links.Length, failed = f.Failed
    }).ToArray() });

    private void Save(State next)
    {
        SecureStorage.Write(path, JsonSerializer.Serialize(next));
        state = next;
    }

    internal static List<string> Parse(string content)
    {
        var links = ExternalSources.ParseSubscription(content);
        if (links.Count == 0)
        {
            var yaml = content.Trim();
            try { yaml = System.Text.Encoding.UTF8.GetString(Convert.FromBase64String(yaml)); }
            catch (FormatException) { }
            if (System.Text.RegularExpressions.Regex.IsMatch(yaml, "type:\\s*['\"]?mieru")) links.Add(yaml);
        }
        var valid = links.Distinct().Where(link =>
        {
            try { LinkParser.Parse(link, 20808, 20809); return true; }
            catch { return false; }
        }).ToList();
        if (valid.Count == 0) throw new InvalidDataException();
        return valid;
    }

    private async Task Refresh(Feed feed, bool manual)
    {
        try
        {
            using var client = new HttpClient { Timeout = TimeSpan.FromSeconds(15) };
            var content = download != null ? await download(feed.Url) :
                await DesktopCoreServices.GetBoundedTextAsync(client, feed.Url, lifetime.Token);
            var links = await Task.Run(() => Parse(content));
            lifetime.Token.ThrowIfCancellationRequested();
            var feeds = state.Feeds.Where(f => f.Id != feed.Id).ToList();
            feeds.Add(feed with { Links = links.ToArray(), Updated = Now, Failed = false });
            var all = feeds.SelectMany(f => f.Links).ToHashSet();
            var owned = state.Owned.ToHashSet();
            var current = history();
            var next = current.Where(link => !owned.Contains(link) || all.Contains(link)).ToList();
            owned.IntersectWith(all);
            var added = links.Except(next).ToArray();
            owned.UnionWith(added);
            next.AddRange(added);
            var previous = state;
            Save(new(feeds, owned));
            try { if (!current.SequenceEqual(next)) apply(next); }
            catch { Save(previous); throw; }
            if (manual) post(new { action = "showToast", message = $"Подписка обновлена. Серверов: {links.Count}, добавлено: {added.Length}" });
        }
        catch (Exception)
        {
            if (lifetime.IsCancellationRequested) return;
            if (state.Feeds.Contains(feed))
                Save(state with { Feeds = state.Feeds.Select(f => f.Id == feed.Id ? f with { Failed = true } : f).ToList() });
            if (manual) post(new { action = "showToast", message = "Не удалось обновить подписку. Проверьте адрес и формат." });
        }
    }

    public async Task RunAsync(string command, string? value = null, bool enabled = true)
    {
        await gate.WaitAsync();
        try
        {
            if (!loaded && File.Exists(path))
            {
                if (!SecureStorage.TryRead(path, out var json)) throw new IOException();
                state = JsonSerializer.Deserialize<State>(json) ?? throw new InvalidDataException();
            }
            loaded = true;
            if (command == "due")
            {
                Publish();
                foreach (var feed in state.Feeds.Where(f => f.Enabled && Now - f.Updated >= 21600000).ToArray())
                    if (!lifetime.IsCancellationRequested) await Refresh(feed, false);
            }
            else if (command == "importSubscription")
            {
                if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || uri.Scheme is not ("https" or "http"))
                {
                    post(new { action = "showToast", message = "Введите HTTP или HTTPS адрес подписки" });
                    return;
                }
                var feed = state.Feeds.Find(f => f.Url == value) ?? new Feed(Guid.NewGuid().ToString("N"), value!, 0, enabled, []);
                await Refresh(feed with { Enabled = enabled }, true);
            }
            else if (state.Feeds.Find(f => f.Id == value) is { } selected)
            {
                if (command == "refreshSubscription") await Refresh(selected, true);
                if (command == "toggleSubscription")
                    Save(state with { Feeds = state.Feeds.Select(f => f == selected ? f with { Enabled = !f.Enabled } : f).ToList() });
                if (command == "forgetSubscription")
                {
                    var remaining = state.Feeds.Where(f => f != selected).ToList();
                    Save(new(remaining, state.Owned.Intersect(remaining.SelectMany(f => f.Links)).ToHashSet()));
                }
            }
        }
        catch { post(new { action = "showToast", message = "Не удалось открыть или сохранить подписки" }); }
        finally
        {
            gate.Release();
            if (loaded && !lifetime.IsCancellationRequested) Publish();
        }
    }
}
