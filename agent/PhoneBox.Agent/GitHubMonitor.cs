using System.Diagnostics;
using System.Text;
using System.Text.Json;

namespace PhoneBox.Agent;

public sealed record GhPr(string Repo, int Number, string Title, string? Author, bool Draft, string? Review, string? Ci, long Updated);

/// <summary>An unread GitHub notification: what it is about (PullRequest, Issue, Release, ...), why it came and when.</summary>
public sealed record GhNote(string Repo, string Title, string Type, string? Reason, int Number, long Updated);

public sealed record GhSnapshot(string? User, int Notifications, IReadOnlyList<GhPr> ReviewRequests, IReadOnlyList<GhPr> MyPrs,
    long? UpdatedAt, string? Error)
{
    /// <summary>
    /// The newest unread notifications themselves (the bell shows how many there are). Empty unless a GitHub widget on an
    /// enabled page has "List the unread notifications" on (off by default): the titles can come from private repositories.
    /// </summary>
    public IReadOnlyList<GhNote> NotificationItems { get; init; } = [];
}

/// <summary>Collects a pull request and notification summary through the GitHub CLI (gh) every 3 minutes.</summary>
public sealed class GitHubMonitor(ILogger<GitHubMonitor> log, ConfigStore? config = null) : BackgroundService
{
    private const string Query = """
        query {
          viewer {
            login
            pullRequests(states: OPEN, first: 8, orderBy: {field: UPDATED_AT, direction: DESC}) {
              nodes {
                number title isDraft reviewDecision updatedAt
                repository { nameWithOwner }
                commits(last: 1) { nodes { commit { statusCheckRollup { state } } } }
              }
            }
          }
          search(query: "is:pr is:open archived:false review-requested:@me", type: ISSUE, first: 8) {
            nodes {
              ... on PullRequest { number title isDraft updatedAt author { login } repository { nameWithOwner } }
            }
          }
        }
        """;

    private volatile GhSnapshot? _snap;
    /// <summary>The last summary; without the notification titles while no widget asks for them.</summary>
    public GhSnapshot? Snapshot() => _snap is { NotificationItems.Count: > 0 } s && !NotesWanted ? s with { NotificationItems = [] } : _snap;

    /// <summary>Whether a GitHub widget on an enabled page lists the unread notifications (its "notifications" option).</summary>
    internal bool NotesWanted => NotesWantedBy(config?.Get());

