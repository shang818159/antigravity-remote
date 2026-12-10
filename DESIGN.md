# Antigravity Remote — Design System (`DESIGN.md`)

> Surface mode: **Operate** (mobile remote control for desktop AI coding workflows).
> Precision, scannability, native Android touch ergonomics, and calm restraint outrank decoration.

## 1. Color Tokens

### Surfaces & Borders
| Token | Hex | Role |
|---|---|---|
| `AgyCanvas` | `#F3F6FB` | Primary screen background & bottom fade scrim solid base |
| `AgyTopWash` | `#E3ECFC` | Subtle top-edge cool wash (`0% -> 28%` vertical fade to `AgyCanvas`) |
| `AgyCardBg` | `#FFFFFF` | Flat primary card & floating chrome surface (always opaque on floating bars) |
| `AgyInnerCardBg` | `#F6F8FC` | Nested tonal block inside white cards (no inner border; relies on tonal contrast) |
| `AgyPillBg` | `#EEF2F8` | Neutral interactive chip / control surface |
| `AgyBorder` | `#E6ECF5` | 1dp hairline border on cards and dividers |
| `AgyBorderStrong` | `#D5DFEE` | 1dp hairline border on floating chrome (nav capsule, composer, back-to-bottom pill) |

### Brand & Semantic Accents
| Token | Hex | Role |
|---|---|---|
| `AgyPrimary` | `#4C7BF4` | Primary cobalt CTA, active tab, links, progress bars |
| `AgyPrimaryDark` | `#2F5CE0` | Accessible cobalt text on `AgyPrimarySoft` (`>= 4.5:1`) |
| `AgyPrimarySoft` | `#EBF2FF` | Selected tab / active pill container |
| `AgyEmerald` | `#1CA65C` | Online / healthy indicator dot & icon |
| `AgyEmeraldText` | `#127A42` | Accessible emerald label text on `AgyEmeraldBg` (`>= 4.5:1`) |
| `AgyEmeraldBg` | `#E7F7EE` | Healthy / connected status pill background |
| `AgyAmber` | `#D97706` | Pending approval / tight quota icon & dot |
| `AgyAmberText` | `#A15207` | Accessible amber label text on `AgyAmberBg` (`>= 4.5:1`) |
| `AgyAmberBg` | `#FEF3C7` | Warning / approval banner & pill background |
| `AgyRose` | `#DC2626` | Error / destructive action / stop button |
| `AgyRoseText` | `#B91C1C` | Accessible error text on `AgyRoseBg` (`>= 4.5:1`) |
| `AgyRoseBg` | `#FEE2E2` | Error banner container |

### Typography Ink (WCAG AA `>= 4.5:1` on White & `#F3F6FB`)
| Token | Hex | Contrast on `#FFFFFF` / `#F3F6FB` | Role |
|---|---|---|---|
| `AgyTextPrimary` | `#111827` | `17.7:1` / `16.2:1` | Headings, values, body copy |
| `AgyTextSecondary` | `#525D70` | `6.6:1` / `6.0:1` | Metadata, subtitles, secondary controls |
| `AgyTextTertiary` | `#647084` | `4.9:1` / `4.5:1` | Timestamps, legend ticks, placeholders |

## 2. Elevation, Geometry & Concentric Radii

- **Declare elevation once (no ghost cards):** Static cards on `#F3F6FB` use pure white `#FFFFFF` + `1dp` `#E6ECF5` hairline border with **`0dp` shadow**. Reserve soft offset shadows strictly for truly floating chrome (floating bottom pill nav, floating quick-launch composer, FAB, floating `回到底部` pill).
- **Concentric corners (`inner = outer - padding`):**
  - Standard outer card: `20.dp`. With `10.dp` padding -> `10.dp` inner cards (e.g., Quota Pool tiles, icon containers).
  - Chat assistant card: `18.dp`. Inner code blocks & tables: `12.dp`.
  - Small controls & navigation capsules: full `CircleShape` pills.
