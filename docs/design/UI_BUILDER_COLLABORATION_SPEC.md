# Collaborative editing specification

What happens when several people edit one design, and when one of them undoes: the rules a client or a
server follows, for writing one on any platform. The [guide](UI_BUILDER_COLLABORATION_GUIDE.md) walks
through them with one example; read it first if this is new to you.

**How to read it.** Every rule has a name, such as **E2**. *Must* is required for two implementations to
end on the same design. *May* is left to the implementation.
[ui-builder-collaboration-cases.json](ui-builder-collaboration-cases.json) has cases that name the
rules they try; [Cases](#cases) says how to replay them. A rule marked *(no case)* has none.

**How far to trust it.** There are two implementations here: the editor's own reducer
(`CollaborationReducer`) and the hosted service (`PersistentUiBuilderService`), which has the last word
on a shared design. `CollaborationSpecCasesTest` replays every case on both, and
`CollaborationModelCheckTest` tries every order of up to three commands on them. Both are bounded
checks, not proofs. [Where the two differ](#where-implementations-differ) is listed.

Not covered: who may open a design, which properties and slots a component has, branches, catalog
upgrades, components and how messages travel. The wire types are `DesignCommandV1`, `UndoCommandV1` and
`RedoCommandV1` in compose-preview-contracts.

## The design

A design is a tree of **nodes**. A node has an id, a component, **properties** (name to value), a list of
**modifiers**, and **slots** (name to an ordered list of child ids).

- **D1** A design must have at most one root, every other node in exactly one slot, and no node inside
  itself. This holds after every command. Between the operations of one command there may be a second root.
- **D2** A design has a **revision**, from 0. Each accepted command, undo and redo adds one.
- **D3** A node id must not be used for another node, even after its node is deleted.

## Commands

A command has an `id` its author makes up, the author (`by`), the revision the author was looking at
(`base`), and a list of operations. An undo or a redo has the id of what it reverses in place of the
operations. One server puts all commands in order; "now" below is the design when a command's turn
comes, and "what the author saw" is the design at `base`.

| Operation | Does |
|---|---|
| `setProperty`, `removeNodeProperty` | write or unset one property of a node |
| `setModifiers` | replace a node's whole list of modifiers |
| `insertNode` | add one node at a [place](#places) |
| `moveNode` | move a node, with all inside it, to a place |
| `deleteNode`, `restoreNode` | take a node and all inside it out, or bring it back |

- **C1** A command must be all or nothing, and one revision, however many operations it has.
- **C2** A refused command must change nothing, the revision included.
- **C3** A command must be refused if its `base` is below 0 or above the current revision. It may be
  refused if the server no longer keeps what it needs of that revision.
- **C4** A command sent again with the same id and content must get the answer it got the first time,
  a refusal included, and change nothing. This check comes before every other.
- **C5** An id used again with other content must be refused.
- **C6** Every command must get an answer. Nothing a client sends may stop the server. *(no case)*

## Editing at the same time

- **E1** The last write stands. Each property is one value, a node's modifiers are together one value, and
  so is a node's place. Nothing is merged within a value.
- **E2** An accepted command must report each value it wrote that had changed since `base`:
  `STALE_PROPERTY_WRITE` for a property or modifiers, `STALE_MOVE` for a place. So its author can be told
  they replaced something they had not seen.
- **E3** An undo or a redo counts as a change for E2.
- **E4** Writes to different values must all stand, whatever order they come in and whatever their `base`.
- **E5** An operation on a node that is gone, or into one, must be refused.
- **E6** A command with a `deleteNode` or a `restoreNode` must be refused unless its `base` is the current
  revision. A delete takes everything inside with it, so its author must have seen what that is.
- **E7** A delete takes the node and all inside it. A restore must bring back the same nodes, with the
  values and in the places they had.
- **E8** `insertNode` must be refused if its node already names children. A whole tree is one command that
  inserts its nodes one by one, parents first.

## Places

A place is a parent and slot, with `afterNodeId`, `beforeNodeId`, both or neither. With neither it is the
end of the slot.

- **P1** The named neighbours must be looked up in what the author saw, plus what this command has already
  placed, and not in the design now. If one is not in that slot there, the command must be refused. If it has
  been moved or deleted since, the command still works.
- **P2** The node goes where its author would have seen it go: right after `afterNodeId`, or right before
  `beforeNodeId`.
- **P3** Nodes put in the same gap by people who had not seen each other's must come out in the same order
  whichever command came first.
- **P4** Nodes one command puts one after another must stay together and in order, in the cases P3
  covers.

### Position keys

P1 to P4 hold, and every implementation gets the same order, when each node's place is kept as a **key**:
a list of whole numbers that never changes until the node is moved. A slot's children are sorted by key.
Keys compare number by number, and a missing number counts as 0. Keep the keys of every revision a `base`
may name, and give a deleted node its old key when it comes back.

- **P5** A key is made this way:
  - In the first design, the child at index `i` has the key `[(i + 1) * 1024]`.
  - To place a node, take the keys of the slot as the author saw it (P1), without the node itself. `left` is
    the key of `afterNodeId`, and `right` the key of `beforeNodeId`. If only one is named, the other is its
    neighbour there, if any. If neither is, `left` is the last child.
  - The key is `between(left, right) + suffix(command id + ":" + index of the operation) +
    suffix(node id)`.
  - `suffix(text)` is each UTF-16 code unit plus 2, and then a 1.

  ```
  between(left, right):
    if there is no right:  return left + [512]
    for i = 0, 1, 2, …:
      low  = left[i],  or 0 past its end
      high = right[i], or 1024 past its end
      if high - low > 1:  return result + [low + (high - low) / 2, rounded down]
      result = result + [low]
  ```

## Undo

- **U1** People must only undo and redo their own commands. An unknown id, or someone else's, is refused.
- **U2** An undo takes back every operation of a command, or is refused.
- **U3** An undo is a new command: it has its own id, adds a revision, and works on the design now. Its `base`
  should be the current revision. Nothing is removed from history.
- **U4** Undo must put back what the command replaced: the value from before, or nothing if there was none;
  the place from before; the node that was deleted, as it was; or no node where one was inserted.
- **U5** Undo must be refused if a value the command wrote is not now what the command left there. Otherwise
  it would take away someone's later work.
- **U6** Once a later write has itself been undone, the one before it can be. So undoing several commands,
  newest first, always works when nobody else has touched the same values.
- **U7** An undo or redo that takes a node out must be refused if that node, or anything inside it, has
  changed since, or if anything has been put inside it.
- **U8** A redo puts back what the command did, under the same rules the other way round.
- **U9** A command already undone must not be undone again, and an undo already redone must not be redone
  again. After a redo, the command can be undone again.
- **U10** Later work on other values must not stand in the way: a colour can be undone after someone moved the
  node. Modifiers, each property, and the place are all separate here.
- **U11** The result must obey D1. An undo that would put a node back into a parent that is gone is refused.

## Where implementations differ

All four of these are allowed. The cases keep away from them.

| | Hosted service | The editor's reducer |
|---|---|---|
| Undo of a move, when the node's values or what is inside it changed since | refuses | takes the move back and keeps the later work |
| Undo of a write, when someone has since written the same value again, or unset what was already unset | accepts | refuses |
| Undo with an older `base` | accepts | refuses |
| Undo of one command that sets modifiers and something else | accepts | refuses |

These are not free choices, but the editor's reducer does not follow them yet:

- **With no neighbour named**, it puts a node first. The editor always names a neighbour for the front of a
  slot, so this does not reach a server.
- **`between`** is different when two neighbours' keys differ by one at some number. Both answers are
  between the two, but they are not the same key. So in a rare tangle of several people adding to one gap,
  its order may not be the service's. In 60,000 random tangles of three to six inserts it happened once.

The code in a refusal is for people and logs. Implementations may pick a different one, so a client must not
depend on which. The cases list those in use.

## Cases

[ui-builder-collaboration-cases.json](ui-builder-collaboration-cases.json) is plain JSON. `start` is the
design every case begins with. To replay a case, start from it at revision 0 and send each step:

| In a step | Is |
|---|---|
| `id`, `by`, `base` | as in [Commands](#commands) |
| `edit` | the operations; or `undo` or `redo`, the id to reverse. On the wire, `insertNode` and `moveNode` have `parent`, `afterNodeId` and `beforeNodeId` inside `location`. |
| `then.refused` | the command is refused, with any one of these codes |
| `then.revision`, `then.design` | the design it leaves. Slots, properties and modifiers that are empty are left out. |
| `then.overwrites` | what E2 reports: the code and the node, in any order |

A step that repeats an earlier one is a retry (C4): expect the same answer as before, and no change.

The cases were written by a small separate implementation of this text, in Python, and then checked against
both implementations here. Add one by hand in the same form: `CollaborationSpecCasesTest` fails if either
implementation does something else, if a case names a rule that is not here, or if a rule has neither a case
nor *(no case)*.
