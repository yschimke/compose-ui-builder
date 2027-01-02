# A walk through the collaborative editing specification

Ann and Bob have the same design open. This guide follows them through one edit, a clash, two inserts in
the same place, and an undo, and points to the [rules](UI_BUILDER_COLLABORATION_SPEC.md) as they come up.
Each section ends with the [cases](ui-builder-collaboration-cases.json) to have passing before the next.

The design is the one every case starts with:

```
root
├─ items:   a   (text: "start")
└─ extras:  b
```

## The idea

Nobody locks anything. Each person edits what they see, and sends what they did. One server puts the edits
in order, and applies each to the design as it is by then, which may have moved on.

So every edit says two things: what to do, and **which revision its author was looking at**. The second is
what makes it work. It tells the server what the author could not have known.

## Step 1: one person editing

**Rules: D1 to D3, C1 to C6, E1.**

Ann changes the text of `a`:

```json
{"id": "1", "by": "Ann", "base": 0,
 "edit": [{"type": "setProperty", "nodeId": "a", "property": "text",
           "value": {"type": "string", "value": "Ann"}}]}
```

The server applies it and answers with revision 1.

Now the network drops before Ann hears back, and her client sends it again. It must not be applied twice, so
the server keeps the answer to every id and gives the same one again. Write this first, and check it before
anything else, even before the revision: by now `base` 0 is old.

A command may have several operations. They all happen or none do, so work on a copy and keep it only if
every one succeeds.

**Done when** these pass: *one edit*, *a command is all or nothing*, *a base that is not there yet*, and the
cases on retries and reused ids.

## Step 2: two people, one value

**Rules: E1 to E8.**

Ann and Bob both look at revision 0. Ann writes `"Ann"`, which becomes revision 1. Then Bob's write arrives:

```json
{"id": "2", "by": "Bob", "base": 0, "edit": [ … "value": "Bob" … ]}
```

Bob's stands, because it came last. But `a.text` changed at revision 1 and Bob was looking at 0, so Bob
replaced something he could not have seen. The answer says so:

```json
{"revision": 2, "overwrites": [["STALE_PROPERTY_WRITE", "a"]]}
```

To do this, keep for each value the revision that last changed it. If that is above `base`, report it. If Bob
had sent `base` 1, he would have seen Ann's text and chosen to replace it, and there is nothing to report.

What counts as one value decides what clashes. Each property is one. All of a node's modifiers together are
one, because their order matters. A node's place is one. So if Ann changes the text of `a` while Bob moves it,
both stand.

Delete is stricter. If Ann puts a new button in a panel while Bob deletes the panel, last-write-wins would
lose the button without anyone choosing to. So a delete must come from someone who has seen the newest design.

**Done when** all the cases that name an **E** rule pass.

## Step 3: where things go

**Rules: P1 to P5.** This is the hardest part, and the one to take slowly.

Ann adds `c` after `a`. Bob, who has not seen that, adds `d` after `a`:

```
Ann saw   a        and sent   insert c after a
Bob saw   a        and sent   insert d after a
```

An index would not work: "put it at 1" means something else once the list has changed. So they name a
neighbour. That leaves two questions.

**What if the neighbour has gone?** Suppose the list was `a c d` when Bob looked, and he adds `e` after `c`.
Before it arrives, Ann deletes `c`. Bob still meant "between `a` and `d`", and that is where `e` must go. So the
server has to remember where `c` *was* at the revision Bob saw.

**Who goes first in the same gap?** If it were whoever came last, a client that shows its own edits before the
server answers would have things jump about. It must come out the same whichever arrived first.

One idea answers both. Give each node a **key** that says where it is, and never change it until the node is
moved. Sort by key. To put something between two nodes, make a key between theirs.

`a` is the first child, so its key is 1024. Nothing follows it, so a node after it gets its key and then 512, and
then the command's id and its own. Keys compare number by number, like words in a dictionary:

