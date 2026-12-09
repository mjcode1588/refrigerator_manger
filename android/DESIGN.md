---
version: v2
name: Minimal Modern White
description: Design system for the Refrigerator Manager (우리집 냉장고) Android Jetpack Compose app. Mirrors android/app/src/main/java/com/fridge/manager/ui/theme/Theme.kt (Phase 13 redesign, Phase 31 contrast update).
colors:
  primary: "#1B64DA"
  primary-pressed: "#174FB0"
  primary-soft: "#E8F3FF"
  primary-highlight: "#C9E2FF"
  accent-surface: "#F5F9FF"
  accent-border: "#D6E6FF"
  ink-charcoal: "#191F28"
  background: "#F2F4F6"
  surface: "#FFFFFF"
  surface-muted: "#F2F4F6"
  surface-subtle: "#F9FAFB"
  border-subtle: "#E5E8EB"
  neutral-track: "#D1D6DB"
  text-primary: "#191F28"
  text-secondary: "#4E5968"
  text-muted: "#5F6B78"
  expired-bg: "#FFEEEE"
  expired-text: "#C9252F"
  today-bg: "#FFF3E0"
  today-text: "#C2410C"
  expiring-bg: "#FFF8E1"
  expiring-text: "#B45309"
  safe-bg: "#E8FAF0"
  safe-text: "#047857"
  none-bg: "#F2F4F6"
  none-text: "#5F6B78"
typography:
  sans:
    fontFamily: system sans-serif (Pretendard / Noto Sans KR fallback)
  headline-medium:
    fontSize: 24px
    lineHeight: 32px
    fontWeight: 700
  title-large:
    fontSize: 21px
    lineHeight: 28px
    fontWeight: 700
  title-medium:
    fontSize: 16px
    lineHeight: 23px
    fontWeight: 700
  title-small:
    fontSize: 14px
    lineHeight: 20px
    fontWeight: 600
  body-medium:
    fontSize: 14px
    lineHeight: 21px
    fontWeight: 400
  body-small:
    fontSize: 12px
    lineHeight: 18px
    fontWeight: 400
  label-large:
    fontSize: 15px
    lineHeight: 20px
    fontWeight: 600
  label-medium:
    fontSize: 12px
    lineHeight: 16px
    fontWeight: 500
  label-small:
    fontSize: 11px
    lineHeight: 15px
    fontWeight: 500
rounded:
  card: 20px
  control: 14px
  pill: 9999px
  sheet-top: 28px
spacing:
  screen-margin: 20px
  card-padding: 16px
  section-gap: 12px
---

## Overview

우리집 냉장고 (Refrigerator Manager) is a family-shared Android application for managing hierarchical storage locations, food inventory quantities, and expiry D-Day alerts. Its interface follows a Minimal Modern White style (Toss / Karrot inspired): white cards floating on a soft neutral canvas, charcoal ink typography, a restrained modern blue accent, and semantic expiry status badges. All text colors meet WCAG AA (4.5:1) against their backgrounds.

## Colors

- Use `{colors.primary}` for primary call-to-action buttons, active filter chips, floating action buttons, and owner badges; restrict strong accent fills to one focal action per view.
- Pair `{colors.background}` as the screen canvas with `{colors.surface}` cards and `{colors.surface-muted}` for recessed controls such as input fields, quantity steppers, and segmented tracks. `surface-muted` equals the canvas color, so recessed controls must sit on a `{colors.surface}` area (cards, sheets, form pages), never directly on the canvas.
- Reserve semantic expiry tokens (`expired-*`, `today-*`, `expiring-*`, `safe-*`, `none-*`) exclusively for D-Day badges, summary status counters, and remaining-quantity urgency indicators so urgency states remain immediately distinguishable.

## Typography

- Preserve the Material 3 type scale across all screens; never override a typography slot with an empty `TextStyle` that drops `fontSize` or `lineHeight`.
- Apply tabular figures (`fontFeatureSettings = "tnum"`) to all numeric readouts, including D-Day counters, inventory counts, quantity steppers, and notification timestamps.
- Truncate dense single-line titles, location breadcrumbs, and item memos with ellipsis to prevent vertical card jitter.

## Layout

- Maintain consistent horizontal screen margins using `{spacing.screen-margin}` across top bars, cards, and bottom sheets.
- Optimize for one-handed thumb-zone operation: the bottom navigation has five tabs (`냉장고`, `장보기`, `등록` in the center, `오늘 메뉴`, `전체`); item registration lives on the `등록` tab page with a sticky bottom CTA.
- Tab screens use an inline left-aligned `titleLarge` title with trailing actions instead of a TopAppBar.
- Abbreviate storage location breadcrumbs deeper than four levels (`... > 냉동실 > 하단 서랍`) so paths stay readable on a single line.

## Shapes

- Apply `{rounded.card}` uniformly to all content cards and bottom-sheet interior panels.
- Apply `{rounded.control}` to buttons, text inputs, and inline steppers.
- Apply `{rounded.pill}` to filter chips, status pills, segmented tabs, and floating action buttons.

## Components

- **Food Item Cards**: Present the item thumbnail or category icon, item name, a single semantic D-Day badge, location breadcrumb, remaining-quantity progress bar, and compact inline quantity controls without competing visual accents.
- **Empty States**: Always include one clear next action (such as resetting active filters or opening the `등록` tab) alongside the empty-state message.
- **Destructive Actions**: Gate irreversible or high-impact actions—such as deleting a storage location, discarding an item, or logging out—behind a confirmation `AlertDialog`.

## Do's and Don'ts

- **Do** reuse named tokens from `FreshKitchenColors` and `MaterialTheme.typography` across all screens.
- **Do** show validation or submission errors adjacent to the triggering action.
- **Don't** use background gradients or glow effects on cards or onboarding surfaces.
- **Don't** introduce hardcoded hex color literals in screen composables when a semantic token exists.
- **Don't** use emoji or text symbols such as `✓` for state; use `Icons.Outlined.*` vector icons.
- **Don't** hardcode `fontSize` in new composables; pick a `MaterialTheme.typography` slot.
- **Don't** stack multiple redundant warning badges on the same item card.
