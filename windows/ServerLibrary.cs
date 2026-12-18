using System.IO;
using System.Text.Json;

namespace Anarise;

internal sealed class ServerLibrary
{
    private readonly string path;
    private readonly Action<object> post;
    private readonly HashSet<string> favorites = new();
    public ConnectionQuality Quality { get; }

    public ServerLibrary(string directory, Action<object> post)
    {
        path = Path.Combine(directory, "favorites.dat");
        this.post = post;
        Quality = new(directory);
        Quality.Changed += (link, sample) => post(new { action = "quality", link, sample });
    }

    private readonly Dictionary<string, (DateTimeOffset last, DateTimeOffset previous)> failures = new();
    private (bool duplicates, string[] links)? preview;
    private bool loaded;

    public void Checked(string link, ProbeStatus status)
    {
        lock (failures)
        {
            if (status is ProbeStatus.Timeout or ProbeStatus.NetworkError)
                failures[link] = (DateTimeOffset.UtcNow, failures.GetValueOrDefault(link).last);
            else failures.Remove(link);
        }
    }

    internal string[] Candidates(IEnumerable<string> history, string selected, bool duplicates)
    {
        // Fragments are display labels. Keep credentials, protocol, path and query intact.
        static string Key(string link) => link.Split('#', 2)[0];
        var seen = favorites.Append(selected).Intersect(history).Select(Key).ToHashSet();
        var cutoff = DateTimeOffset.UtcNow.AddMinutes(-15);
        lock (failures)
            return history.Where(link => link != selected && !favorites.Contains(link) &&
                (duplicates ? !seen.Add(Key(link)) : failures.GetValueOrDefault(link).previous > cutoff)).ToArray();
    }

    public void Cleanup(string command, List<string> history, string selected, Action<List<string>> save,
        Action<string> forget, bool busy)
    {
        var pending = preview;
        preview = null;
        if (command == "cancelCleanup") return;
        if (busy || !loaded)
        {
            post(new { action = "showToast", message = "Отключите VPN и дождитесь завершения проверок" });
            return;
        }
        var duplicates = command == "findDuplicates" || command == "confirmCleanup" && pending?.duplicates == true;
        var links = Candidates(history, selected, duplicates);
        if (command != "confirmCleanup")
        {
            preview = (duplicates, links);
            post(new { action = "cleanupPreview", duplicates, links });
            return;
        }
        if (pending == null || links.Length == 0 || !links.SequenceEqual(pending.Value.links))
        {
            post(new { action = "showToast", message = "Список изменился. Повторите проверку." });
            return;
        }
        var next = history.ToList();
        foreach (var link in links) next.Remove(link);
        try { save(next); }
        catch (Exception)
        {
            post(new { action = "showToast", message = "Не удалось сохранить список. Проверьте свободное место." });
            return;
        }
        foreach (var link in links.Except(next))
        {
            forget(link);
            lock (failures) failures.Remove(link);
        }
        Sync(next);
        post(new { action = "showToast", message = "Список обновлён" });
    }

    public void Sync(IEnumerable<string> history, string? link = null, bool remove = false)
    {
        try
        {
            if (File.Exists(path))
            {
                if (!SecureStorage.TryRead(path, out var json)) throw new IOException();
                var saved = JsonSerializer.Deserialize<string[]>(json) ?? [];
                favorites.Clear();
                favorites.UnionWith(saved);
            }
            if (!string.IsNullOrWhiteSpace(link))
            {
                var next = new HashSet<string>(favorites);
                if (!next.Remove(link) && !remove) next.Add(link);
                if (!next.SetEquals(favorites)) SecureStorage.Write(path, JsonSerializer.Serialize(next));
                favorites.Clear();
                favorites.UnionWith(next);
            }
            loaded = true;
            var samples = history.Concat(favorites).Distinct().ToDictionary(key => key, Quality.Read);
            post(new { action = "library", favorites = favorites.ToArray(), samples });
        }
        catch (Exception)
        {
            loaded = false;
            post(new { action = "showToast", message = "Не удалось открыть или сохранить избранное" });
        }
    }
}
