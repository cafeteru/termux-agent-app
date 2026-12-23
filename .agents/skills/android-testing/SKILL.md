---
name: android-testing
description: Use when writing or fixing tests in this app. Test-first workflow, coroutine test dispatchers, Compose test selectors and test-clock traps.
---

# Android testing

Adapted from `rcosteira79/android-skills` (MIT, see [../THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)). `AGENTS.md` wins on any conflict; Termux commands are in `docs/termux-development.md`.

## Project setup

- JUnit 5 for JVM tests. Robolectric Compose tests run on JUnit 4 through the vintage engine.
- Compose BOM `2024.10.01`: use `androidx.compose.ui.test.junit4.createComposeRule`. The `junit4.v2` APIs are not available.
- `testDebugUnitTest` excludes `*E2ETest`, `*IntegrationTest` and `*ForegroundServiceTest`; run those with `testDebugE2E`, or everything with `testDebugAll`.

## Test first

- For a bug, write a test that fails because of the bug, then fix it.
- For new logic, watch the test fail before making it pass.

## Smallest test shape

| Proving | Shape |
|---|---|
| Parsing, terminal buffer, configuration | Plain JUnit 5 test |
| Rendered text, conditional content, callbacks | Compose test that passes state and callbacks to the composable |
| SSH and PTY behavior | Integration test against the in-process fake SSH server |

Keep unit tests platform-neutral. Skip with a clear reason when a required Termux capability is missing.

## Fake SSH server

- `FakeExecCommand` must answer every exec command the app sends. An unknown one waits for stdin, and `runExecCommand` does not time out while a command is silent, so E2E tests hang instead of failing.
- When an adapter adds or changes a remote command, update the fake in the same change.
- A run that stops making progress: take a thread dump (`jps -l`, then `jstack <pid>` on `GradleWorkerMain`) before rerunning.

## Windows host

- Set `JAVA_HOME` to the JDK 25 bundled with Android Studio (`jbr`).
- Shell contract tests usually skip here, so a green run says nothing about a changed remote script. Run that script with `sh` against a temporary `HOME` and report it.

## Selectors

Prefer, in order: text, content description, role or state matchers, and `testTag` only when text is duplicated or unstable.

## Coroutines

A `Dispatchers.Main` test dispatcher and a bare `runTest` use **separate schedulers**, so `advanceUntilIdle()` flushes only one. Pass the same dispatcher to both: `runTest(mainDispatcher)`. Inject dispatchers rather than depending on real ones.

## Compose clock

- For conditions backed by Compose state use `mainClock.advanceTimeUntil`; use `waitUntil` only for non-Compose conditions. Do not mix them in one test.
- Inside `waitUntil`, return a Boolean (`isDisplayed()`); a throwing `assert*` fails on the first poll.
- `mainClock.advanceTimeBy(ms)` rounds up to a 16 ms frame; pass `ignoreFrameDuration = true` when the exact time matters.
- For animations, set `mainClock.autoAdvance = false` **before** `setContent`, then call `advanceTimeByFrame()` and `advanceTimeBy(...)`.

## On device

Green tests and a build are not enough for app changes: when developing on Windows, verify them on the phone with the `android-device-testing` skill.
