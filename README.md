# OmniSight (phase 1)

## Build
- GitHub: each push to main builds `OmniSight.apk` and attaches it to a new release.
- Android Studio: open the folder, use Gradle 8.11.1 and JDK 17, Run.

## Sign in
GitHub > Settings > Developer settings > Personal access tokens (classic).
Scopes: `repo`, `notifications`, `read:user`. No OAuth app or secret needed.

## Limits
- Polling about every 15 minutes. Events API data can itself lag, and only covers recent activity.
- About 3 requests per repo per sync, so roughly 400 repos max within 5,000 requests/hour.
- Dependabot and Actions fail (and are counted in the sync status) on repos without access.

## Not built yet
OAuth login, multiple accounts, webhook backend (discussions, deployments), secret and code scanning,
reactions, rule builder, keyword/actor filters, quiet hours, cooldowns, export, charts,
organization screens, discovery, repo groups and favourites, bulk config, repo details.
