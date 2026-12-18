namespace Anarise;

// One selection per explicit Auto click. Never append links from external scans.
internal sealed class SmartConnection(ConnectionQuality? quality = null)
{
    private sealed class Selection
    {
        public readonly Queue<string> Reserves = new();
        public readonly Queue<string> Pending = new();
        public readonly CancellationTokenSource Cancellation = new();
    }

    private Selection? session;
    public bool Active => session != null;
    public bool HasBackup => session is { } current &&
        (current.Pending.Count > 0 || current.Reserves.Count > 0);

    private CancellationTokenSource? monitor;
    public void Forget(string link) => quality?.Forget(link);
    public void StopMonitor() => Interlocked.Exchange(ref monitor, null)?.Cancel();

    public void Cancel()
    {
        StopMonitor();
        Interlocked.Exchange(ref session, null)?.Cancellation.Cancel();
    }

    internal async Task MonitorAsync(string link, Func<CancellationToken, Task<bool>> check,
        Func<bool> canSwitch, Action<string> log, Action switchServer, int intervalMs = 30000)
    {
        StopMonitor();
        using var source = new CancellationTokenSource();
        monitor = source;
        var token = source.Token;
        int failures = 0;
        try
        {
            while (Active && !token.IsCancellationRequested)
            {
                await Task.Delay(intervalMs, token);
                bool ok = await check(token);
                if (token.IsCancellationRequested) return;
                quality?.Record(link, ok);
                if (ok)
                {
                    if (failures > 0) log("Трафик восстановлен.");
                    failures = 0;
                    continue;
                }
                if (++failures < 3) continue;
                if (!HasBackup || !canSwitch())
                {
                    if (failures == 3) log("Трафик не подтверждён. Смена сервера недоступна.");
                    continue;
                }
                log("Три проверки трафика не прошли. Выбираем резервный сервер.");
                switchServer();
                return;
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { }
        catch (Exception e) { log("Ошибка мониторинга: " + e.GetType().Name); }
        finally { Interlocked.CompareExchange(ref monitor, null, source); }
    }

    public async Task RunAsync(IEnumerable<string> history, Func<string, Task<ServerProbeResult>> probe,
        Func<string, Task<bool>> connect, Action<object> post, bool resume = false)
    {
        if (!resume)
        {
            Cancel();
            session = new();
        }
        var current = session;
        if (current == null) return;
        var token = current.Cancellation.Token;
        var reserves = current.Reserves;
        var pending = current.Pending;
        var links = history.Where(s => !string.IsNullOrWhiteSpace(s)).Distinct().ToArray();
        post(new { action = "updateState", state = "CONNECTING" });
        try
        {
            var penalties = await Task.Run(() =>
                links.ToDictionary(link => link, link => quality?.Read(link).Penalty ?? 0));
            if (token.IsCancellationRequested) return;
            if (!resume)
                foreach (var item in links.OrderBy(link => penalties[link]).Take(9)) pending.Enqueue(item);

            while (!token.IsCancellationRequested)
            {
                if (reserves.Count == 0)
                {
                    if (pending.Count == 0) break;
                    var batch = new List<string>();
                    while (batch.Count < 3 && pending.TryDequeue(out var item))
                        if (links.Contains(item)) batch.Add(item);
                    post(new { action = "updateState", state = "CONNECTING", progress = "Авто · проверяем трафик через сохранённые серверы" });
                    var results = await Task.WhenAll(batch.Select(async link =>
                    {
                        var result = await probe(link);
                        return (link, result);
                    }));
                    if (token.IsCancellationRequested) return;
                    foreach (var (link, result) in results)
                    {
                        if (result.IsUsable || result.Status is ProbeStatus.Timeout or ProbeStatus.NetworkError or ProbeStatus.UnexpectedResponse)
                            quality?.Record(link, result.IsUsable);
                        post(new { action = "updatePing", link, latency = result.Latency, verificationStatus = result.Label });
                    }

                    foreach (var candidate in results.Where(x => x.result.IsUsable)
                        .OrderBy(x => x.result.Status != ProbeStatus.Verified).ThenBy(x => x.result.Latency + penalties[x.link]))
                        reserves.Enqueue(candidate.link);
                    continue;
                }
                var next = reserves.Dequeue();
                if (links.Contains(next) && await connect(next)) return;
            }
        }
        catch (Exception)
        {
            if (token.IsCancellationRequested) return;
            Cancel();
            post(new { action = "updateState", state = "ERROR" });
            post(new { action = "showToast", message = "Ошибка проверки серверов" });
            return;
        }
        if (token.IsCancellationRequested) return;
        Cancel();
        post(new { action = "updateState", state = "ERROR" });
        post(new { action = "showToast", message = links.Length == 0
            ? "Добавьте серверы в историю для автовыбора" : "Не удалось подключиться через проверенные серверы" });
    }
}
