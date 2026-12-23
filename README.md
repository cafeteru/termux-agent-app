# termux-agent-app

Native Android client for running CLI AI agents inside Termux from a touch-friendly
**Chat** interface. The app supports **Google Antigravity CLI (`agy`)**,
**GitHub Copilot CLI (`copilot`)** and **Claude Code (`claude`)**.

The APK connects to Termux through its standard OpenSSH server. It does not patch
any CLI, install a Termux daemon, or require a bridge outside the Android app.

The agent integration follows a hexagonal boundary: Android UI, services, and SSH
transport consume the `AgentAdapter` port. `AgyAdapter`, `CopilotAdapter` and
`ClaudeAdapter` are strategies that own agent-specific launch, session discovery, transcript parsing,
screen detection, prompt delivery, and permission resolution. The orchestration
layer does not branch on agent IDs.

## Features

- Persistent SSH PTY connection to `127.0.0.1:8022` through an Android
  `ForegroundService`.
- Password and generated SSH public-key authentication.
- Agent selector for `agy`, `copilot` and `claude`.
- Workspace browser that launches the selected agent in a project directory.
- Native Chat view with Markdown, tool-call details, and permission cards.
- Compact navigation drawer with segmented agent selection, workspace/session
  history, route to SSH configuration, and a pinned configuration action.
- Modern GitHub/Termux dark theme with persistent light/dark selection.
- SSH configuration with segmented password/public-key authentication, bounded
  public-key content, contextual connection status, and action footer.
- Session management grouped by workspace, including new sessions and
  resuming saved `agy`, `copilot` or `claude` conversations.
- One agent open at a time: the app asks before closing it to start another.
- Chat restoration from each CLI's local transcript or session store.
- High-priority notifications for permission requests and completed turns.
- Direct **Allow** / **Deny** notification actions.
- `AgyAdapter` support for permission menus with multiple options in the in-app
  Chat view.

## Requirements

Termux must provide:

1. At least one supported agent:
   - [GitHub Copilot CLI on Termux](https://github.com/cafeteru/copilot-termux)
   - [Google Antigravity CLI on Termux](https://github.com/wallentx/antigravity-cli-termux)
   - [Claude Code](https://code.claude.com/docs). Anthropic ships no Android
     build, so it needs a community setup that leaves a `claude` command in the
     Termux shell. Installs inside `proot-distro` are not supported, because the
     app reads `~/.claude` from the Termux home. The empty Claude chat shows the
     install commands under "¿No tienes Claude Code?".
2. OpenSSH:

   ```bash
   pkg install -y openssh
   passwd
   sshd
   ```

`sshd` listens on port `8022` by default. Leave Termux running while the Android
app connects.

Python 3 is optional but recommended in Termux. When available, session
discovery and chat restoration read the agents' SQLite databases read-only and
fall back to their JSONL state files when needed. Claude Code chat restoration
requires Python 3.

## First Connection

1. Install the app and open **Configuration**.
2. Choose password or SSH-key authentication.
3. Use the default user `termux`, host `127.0.0.1`, and port `8022` unless your
   OpenSSH setup differs.
4. For key authentication, copy the generated setup command from the app and
   run it in Termux.
5. Save and connect.
6. Select a workspace, choose `agy`, `copilot` or `claude`, then launch the agent.

The app stores its SSH configuration in private Android preferences. App backup
is disabled; reinstalling the app creates a new generated SSH key.

## Architecture

```mermaid
flowchart LR
    subgraph Termux ["Termux on the same Android device"]
        SSH["OpenSSH (127.0.0.1:8022)"] --> AGY["agy CLI"]
        SSH --> COP["copilot CLI"]
        SSH --> CLA["claude CLI"]
        SSH --> STATE["Agent session files and read-only SQLite databases"]
    end

    subgraph APK ["Android APK"]
        SERVICE["ForegroundService + JSch SSH client"]
        PTY["Interactive xterm-256color PTY"]
        BUFFER["In-memory 2D terminal buffer"]
        ADAPTERS["AgyAdapter / CopilotAdapter / ClaudeAdapter"]
        SESSIONS["Session browser and transcript parsers"]
        UI["Jetpack Compose Chat"]
        NOTIFY["Android notifications"]

        SERVICE <--> PTY
        PTY --> BUFFER
        BUFFER --> ADAPTERS
        SERVICE --> SESSIONS
        ADAPTERS --> UI
        ADAPTERS --> NOTIFY
    end

    SERVICE <-->|"SSH shell + exec channels"| SSH
    SESSIONS --> STATE
```

### Adapter Flow

Raw PTY output is rendered into an in-memory 2D terminal buffer. Each
`AgentAdapter` inspects the rendered screen and emits one of these states:

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> WORKING: prompt sent
    WORKING --> WAITING_PERMISSION: confirmation detected
    WAITING_PERMISSION --> WORKING: allow or deny sent
    WORKING --> COMPLETED: prompt detected after idle
    COMPLETED --> IDLE: notification sent
```

The core adapter API lives in the APK:

```kotlin
interface AgentAdapter {
    val id: String
    val name: String
    val currentState: AgentState

    fun launchCommand(workspacePath: String = ""): String
    fun launchConversationCommand(
        workspacePath: String = "",
        conversationId: String? = null
    ): String
    fun onScreenUpdated(screenLines: List<String>, idleMs: Long): AdapterEvent?
    fun sendPrompt(ptyOutput: OutputStream, text: String)
    fun resolvePermission(
        ptyOutput: OutputStream,
        allow: Boolean,
        optionIndex: Int? = null
    )
    fun markCompleted()
    fun reset()
}
```

Adapter-specific launch and resume behavior:

| Adapter | New session | Resume session | Chat source |
|---|---|---|---|
| `AgyAdapter` | `agy` | `agy --conversation <id>` | `~/.gemini/antigravity-cli/.../transcript.jsonl` |
| `CopilotAdapter` | `copilot` | `copilot --resume=<id>` | `~/.copilot/session-state/.../events.jsonl` or `~/.copilot/session-store.db` |
| `ClaudeAdapter` | `claude` | `claude --resume <id>` | `~/.claude/projects/<project>/<id>.jsonl` |

Session listing, transcript reads, and workspace browsing use short-lived SSH
`exec` channels. The interactive agent itself uses one persistent headless PTY
shell. Switching agent or conversation replaces that shell channel over the same
SSH connection: an agent TUI cannot be quit reliably by typing into it (a single
Ctrl+C is not enough).

The SSH configuration and navigation drawer are split into focused Compose
components, with `MainActivity` limited to edge-to-edge setup and the
application root.

## Project Layout

```text
app/src/main/java/com/termux/agent/
├── domain/model/             Framework-free agent models and events
├── application/
│   ├── config/               App-wide constants
│   └── port/                 AgentAdapter port
├── infrastructure/
│   ├── agent/                Agy/Copilot/Claude strategies and transcript parsers
│   ├── ssh/                  SSH PTY, sessions, and workspace discovery
│   ├── terminal/             Headless 2D VT100 screen buffer
│   └── android/              Foreground service and notifications
└── presentation/
    ├── ui/navigation/        AppDestination and Compose NavHost routes
    ├── ui/theme/             GitHub/Termux dark and light color schemes
    ├── ui/screens/main/     Main shell, drawer, tabs, and SSH screen state
    ├── ChatScreen.kt         Chat UI and quick prompts
    ├── SshConfigScreen.kt    SSH authentication and connection actions
    ├── DrawerOptionCard.kt   Reusable compact drawer card
    └── AgentIcons.kt         Shared agent icons
```

Dependency direction is `presentation -> application/infrastructure -> domain`.
Agent-specific branches stay in infrastructure strategies; SSH orchestration,
Android lifecycle, and UI consume the shared `AgentAdapter` port.

## Build

Requirements:

- JDK 25 (CI, Termux `openjdk-25`, or the JDK bundled with Android Studio)
- Android SDK platform 35
- Gradle 9.6.0 (included via `./gradlew` / `.\gradlew.bat`) with Android Gradle Plugin 9.5.2

Create `local.properties` with the local Android SDK path:

```properties
sdk.dir=/path/to/Android/Sdk
```

Then run the fast unit suite:

```bash
./gradlew testDebugUnitTest assembleDebug --no-daemon
```

Run the slower SSH/Compose E2E suite separately:

```bash
./gradlew testDebugE2E --no-daemon
```

Use `./gradlew testDebugAll assembleDebug --no-daemon` for full local verification.

The APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

On Termux, the project uses the locally installed Android SDK, local `gradle`, and ARM64 `aapt2`.
The host-specific paths belong in git-ignored `local.properties` and user-level
`~/.gradle/gradle.properties`.

See [docs/termux-development.md](docs/termux-development.md) for the maintainer's
Termux toolchain and on-device APK workflow, and
[docs/windows-development.md](docs/windows-development.md) for building on Windows and
verifying with `adb`.

## Tests

The test suite covers:

- Headless 2D PTY screen buffering and screen updates.
- Adapter permission and completion detection.
- `agy`, `copilot` and `claude` transcript parsing.
- Session discovery and workspace grouping.
- SSH integration with a local test server.
- Jetpack Compose UI and notification behavior with Robolectric.
- End-to-end connection and Chat workflows.
- Navigation drawer, SSH configuration, and segmented agent selection.

Run the fast unit tests with:

```bash
./gradlew testDebugUnitTest --no-daemon
```

Run every test with the JaCoCo report and the 80% line coverage gate (Compose
UI and Android service glue are excluded from the measurement):

```bash
./gradlew verifyCoverage --no-daemon
```

Run slower SSH/Compose/Robolectric E2E tests separately:

```bash
./gradlew testDebugE2E --no-daemon
```

Run both suites for full local verification:

```bash
./gradlew testDebugAll --no-daemon
```

Tests run on any supported development host. Termux-specific shell contract tests
use `HostTestSupport` to verify the required `sh`, `python3`, `HOME`, and symlink
capabilities, then skip with an explicit reason when that runtime is unavailable.
Core JVM parsing and application tests still run on every host.

GitHub Actions runs the unit and UI test suite on pull requests and pushes to
`main`. Successful pushes to `main` also build and upload `app-debug.apk`.

## Scope

This project treats every CLI as external interactive processes. Their binaries,
installation directories, configuration, and lifecycle are not modified by the
app.

The Android service owns the SSH client and adapter integration. Termux only
needs OpenSSH and the supported CLIs; no custom daemon or package-specific agent
hook is installed.
