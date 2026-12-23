---
name: android-ux
description: Use when designing or reviewing screens in this app. Material 3 and accessibility compliance audit with a scored checklist.
---

# Android UX audit

Adapted from `rcosteira79/android-skills` (MIT, see [../THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)). `AGENTS.md` wins on any conflict.

When developing on Windows, check the affected screens on a device with the `android-device-testing` skill, not only from the source.

Score each category **Pass / Partial / Fail** and fix Partial or Fail findings. When asked only to review, report without editing.

## Checklist

1. **Color:** screens and components use `MaterialTheme.colorScheme`; literal colors belong only in `presentation/ui/theme/`. Pair each color with its `on*` role. The app uses its own light and dark schemes, so dynamic color is not required.
2. **Typography:** text uses `MaterialTheme.typography`; no inline `fontSize` or `fontWeight`.
3. **Shape:** corners come from `MaterialTheme.shapes`, not ad hoc `RoundedCornerShape`.
4. **Elevation:** separate layers with surface container roles rather than drop shadows. Adjacent layers must stay distinguishable in both themes.
5. **Components:** `androidx.compose.material3` only. `androidx.compose.material.icons` is not a Material 2 violation.
6. **Layout:** 8dp spacing grid; verify narrow screens and the IME; constrain body content width on wide screens.
7. **Navigation:** drawer options are labeled and the current selection is visible.
8. **Motion:** animations are interruptible and never block input.
9. **Accessibility:** meaningful icons and images have a `contentDescription`; contrast is at least 4.5:1 for body text and 3:1 for large text and UI components; touch targets are at least 48dp; composite rows use `semantics(mergeDescendants = true)` (then their icons use `contentDescription = null`); section titles use `semantics { heading() }`; traversal order is logical.
10. **Theming:** one `TermuxTheme`, no nested or per-component overrides; check light and dark.

## Triage searches

Search `app/src/main/java`, then judge each hit:

- `Color\(0x` or `Color\.(White|Black|Red|Gray)` outside `ui/theme/`
- `RoundedCornerShape\(` outside `ui/theme/`
- `fontSize\s*=|fontWeight\s*=`
- `import androidx\.compose\.material\.` (ignore `material.icons`)

## Report

| # | Category | Score | Notes (file and line) |
|---|----------|-------|-----------------------|

Then list the action items, most severe first.
