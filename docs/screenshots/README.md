# Screen inventory

Screenshots of the Android app, captured on a Pixel 6 (1080x2400 px, 420 dpi, so
divide pixels by 2.625 for dp).

## Screens

| File | State | What shows |
|---|---|---|
| `01-main-idle.png` | Ready | App bar, status surface, empty-transcript hint, fixed action. |
| `02-main-listening.png` | Listening | Warm status dot, action reads `Tap to send`, microphone indicator on. |
| `03-main-result.png` | Done | Transcript card with Copy, one delivery line, action still at the bottom. |
| `04-settings-top.png` | Settings | Model and Output groups. |
| `05-settings-bottom.png` | Settings | Input, Advanced, Text groups. |
| `06-replacements.png` | Replacements | One card per rule, stacked fields, 48 dp controls. |

## Layout rules these screens follow

- 16 dp side margins. Rows inside a group use 16 dp padding and a 56 dp minimum
  height, so each row is a 48 dp target even with short text.
- One container per settings group. Rows are not a mix of cards and bare lines.
- Values sit under their label. Rows that open a menu carry a chevron, not the
  word `change`.
- The primary action is the scaffold's bottom bar: a long transcript scrolls
  under it instead of pushing it off the screen.
- Timing is diagnostic output, so it is off by default and lives behind
  Settings > Advanced.

## Measured geometry, main screen

| Element | Pixels | dp |
|---|---|---|
| App bar title | 43,175 to 498,249 | 19..94 |
| Pad icon target | 818,150 to 944,276 | 48x48 |
| Settings icon target | 944,150 to 1070,276 | 48x48 |
| Status primary word | 89,296 to 211,359 (h 63) | 24 |
| Status secondary word | 89,370 | x 34 |
| Empty-state hint | 42,454 | 16 from edge |
| Action button | 42,2116 to 1038,2305 (996x189) | 379x72 |

## Not captured

A pad-connected capture needs the board powered and advertising `dctkb-app`.
On the last run the board was not advertising at all, so the status surface shows
`Pad not connected` in these shots.