    internal static bool NotesWantedBy(AgentConfig? c) =>
        c?.Widgets(enabledPagesOnly: true).Any(w => w.Type == "github" && w.Bool("notifications") == true) == true;

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        await Task.Delay(3000, ct);
        while (!ct.IsCancellationRequested)
        {
            try { _snap = await Fetch(NotesWanted, ct); }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { return; }
            catch (Exception ex)
            {
                log.LogDebug("github: {Msg}", ex.Message);
                _snap = (_snap ?? new GhSnapshot(null, 0, [], [], null, null)) with { Error = ex.Message };
            }
            await Wake.Delay(TimeSpan.FromMinutes(3), ct);
        }
    }

    private static async Task<GhSnapshot> Fetch(bool withNotes, CancellationToken ct)
    {
        using var doc = JsonDocument.Parse(await Gh(["api", "graphql", "-f", "query=" + Query], ct));
        var data = doc.RootElement.GetProperty("data");
        var viewer = data.GetProperty("viewer");

        var mine = viewer.GetProperty("pullRequests").GetProperty("nodes").EnumerateArray().Select(n =>
        {
            string? ci = null;
            var commits = n.GetProperty("commits").GetProperty("nodes");
            if (commits.GetArrayLength() > 0 && commits[0].GetProperty("commit").GetProperty("statusCheckRollup") is { ValueKind: JsonValueKind.Object } r)
                ci = r.GetProperty("state").GetString();
            return Pr(n, null, ci, Str(n, "reviewDecision"));
        }).ToList();

        var reviews = data.GetProperty("search").GetProperty("nodes").EnumerateArray()
            .Where(n => n.TryGetProperty("number", out _))
            .Select(n => Pr(n, n.TryGetProperty("author", out var a) && a.ValueKind == JsonValueKind.Object ? Str(a, "login") : null, null, null))
            .ToList();

        var notifications = 0;
        IReadOnlyList<GhNote> notes = [];
        try
        {
            using var nd = JsonDocument.Parse(await Gh(["api", "notifications?per_page=50"], ct));
            notifications = nd.RootElement.GetArrayLength();
            if (withNotes) notes = ParseNotifications(nd.RootElement, 12); // only the count otherwise
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { throw; }
        catch { }

        return new GhSnapshot(Str(viewer, "login"), notifications, reviews, mine, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), null)
            { NotificationItems = notes };
    }

    /// <summary>The REST notifications list (newest first) as widget rows; the number comes from the subject's API url.</summary>
    internal static List<GhNote> ParseNotifications(JsonElement list, int max)
    {
        var notes = new List<GhNote>();
        if (list.ValueKind != JsonValueKind.Array) return notes;
        foreach (var n in list.EnumerateArray())
        {
            if (notes.Count >= max) break;
            if (!n.TryGetProperty("subject", out var s) || s.ValueKind != JsonValueKind.Object) continue;
            var repo = n.TryGetProperty("repository", out var r) && r.ValueKind == JsonValueKind.Object ? Str(r, "full_name") ?? "" : "";
            var url = Str(s, "url") ?? "";
            var tail = url[(url.LastIndexOf('/') + 1)..];
            var number = (Str(s, "type") is "PullRequest" or "Issue") && int.TryParse(tail, out var num) ? num : 0;
            notes.Add(new GhNote(repo, Str(s, "title") ?? "", Str(s, "type") ?? "", Str(n, "reason"), number,
                DateTimeOffset.TryParse(Str(n, "updated_at"), out var u) ? u.ToUnixTimeMilliseconds() : 0));
        }
        return notes;
    }

    private static GhPr Pr(JsonElement n, string? author, string? ci, string? review) => new(
        n.GetProperty("repository").GetProperty("nameWithOwner").GetString() ?? "",
        n.GetProperty("number").GetInt32(),
        Str(n, "title") ?? "",
        author,
        n.TryGetProperty("isDraft", out var d) && d.ValueKind == JsonValueKind.True,
        review, ci,
        DateTimeOffset.TryParse(Str(n, "updatedAt"), out var u) ? u.ToUnixTimeMilliseconds() : 0);

    internal const string GhMissingMessage = "GitHub CLI (gh) is not installed on this PC — install cli.github.com and run 'gh auth login'";

    internal static string? FindGh(
        Func<string, string?>? findOnPath = null,
        Func<string, bool>? fileExists = null,
        bool? isWindows = null,
        string? programFiles = null,
        string? programFilesX86 = null,
        string? localAppData = null,
        string? userProfile = null)
    {
        if ((findOnPath ?? ToolProcess.Find)("gh") is { } onPath) return onPath;
        if (!(isWindows ?? OperatingSystem.IsWindows())) return null;
        var exists = fileExists ?? File.Exists;
        var pf = programFiles ?? Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
        var pfx86 = programFilesX86 ?? Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86);
        var local = localAppData ?? Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var home = userProfile ?? Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        string[] candidates =
        [
            string.IsNullOrEmpty(pf) ? "" : Path.Combine(pf, "GitHub CLI", "gh.exe"),
            string.IsNullOrEmpty(pfx86) ? "" : Path.Combine(pfx86, "GitHub CLI", "gh.exe"),
            string.IsNullOrEmpty(local) ? "" : Path.Combine(local, "Programs", "GitHub CLI", "gh.exe"),
            string.IsNullOrEmpty(local) ? "" : Path.Combine(local, "Microsoft", "WinGet", "Links", "gh.exe"),
            string.IsNullOrEmpty(home) ? "" : Path.Combine(home, "scoop", "shims", "gh.exe"),
        ];
        return candidates.FirstOrDefault(c => c.Length > 0 && exists(c));
    }

    internal static Task<string> Gh(string[] args, CancellationToken ct)
    {
        var exe = FindGh() ?? throw new InvalidOperationException(GhMissingMessage);
        var psi = new ProcessStartInfo(exe);
        foreach (var a in args) psi.ArgumentList.Add(a);
        return RunGh(psi, ct);
    }

    // gh writes UTF-8 whatever the console's code page. Left unset, the Windows agent decodes it with a legacy code page,
    // so "relatório" in a pull request title showed as "relatÃ³rio" (#1203). Only gh is pinned here: other tools run
    // through ToolProcess, such as netstat, can write the system code page.
    private static readonly UTF8Encoding GhEncoding = new(encoderShouldEmitUTF8Identifier: false);

    internal static async Task<string> RunGh(ProcessStartInfo psi, CancellationToken ct)
    {
        psi.StandardOutputEncoding ??= GhEncoding;
        psi.StandardErrorEncoding ??= GhEncoding;
        ToolProcess.Result result;
        try
        {
            result = await ToolProcess.RunAsync(psi, TimeSpan.FromSeconds(20), ct);
        }
        catch (System.ComponentModel.Win32Exception ex) when (ex.NativeErrorCode == 2)
        {
            throw new InvalidOperationException(GhMissingMessage, ex);
        }
        catch (FileNotFoundException ex)
        {
            throw new InvalidOperationException(GhMissingMessage, ex);
        }
        if (result.ExitCode != 0) throw new InvalidOperationException("gh: " + result.Error.Trim().Split('\n')[0]);
        return result.Output;
    }

    private static string? Str(JsonElement e, string p) => e.TryGetProperty(p, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;
}