- **Zero bleed-through behind floating chrome:**
  - Floating bottom navigation and floating quick-launch composer MUST use opaque `#FFFFFF` surfaces above a smooth vertical canvas scrim (`Color.Transparent` -> `AgyCanvas` `#F3F6FB` solid).
  - Scrollable lists MUST carry sufficient bottom `contentPadding` (`248.dp` on Dashboard with composer, `176.dp` on Sessions with FAB, `136.dp` on Settings) so the final item scrolls completely clear above floating chrome.

## 3. Typography (4 Tiers, `>= 12sp` Floor)

| Tier | Size / Weight | Line Height | Usage |
|---|---|---|---|
| Display / Metric | `22–26.sp` Bold | `28–32.sp` | Screen titles (`会话` / `设置`), KPI primary figures |
| Section Title | `15–16.sp` SemiBold | `21–22.sp` | Card titles, TopAppBar titles, list item titles |
| Body | `14–15.sp` Regular/Medium | `20–23.sp` | Chat Markdown prose (scaled by `ReaderFontScale`), inputs, descriptions |
| Caption / Label | `12–13.sp` Medium/SemiBold | `16–18.sp` | Status pills, metadata lines, filter chips, timestamps, monospace code |

- **Hard floor:** Never render readable UI text below `12.sp`.
- **Monospace discipline:** Use `FontFamily.Monospace` strictly for code, diffs, hashes/fingerprints, and tool payloads—never as decorative styling.

## 4. Native Android Ergonomics & Accessibility

- **Touch targets:** Every tappable control (chips, pills, icon actions, nav tabs, copy buttons) must provide at least a `48.dp` touch target (via Material 3 `Surface(onClick = ...)` / `IconButton` / `minHeight = 48.dp`), even when its visual pill is compact.
- **Insets:** Respect `statusBarsPadding()` at top and `WindowInsets.navigationBars.union(WindowInsets.ime)` on bottom bars/composers.
- **Floating chat controls:** Anchor `↓ 回到底部` to `Alignment.BottomEnd` (`end = 16.dp, bottom = 14.dp`) so it never occludes centered prose or code blocks.
- **Icons:** Material Rounded / Outlined vector icons only; zero emojis or hand-drawn decorative SVGs in UI chrome.

## 5. Copy & De-Slop Rules

- **Crisp Chinese copy:** Action verbs on buttons (`检查更新`, `立即更新`, `新建会话`, `复制`); direct content in titles; say each fact once.
- **Deletion test:** Remove filler subtitles that restate the heading (e.g., redundant KPI explanations, duplicate version rows in Settings, `"完成"` badge on already-completed collapsed thought blocks).
- **No badge soup:** Maximum one status pill per session card; express source (`桌面端 · 双向` / `CLI`) and timestamp cleanly on the metadata line instead of stacking 3–4 pills.
- **Flat grouping:** Group related settings inside one card separated by `1dp` `#E6ECF5` hairline dividers instead of scattering single-row cards.

## 6. Chat Screen (Claude + Cursor Hybrid)

- **Editorial `#FFFFFF` reading canvas:** Assistant replies render directly on `#FFFFFF` (`18.dp` horizontal padding) with zero outer card chrome and zero repeated sender header bars; post-reply actions sit quietly below completed prose (`复制` ghost control).
- **Restrained user bubbles:** Right-aligned `#EEF2F8` (`AgyPillBg`) + `1dp` `#E6ECF5` border bubbles with `#111827` primary ink, reserving brand cobalt for active controls, links, and status dots.
- **Cursor-style grouped execution timeline:** Consecutive `thought` and `tool_call` steps collapse by default into a single `12.dp` `#F6F8FC` execution capsule with concise summaries and extracted basename/command hints; expanding reveals a `1.5dp` `#D5DFEE` vertical guide rail and compact step rows.
- **Unified composer & docked approval:** Input sits inside a unified `22.dp` `#F6F8FC` frame (`WindowInsets.navigationBars.union(WindowInsets.ime)`) with bottom mode/model metadata and a `36.dp` circle action button (`48.dp` touch target); pending V1 tool approvals dock as a `16.dp` white card directly above the composer.
