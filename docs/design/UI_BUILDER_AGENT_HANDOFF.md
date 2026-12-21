# Agent handoff and presence

The desktop editor offers [local Claude Code, Codex and OpenCode sessions](UI_BUILDER_LOCAL_AGENTS.md)
alongside a **Your agent** tab for the prompt panel. Those local sessions use installed harnesses
and local authentication; no provider token goes to the design host. The shared JVM view can opt
into the same adapter for remote designs with a live comment feed.

The web editor's **Connect agent** action opens the prompt panel directly, with no in-browser chat
tab. One toolbar control owns connection and activity; there is no separate invitation bar above
the workspace. Sharing also lives in the main toolbar: a **Private**/**Public** control with the
full access rule in its tooltip. At compact widths a visibility icon stays beside the title, and
**More → Sharing** opens the same host-owned sharing page. These controls replace the former
sharing strip; access, revision and error notices retain their existing status strip.

The agent control shows a recent agent's reported name, with an extra-participant count when more
than one agent is active, or **Connect agent** when none are reported. Tooltips and accessibility
descriptions include reported model names. Unavailable activity is distinct from a known empty
roster. Clicking the control opens the prompt panel, which also lists browser viewers and recent
agent activity and offers full setup or minimal prompts.

## Working with your agent

The editor hands off to the agent you already run (Claude, Codex, Antigravity, ChatGPT, Cursor, and
other MCP clients) instead of running a model of its own:

1. Open **Connect agent** and click **Claude**, **Codex**, **Antigravity**, **ChatGPT**, or **Copy
   prompt** to launch with the current design prefilled. Once you choose an agent, the editor
   remembers it in `localStorage` and shows a single primary **Open in \<Agent\>** button on future
   opens (with a **Switch agent** toggle beside **Show prompt & setup**).
2. When comment handoff is available, the launched or copied prompt tells your agent to check
   canvas comments with `ui_builder_await_comments` while actively working on the task or
   discussing the design (not indefinitely afterward), keeping its state in its own runtime.
3. Expand **Show prompt & setup** to inspect or edit the prompt, toggle **Include setup in prompt**,
   open **Agent setup** / **Add to VS Code** / **Add to Cursor**, or save custom instructions.
4. In hosts that support MCP Apps, the editor can also render inline inside the agent's own chat
   surface; see [MCP App host](UI_BUILDER_MCP_APP_HOST.md).

Prompt preferences are stored on this browser's origin, separate from the design document:
`ui-builder.agent.preferences` stores the preferred agent (`preferredTarget`), setup history,
legacy invitation dismissal and general instructions; `ui-builder.agent.document.<designId>` stores
a design override. A blank override uses the general instructions. Copying a prompt does not claim
setup succeeded. Observed agent activity selects the minimal prompt; **Include setup in prompt**
controls whether setup steps are included.

The minimal handoff carries the design URL, MCP server name and endpoint, skill name and public
setup guide. The HTML shell also exposes the endpoint and recovery instructions before Wasm loads;
`window.__uiBuilderAgent` supplies the current design's credential-free handoff after it opens.
Browser credentials never become part of this handoff.

## Host integration

The companion compose-preview-server change exposes
`GET /api/ui-builder/v1/designs/<designId>/agents`, gated by read access to that design and served
with `Cache-Control: no-store`. The payload is `{ "agents": [{ "id": "opaque-id", "name": "MCP agent",
"model": "optional reported model" }] }`. Public readers receive anonymous labels and no model.
The browser polls every ten seconds; a missing, refused or failed endpoint means presence is
unavailable, rather than an empty room. Local documents and pinned revisions do not poll.

The hosted MCP endpoint is stateless. Its roster records authorized tool activity for a design:
participants stay present while a call runs (including bounded comment waits), and for thirty
seconds afterward. It does not promise an idle client is connected. Agent identity is cosmetic:
optional `agentName` and `agentModel` tool arguments supply a reported client/model; neither is an
authorization input. Unknown models are omitted. Presence never changes the document or revision.
Browser presence continues using the existing WebSocket protocol and its expiry rules.

## Browser launch

- **Claude** (`https://claude.ai/new?q=…`), **Codex** (`codex://new?prompt=…`), **Antigravity**
  (`antigravity://open?prompt=…`), and **ChatGPT** (`https://chatgpt.com/?q=…`) prefill the current
  prompt in that host's composer without sending it automatically or carrying browser credentials.
  Because browsers cannot query whether a custom protocol handler is installed, **Codex** and
  **Antigravity** fall back to the web app (`https://chatgpt.com/?q=…` and
  `https://antigravity.google.com`, copying the prompt for Antigravity web) on mobile or if the
  page stays focused after two seconds.
- **Add to VS Code** (`vscode:mcp/install?…`) and **Add to Cursor**
  (`cursor://anysphere.cursor-deeplink/mcp/install?name=…&config=…`) open documented MCP install
  links with only the public HTTP MCP endpoint, so the host prompts the user to review and install
  the server.
- Other clients use **Agent setup**, which links canonical skills from `yschimke/skills` and hosted
  MCP wiring from `yschimke/compose-agent-plugins`, with separate Claude Code, Codex, Antigravity
  and Other paths. A local host's prompt and install link use that host's endpoint.
