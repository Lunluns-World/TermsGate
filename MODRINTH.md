# TermsGate

A **Velocity 4.3.1+** proxy plugin that loads versioned Terms of Service directly from **GitHub Releases**, records immutable player acceptance evidence in **MariaDB**, and enforces consent through either a **Limbo gate** (with native `velocity-limbo-handler` 2.0 integration) or a **No-Limbo in-game reminder mode**.

---

## Key Features

- **GitHub Release–Driven Versioning**
  - Reads terms metadata strictly from your repository's latest GitHub Release tag (never mutable `main`/`dev` branches) with local `terms-cache.json` fallback.
  - Parses per-document changelogs from Release notes (`<!-- <document> -->`) safely as plain text (immune to MiniMessage injection).
  - Supports custom `https://` GitHub web/API/raw base URLs, path templates, optional Personal Access Tokens, strict redirect allowlists, and quiet background polling logs.
- **Limbo Isolation or No-Limbo Mode**
  - **Limbo Mode (default)**: Intercepts unaccepted players on login and server switches, routes them to a lightweight limbo server (such as **PicoLimbo**), and automatically transfers them to their intended backend once accepted. Integrates seamlessly with **velocity-limbo-handler 2.0+** (`hold` / `retarget` / `release`).
  - **No-Limbo Mode**: Set `limbo_enabled: false` (or leave `limbo_server` blank) to run without a limbo server—players join normally and receive configurable prompts and periodic reminders in-game.
- **Flexible Consent Options**
  - Clickable `[Accept]` / `[Got it]` buttons using `suggest_command` with per-prompt verification tokens (prevents accidental clicks on outdated prompts and never forces `run_command`).
  - Optional **Chat-to-Accept** (`chat_accept`) to accept all displayed terms directly in chat:
    - `fixed` — match a configured phrase
    - `any` — accept on any non-blank message
    - `random` — generate a per-player random code via `SecureRandom`
    - `list` — pick a random phrase from your configured list
- **High-Visibility Proxy-Native Notifications**
  - Sent directly from Velocity (works on PicoLimbo and standard backends without backend plugins): **Title / Subtitle**, **BossBar** (with live limbo timeout countdown), **ActionBar** (refreshed every 2s in limbo), and **Sound** (`1.19.3+`).
- **Multi-Language & Automatic Config Migration**
  - Built-in `en_US`, `zh_TW`, and `zh_CN` translations, plus custom `messages/<lang>.yml` support.
  - Automatically backs up and migrates older `config.yml` and message files on upgrade while preserving custom settings and POSIX file permissions.
- **Privacy-First Audit Trail**
  - Stores only player UUID, username at acceptance time, document ID, version, timestamp, and method (`limbo` / `in_game` / `acknowledged`)—**no IP addresses or extra personal data**.
  - Append-only records (`INSERT IGNORE`) preserving the earliest acceptance per `(uuid, document, version)`, with optional MariaDB TLS (`ssl_mode: verify-full`).

---

## Requirements

- **Velocity**: `4.3.1` or newer (`online-mode = true` recommended for production)
- **Java**: `25` or newer
- **Database**: MariaDB `10.6+` / `11+`
- **Optional**:
  - A limbo server (e.g. [PicoLimbo](https://modrinth.com/plugin/picolimbo))
  - [velocity-limbo-handler](https://modrinth.com/plugin/velocity-limbo-handler) `2.0.0+` (automatically hooked if installed)

---

## Quick Start

1. Drop `TermsGate-<version>.jar` into your Velocity `plugins/` folder and start the proxy.
2. Edit `plugins/termsgate/config.yml`:
   - Set `language: "en_US"` (or `zh_TW` / `zh_CN`) and `timezone`.
   - Point `github_repo` to your Terms GitHub repository (see the [Terms Repository Specification](https://github.com/Lunluns-World/TermsGate/blob/main/README.md)).
   - Configure your `database` credentials (set `ssl_mode: "verify-full"` for remote databases).
   - Optionally enable `chat_accept`, customize `notifications`, or disable limbo via `limbo_enabled: false`.
3. Run `/terms reload` to apply changes without restarting Velocity.

---

## Commands & Permissions

| Command | Permission | Description |
|---|---|---|
| `/terms` (and configured aliases like `/rules`) | None | Show current published versions and `[View Terms]` links |
| `/terms accept [document] [token]` | None | Accept a displayed term (or all displayed terms when omitted) |
| `/terms acknowledge <document> [token]` | None | Dismiss a non-mandatory update notice |
| `/terms decline` | None | Kick from limbo, or show an in-game reminder |
| `/terms status <player\|uuid>` | `termsgate.admin` | View a player's acceptance history and current status |
| `/terms reload` | `termsgate.admin` | Reload config, messages, database pool, and fetch GitHub Releases |

---

## Documentation & Source

Full configuration reference, directory layout, and Terms repository JSON/Release format are available on GitHub:
- **Source & Docs**: [Lunluns-World/TermsGate](https://github.com/Lunluns-World/TermsGate)
- **License**: MIT
