# Design guidelines check

The editor's **Issues** panel shows design-guideline findings for the design on screen against the
Android design guides for its platform: Wear OS for the `wear-m3` and `remote-m3` catalogs, AI
glasses for `glimmer`, and phones and tablets (adaptive layout) for `m3`. A model reads the design
and answers one yes/no question per rule. Each rule it judges broken is listed with the guidance it
comes from and a link to that guide. Findings are advice: they never block an export.

## Running it with your own agent (MCP)

The editor does not store a model API key in the browser. Instead, your own agent (Claude, ChatGPT,
Codex, Cursor, or any MCP client) checks the design with its own model:

1. Open a design and choose **Issues** on the inspector rail.
2. Under **Design guidelines**, press **Copy agent prompt** and paste it into your agent.
3. The agent calls `ui_builder_guidelines_prompt` to fetch the rules, the exported Compose source
   (`export.compose`), and the rendered pictures, judges each asked rule, and records the result
   with `ui_builder_record_guidelines`.
4. The findings appear in **Issues** and, when **Show findings on the canvas** is on, as clickable
   badges over the design.

## Running it on the server (shared key)

compose-preview-server's `ui_builder_check_design` MCP tool takes `checks: ["guidelines"]`, and
authorized accounts on the hosted editor also see a **Check guidelines** button in **Issues**. That
check runs on the operator's key, only for the GitHub users and organizations the operator names.
See `deploy/image/README.md` → *UI-builder guidelines check* in compose-preview-server. It sends
the same request built from the same rules.

## Seeing the prompt, and sharing the result

**Show the prompt** in the Issues panel builds the exact request without running a model. It shows
the system prompt, the user message, the pictures attached and one sentence on where each part comes
from, and **Copy prompt** puts the request on the clipboard as JSON without the picture bytes. On
compose-preview-server the request comes from the server
(`GET /api/ui-builder/v1/designs/{id}/guidelines/prompt`), with the native device and unrolled
pictures. It is the same request an agent gets from `ui_builder_guidelines_prompt`.

Each design keeps one shared result: its latest run, whoever ran it — whether recorded by an agent
via `ui_builder_record_guidelines` or run on the server key via `ui_builder_check_design` or the
**Check guidelines** button. The panel shows that result with its model and who ran it, and says
when it was checked against an earlier revision. The shape is
`compose-ui-builder/guidelines-result/v1` (`DesignGuidelineRecord`).

## The rules

[`android-design-guidelines.json`](android-design-guidelines.json) is the rule set. Each rule has:

| Field | Meaning |
| --- | --- |
| `id` | Stable name; it is the finding's `code`. |
| `platforms` | `wear`, `glasses`, `mobile`. |
| `surfaces` | Optional: `screen` or `widget`. A Wear widget (its root is a widget container) is asked only rules for widgets, and a screen only rules for screens; a rule without `surfaces` applies to both. Leave a rule out of a surface it can only ever answer `not_applicable` for. |
| `kind` | `structure`: the design tree is enough evidence. `visual`: the model needs a picture, and the `check` says which one. |

| `severity` | `warning` or `info`. |
| `guidance` | The guidance as written at `source`. |
| `check` | A yes/no question; YES means the design follows the rule. |
| `source` | Where `guidance` is quoted from: an https page on developer.android.com (the design guides, and the agent skills at `agents/skills/…`) or m3.material.io, a component set in the Wear OS Material 3 Figma kit, or the androidx source whose KDoc it quotes. |

### The pictures each design is shown in

`DesignGuidelineFrames.plan` (in `:ui-builder-export`, so the editor and compose-preview-server
share it) names the frames a design is drawn in. A visual rule's `check` names the picture it is
judged on.

| Design | Pictures |
| --- | --- |
| Wear screen | the **device picture**, its first frame on the watch, scrolled to the top. When a component its catalog marks `ScrollableContent` is on it, also the **unrolled picture**: the same design on a canvas four times as tall, so the whole list shows and `ScreenScaffold` reveals the edge button it hides on the first frame. Content running off the bottom of the device picture continues on scroll, so it is not clipping. |
| Wear widget | the **Samsung** picture (the stadium-shaped launcher container, fully rounded ends) and the **Pixel Watch** picture (rounded rectangle), at the widget's size from `WearWidgetScaffoldSize.hostSpec`. An adaptive widget is drawn at Large. |
| Phone or tablet (`m3`) | the **phone picture** at 412×915dp (compact) and the **tablet picture** at 1280×800dp (expanded), whatever size the design was authored at, so the adaptive rules can compare the two. |
| Anything else | the device picture. |

The file is the only copy. `:ui-builder-export:embedDesignGuidelines` embeds it at build time as
`DesignGuidelineRuleSet.Bundled`. The editor reads it from there, and so does compose-preview-server
through its `ui-builder-export` dependency, so a rule change reaches the server when it next bumps
`composeai-ui-builder`.

## Adding rules

The guides come from the Android Knowledge Base: the offline copy of developer.android.com that the
`android` CLI downloads for `android docs search`.

```sh
android docs search "wear"     # downloads ~/.android/cli/docs/kbzip/dac.zip once
node scripts/guidelines/extract-guidance.mjs --out /tmp/candidates.json
```

The script lists every normative sentence ("must", "should", "don't", "avoid", "at least", …) in
the Wear OS, AI glasses and mobile design guides, the Wear Compose agent skill, the Compose
Material 3 component and design-system pages, and the Wear Compose and Wear widget training, with
the page each came from. Today that is about 500 sentences from about 210 pages.

Candidates are raw material, not rules. Pick the ones a model can judge from one screen, then for
each:

- write the `check` as a question about this design, saying when to answer `not_applicable`
  (for example "If this design is a Tile, …");
- choose `visual` only when the tree cannot answer it;
- leave out anything a measurement answers better. Touch target size, contrast and clipping at
  200% font scale are measured by compose-preview-server's `a11y` check, which is more reliable
  than a model's estimate.

### Sources outside the Knowledge Base

These need a browser and the Figma MCP, so they are harvested by hand rather than by the script.

- **m3.material.io.** The `guidelines` tab of each component page (for example
  `https://m3.material.io/components/buttons/guidelines`) holds the Material 3 Expressive guidance
  for phones and tablets, much of it as Do / Don't captions; the `mobile` rules quote it. The site
  is a single-page app, so read each page in a browser after it renders. For watches it has only
  the four `foundations/watches/` pages (overview, foundations, styles, layout); the Wear component
  guidance is on developer.android.com and in the Wear Compose Material 3 KDoc.
- **androidx KDoc.** Rules that quote a Wear Compose Material 3 component's KDoc cite the
  reference page or the source file on `androidx-main`. Check a quote against the source before it
  ships: the CMP port's sources jar has drifted from upstream before.
- **The Wear OS Material 3 Figma kit** (`B24oss2tTeXAFykyeyusz0`), read-only. Its usage pages have
  their text outlined, and the read-only MCP tools do not return component descriptions, so the
  guidance that survives is in the component sets' text property names, such as
  `Primary label (1-3 lines)`. A rule built on one cites the set:
  `https://www.figma.com/design/B24oss2tTeXAFykyeyusz0/?node-id=35239-93088`.
- **The Glimmer Figma kit** (`HKfLClZDLRyMhf4IQQLna8`) has live text, but each component section
  only summarises the component and links its page under
  `developer.android.com/design/ui/ai-glasses/guides/`, which the script already reads.
