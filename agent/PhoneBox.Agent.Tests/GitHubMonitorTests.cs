using System.Diagnostics;
using PhoneBox.Agent;
using Xunit;

public sealed class GitHubMonitorTests
{
    [Fact]
    public void FindGhPrefersPathAndFallsBackToStandardWindowsLocations()
    {
        var pathHit = GitHubMonitor.FindGh(
            findOnPath: _ => @"C:\tools\gh.exe",
            fileExists: _ => true,
            isWindows: true);
        Assert.Equal(@"C:\tools\gh.exe", pathHit);

        var winget = Path.Combine(@"C:\Users\u\AppData\Local", "Microsoft", "WinGet", "Links", "gh.exe");
        var fallbackHit = GitHubMonitor.FindGh(
            findOnPath: _ => null,
            fileExists: p => string.Equals(p, winget, StringComparison.OrdinalIgnoreCase),
            isWindows: true,
            programFiles: @"C:\Program Files",
            programFilesX86: @"C:\Program Files (x86)",
            localAppData: @"C:\Users\u\AppData\Local",
            userProfile: @"C:\Users\u");
        Assert.Equal(winget, fallbackHit);

        Assert.Null(GitHubMonitor.FindGh(
            findOnPath: _ => null,
            fileExists: _ => true,
            isWindows: false));
    }

    [Fact]
    public async Task RunGhWrapsMissingExecutableWithClearMessage()
    {
        var missingExe = Path.Combine(Path.GetTempPath(), "phonebox-nonexistent-gh-" + Guid.NewGuid().ToString("N") + ".exe");
        var psi = new ProcessStartInfo(missingExe);
        var ex = await Assert.ThrowsAsync<InvalidOperationException>(() => GitHubMonitor.RunGh(psi, CancellationToken.None));
        Assert.Equal(GitHubMonitor.GhMissingMessage, ex.Message);
        Assert.DoesNotContain("Temp", ex.Message, StringComparison.OrdinalIgnoreCase);
    }
}
