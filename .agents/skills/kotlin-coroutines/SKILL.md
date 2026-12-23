---
name: kotlin-coroutines
description: Use when writing or reviewing coroutine code in this app. Scope ownership, main-safety, cancellation and exception handling.
---

# Kotlin coroutines

Adapted from `rcosteira79/android-skills` (MIT, see [../THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)). `AGENTS.md` wins on any conflict.

## Scope ownership

- Non-UI classes expose `suspend` functions and the caller owns the scope. A class that stores a `CoroutineScope` must own its lifetime explicitly: once cancelled, later `launch` calls do nothing, silently.
- The `ForegroundService` owns SSH and PTY work that must outlive the screen.
- The function doing blocking work owns the `withContext(dispatcher)`; inject the dispatcher.
- Every write to the SSH connection (keystrokes such as Ctrl+C, PTY resize) runs off the UI thread. Android throws `NetworkOnMainThreadException` on the device and Robolectric tests do not catch it.
## Cancellation

- Call `ensureActive()` in long loops.
- Blocking calls do not stop on cancellation; wrap interruptible ones in `runInterruptible`.
- Use `NonCancellable` only for cleanup inside `finally`.

## Exceptions

- Catch specific types. A broad `catch (e: Exception)` around suspending calls swallows `CancellationException`; if it is unavoidable, rethrow that first.
- Do not use `runCatching` around suspending calls, for the same reason. It is fine for pure parsing.
- `try`/`catch` around `launch { }` catches nothing; put it inside the coroutine.