```
a    [1024]
c    [1024, 512, 99, 112, 112, 47, 51, 60, 50, 1, 101, 1]
             │   └ "ann-1:0", each character plus 2    └ "c", plus 2
             └ 512: after a, with nothing on the right
d    [1024, 512, 100, 113, 100, 47, 51, 60, 50, 1, 102, 1]
                 └ "bob-1:0"
```

They agree up to 512, and then `ann-1` comes before `bob-1`. The order does not depend on who was first, and a
deleted node's key still says where it was.

Implement `between` exactly as the specification has it. Any function that gives a key between the two would
work alone, but two implementations must give the *same* key to agree on the order of what is put in later.

**Done when** all the cases that name a **P** rule pass. *The same two, the other way round* is the one to
watch.

## Step 4: undo

**Rules: U1 to U11.**

With one person, undo is a stack of old designs. With two, going back to an old design would throw away the
other's work. So an undo is a new edit, one that puts back only what its command changed.

For each operation, keep what was there before and what it left. Ann's write in step 1 is:

```
a.text   before: "start"   after: "Ann"
```

Undo asks one question first: **is it still what I left there?** If `a.text` is `"Ann"`, put back `"start"`. If
it is now `"Bob"`, refuse, and tell Ann that someone has changed it since. Redo is the same thing the other way
round.

That one question answers most of the rules:

- Ann writes `"one"`, then `"two"`. Undo finds `"two"` and puts back `"one"`. Undo again finds `"one"` and puts
  back `"start"`.
- Bob moved `a` since. Its text is still what Ann left, so her undo works, and `a` stays where Bob put it.
- Bob's own undo put `"Ann"` back. Now Ann can undo hers.

Taking a node out needs more care. If Ann inserted `c` and Bob has since written in it, undoing Ann's insert
would delete Bob's work. So compare the node *and everything inside it* with what the command left.

**Done when** every case passes.

## Step 5: show it before the server answers

The rules do not need this, but people expect it. A client can apply its own command at once to its own copy,
with the same code, and send it. When the server's answer or someone else's command arrives:

1. Go back to the last design the server confirmed.
2. Apply what the server sent, in its order.
3. Apply your own commands that it has not answered yet.

This is why the rules are written to give everyone the same result. Where you and the server disagree, the
server is right.

## Step 6: look for what the cases missed

Cases check what someone thought of. `CollaborationExplorer.kt` tries *every* order of up to three commands from
two people, and after each one checks that the design is still one tree, that refusals change nothing, that
overwrites are reported, that undo puts the design back as it was, and that it never takes out later work. It is
under 500 lines and is worth porting: it found faults in both implementations here that the ordinary tests
had not.

## Where things are

| | |
|---|---|
| The rules | [UI_BUILDER_COLLABORATION_SPEC.md](UI_BUILDER_COLLABORATION_SPEC.md) |
| The cases | [ui-builder-collaboration-cases.json](ui-builder-collaboration-cases.json) |
| The editor's reducer | [`CollaborationReducer.kt`](../../ui-builder/src/commonMain/kotlin/ee/schimke/composeai/uibuilder/CollaborationReducer.kt) |
| The hosted service | [`PersistentUiBuilderService.kt`](../../ui-builder-runtime/src/main/kotlin/ee/schimke/composeai/uibuilder/service/PersistentUiBuilderService.kt) |
| The explorer | [`CollaborationExplorer.kt`](../../ui-builder/src/jvmTest/kotlin/ee/schimke/composeai/uibuilder/CollaborationExplorer.kt) |
| Editing offline and sending it later | [UI_BUILDER_DESIGN_PORTABILITY.md](UI_BUILDER_DESIGN_PORTABILITY.md) |

To change a rule, change both implementations, the text and the cases together, then run:

```shell
./gradlew :ui-builder:jvmTest --tests '*CollaborationSpecCasesTest*'
```
