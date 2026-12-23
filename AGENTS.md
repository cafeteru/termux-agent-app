# Agent Guidelines

## Read First

- Read [README.md](README.md) for the current architecture, project layout, build commands, and test coverage.
- Follow [docs/termux-development.md](docs/termux-development.md) for Termux-specific builds and on-device testing.
- Follow [docs/windows-development.md](docs/windows-development.md) when developing on Windows.
- Inspect the code before editing. The repository must remain the source of truth when this document differs from implementation.

## Kotlin Source Structure

- Each Kotlin class-like top-level type must have its own file:
  `class`, `data class`, `enum class`, `sealed class`, `sealed interface`, `interface`, or `object`.
- Files containing only top-level functions or Compose composables may contain multiple
  functions. Do not use such files to hide additional class-like type declarations.
- A `companion object` used for constants or factory methods is allowed inside its owning
  class; do not add separate private classes or data types inside a class body.
- Nested type declarations are not allowed. Extract nested classes, data classes, enums,
  sealed variants, and private helper classes into their own files.
- The file name must match the top-level type name exactly, for example
  `ConnectionConnected.kt` for `data class ConnectionConnected`.
- The package declaration must match the source directory relative to
  `app/src/main/java` or `app/src/test/java`. For example,
  `app/src/main/java/com/termux/agent/ssh/` requires
  `package com.termux.agent.ssh`.
- Keep variants of a sealed hierarchy as independent top-level types. Do not place
  variants inside the sealed type or in a third-party implementation file.
- Do not hide Kotlin, Android, Gradle, or Compose warnings with broad suppressions.
  Remove or replace deprecated APIs and unnecessary code instead.
- Add or update focused tests when extracting or renaming types so imports, sealed
  `when` branches, and public or internal references remain verified.

## Architecture Guardrails

1. Treat `agy`, `copilot` and `claude` as external black-box processes. Never patch their binaries, wrap their executables, or inject required configuration, hooks, or plugins into their installations.
2. Keep integration adapters inside the Android APK. Do not install a custom daemon or bridge in Termux.
3. Use Termux's standard OpenSSH server on `127.0.0.1:8022`.
4. Keep SSH and PTY lifecycle ownership in the Android `ForegroundService`.
5. Preserve actionable permission and turn-completion notifications, including direct **Allow** and **Deny** actions.

## Adapter Contract

All agent adapters must implement the shared `AgentAdapter` port and normalize agent-specific launch, session discovery, transcript parsing, screen detection, prompt submission, permission resolution, and lifecycle behavior.

Keep package dependencies directed inward:

- `domain` contains framework-free models and must not import other app layers.
- `application` owns ports, configuration, and orchestration contracts.
- `infrastructure` implements ports for agents, SSH, terminal, and Android.
- `presentation` renders UI and coordinates calls into application/infrastructure facades.
- Agent-specific `agy`/`copilot`/`claude` branches belong inside concrete infrastructure strategies, not in UI or SSH orchestration.
- Keep presentation responsibilities separated: `MainActivity` initializes the app shell, `ui/navigation/` owns routes, `ui/theme/` owns palettes, and `ui/screens/` owns top-level screens.
- Reusable Compose components belong in presentation components (`AgentIcons`, `DrawerOptionCard`, `SshConfigScreen`, and related files), not in `MainActivity` or `StatusScreen`.

When adding or changing an adapter:

- Besides the strategy and `AdapterRegistry`, check `CurrentCommandLines`, `AgentSessionBrowser`, `AgentIcons` and the test fake `FakeExecCommand`.
- **Allow** never widens access ("don't ask again", auto mode), and never assume Enter means yes: a dialog can preselect the refusal.
- Base screen detection on screens captured from the real CLI, and put them in the tests. Capture them without approving its prompts.

For the current contract and agent-specific behavior, use:

- [README.md](README.md#adapter-flow)
- `app/src/main/java/com/termux/agent/application/port/`
- `app/src/main/java/com/termux/agent/infrastructure/agent/`

## Engineering Workflow

1. Keep changes small, direct, and free of speculative abstractions (YAGNI).
2. Develop features, fixes, and documentation on descriptive branches and merge them into `main` through pull requests.
3. Create a pull request only when the user explicitly requests one, using the `gh` CLI directly or through the `github-pr-creator` skill. Use the skill's four-section template:
   - **What**
   - **Why**
   - **How It Was Tested**
   - **Follow-Up & Rollout**
4. Push the branch before running `.agents/skills/github-pr-creator/scripts/create_pr.py`.
5. Check conflicts with the target branch, and assign the pull request to `cafeteru`.
6. Never create a pull request or merge automatically after implementing a change.
7. Never merge a pull request without explicit user approval.
8. After approval, always squash-merge and delete the remote branch and local branch:
   ```bash
   gh pr merge <pr-number> --squash --delete-branch
   git fetch origin --prune
   git switch main
   git pull --ff-only origin main
   git branch -d <branch>  # if Git requires force after squash, verify merge then use -D
   git status --short --branch
   ```
   Treat “mergea”, “fusiona”, “integra esto”, “merge this PR”, “land it”, or similar
   wording as explicit approval to execute this complete flow. Before switching
   branches, verify the worktree owner and preserve unrelated uncommitted work.

The repository hooks in `.agents/hooks.json` enforce the pull-request and merge guardrails.

Shared skills live in `.agents/skills/`. Each has a short pointer in `.claude/skills/` so Claude Code can discover it; add or edit instructions only in `.agents/skills/`, and add the pointer when creating a skill.

## Verification

- Preserve existing behavior unless the task explicitly changes it.
- Before finishing Kotlin changes, verify every source file has one top-level type
  declaration, every file name matches that type, and every package matches its path.
- Run `./gradlew testDebugAll assembleDebug --no-daemon --warning-mode all --rerun-tasks`
  for Kotlin changes. This command must finish with `BUILD SUCCESSFUL` and no Kotlin
  deprecation or warning output.
- Run the narrowest relevant tests before expanding to the full suite.
- Build with JDK 25. `./gradlew verifyCoverage` enforces 80% line coverage outside `presentation` and `infrastructure/android`.
- Keep unit tests platform-neutral. Tests for Termux shell commands must detect the required runtime capability and skip with a clear reason when unavailable; do not assert host-specific `sh`, Python, path, or symlink behavior.
- For Android features or fixes, follow the Termux build and on-device verification steps in [docs/termux-development.md](docs/termux-development.md).
- When developing on Windows, always verify app changes on a device with `adb`, not only with tests and a build: follow the `android-device-testing` skill and check the affected screen (with the keyboard open for input changes). If no device is connected, say so in the report.
- For Compose changes, update focused UI tests for moved controls and verify narrow-screen, IME, dark-theme, and drawer states.
- Keep `versionName = "0.0.1"` and `versionCode = 1` until the initial functional MVP is ready.

## Specialized Agent Team

The repository exposes isolated Copilot agent profiles under `.github/agents/`:

- `platform-orchestrator`: architecture, routing, and concise synthesis.
- `android-codebase-specialist`: Kotlin, Compose, SSH/PTTY, adapters, transcripts, and notifications.
- `android-ui-ux-specialist`: mobile hierarchy, touch ergonomics, accessibility, and UX regression coverage.
- `android-build-release-specialist`: Gradle tests, ARM64 builds, APK delivery, and build failure triage.

Use the orchestrator for multi-area work. Route UI/a11y work explicitly to `android-ui-ux-specialist`; route adapter, SSH, or session behavior to `android-codebase-specialist`; route full validation and APK delivery to `android-build-release-specialist`.
