# OmniSight

## Build
- GitHub: push this folder to a repo, open Actions, download the `omnisight-apk` artifact.
- Android Studio: open the folder, use Gradle 8.11.1 and JDK 17, Run.

## Sign in
GitHub > Settings > Developer settings > Personal access tokens (classic).
Scopes: `repo`, `notifications`, `read:user`. No OAuth app or secret needed.

## Limits
- Polling about every 15 minutes. Events API data can itself lag, and only covers recent activity.
- Uses ETags (`If-None-Match`) so unchanged endpoints return `304 Not Modified` without consuming rate limit.
- Dependabot, Secret Scanning, and Code Scanning alerts are skipped silently on repos where those features are disabled or inaccessible.

## Not built yet
OAuth login, multiple accounts, personal login / security log & token changes (not exposed by GitHub API),
rule builder, keyword/actor filters, quiet hours, cooldowns, export, charts,
organization screens, discovery, repo groups and favourites, bulk config, repo details.
