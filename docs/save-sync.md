# Save sync: the rules

What `SaveSync` keeps to when it syncs a game's save with RomM. Change this page together with the code.

A game's save can be in more than one place on the device: the GameCube's, for one, in Dolphin's app
and in the built-in player. Each place is a copy of its own. For each, Genkan notes which save was
there and which was RomM's newest when the two were last **in step**.

A game's place is that of the player that runs it: the game's own choice of player, else its
console's, as the launcher decides. A file the built-in core can't play runs in the console's app,
so its place is the app's.

Where a place is one file named after the game, two games with the same file name have one between
them. It syncs as the save of the game first started or synced there, for as long as that one is on
the device and its player keeps its save in that file. The other game isn't synced, and its status
says why.

Once the first game is deleted, renamed or played elsewhere, the file is the other one's. What it
holds then is still the first one's save, so it never goes up as the other's unasked: it's a question
if RomM has a save of that game, and otherwise nothing goes up until that game has saved itself.

The built-in player keeps 3DS saves as folders in Azahar's own data, and PS2 saves on a memory card
per game (below), which Genkan can't sync yet: nothing goes either way, and the status says so, as a
plain fact and not as a failure. The resume state still syncs.

DuckStation writes its memory cards so that only it can read them, also where Shizuku helps. A save
put there would never come back out, so PlayStation games played in DuckStation aren't synced either,
and the status says so. RomM has the built-in player's.

A player that keeps a game's save in one file is never given a zip, whatever RomM has. The save here
stays, and the status says it's another player's, at a play's end as well: it never comes down by
itself. A zip already in that file's place, put there by an earlier version, counts as no save here.
In a conflict with no save here that this player can read, only RomM's can be kept. An empty file
counts as no save either.

The status is about the save of what plays the game. Once something else is chosen to play it there
is none until the next sync, but for a conflict, which stays.

## Which start a play goes by

What a play writes to (the real saves, or a test play's scratch) and what it asks about a newer save
come from its start, and are fixed there.

1. The player ended by Android in the background is made again with the start it had then. Nothing is
   opened, read or written until the new start arrives, and that one alone counts. Opened again with
   no start of its own, it closes and says to start the game again.
2. A game still open gets a start for another game, or for itself with the other kind of saves: it is
   kept and closed first, under what it was started with, and the new start is made once its process
   has ended. If the launcher can't be reached for that, the open game stays and says so.
3. A start for the same game and the same saves goes back to the open game.

## When RomM's save may come down

1. Only in the launch's own sync, just before the game starts, or when the player picks RomM's save
   in a conflict. The sync after a play and the retries (network back, Genkan started) never write
   into a save folder; what they find waits for the next start.
2. Never while the game is starting, open in the built-in player (left with Home too), or in a play
   that hasn't ended.
3. Only where there's no save here, or the one here is an old copy: the same as when this place was
   last in step, or, where that was never noted, one of the versions RomM keeps. And never if it is
   older than the one here. It's looked at again just before it's replaced: changed meanwhile, it stays.
4. Everything it replaces is copied to `Genkan/save-backups` first. No backup, no restore.
5. Never over a file here that belongs to another game, nor into that game's save folder.
6. It is what RomM says it is: its hash is the one RomM has for it. An empty file, or a zip where one
   file goes (or the reverse), never is. A resume state has to be whole and the core's own.
7. It goes in whole or not at all. Each file is written beside its place, flushed to storage and then
   renamed over it; a folder is filled beside and swapped. A save of several files is noted while it
   goes in. Cut short, it goes back to what it was when Genkan starts again, at the game's next start
   or at the next sync; what is there by then is copied aside first, and if it can't be, it stays.
   Until it could be put back nothing is sent, also not by a choice in a conflict, and the status says so.
8. RomM is told only once the save is in place. If that fails, the sync failed, and is tried again.

## When this device's save may go up as the newest, unasked

RomM has none for the game, or all of these hold:

1. RomM finds it newer than its own newest, and takes it (it refuses with 409 when this device never
   had that newest one). Not needed when the save was made by a play begun from the save both had,
   and RomM's newest is still that one: then neither a wrong clock nor a lost confirmation stops it.
   Genkan tells RomM again that this device has that save, and sends once more.
2. RomM's newest is still the one this place was last in step with. Where that was never noted: the
   game's other player has no note either, and the save the game was started from was RomM's newest,
   or is neither older than it by its file's time nor one of the older versions RomM keeps.
3. All the files the save is known to have are here.
4. It wasn't begun from nothing: the game had a save here when it started.
5. No other game with the same save file was played since the two were last in step, and the save
   here isn't the one another game was last in step with.

When an upload's answer never arrives, RomM may have taken the save. Genkan remembers what it sent:
if RomM's newest is one of those, the two were in step at that save.

## What makes a conflict

A conflict is about one place. The game's other player syncs on, but the status stays "Conflict"
while any of its places has one. The status and the buttons name the player whose save it is, and the
choice is about that save only. Where both have a conflict, that of the player that runs the game
comes first.

Keeping that save makes it RomM's newest, which then goes over the other player's at its next start.
So if the other player's save here is newer than the one the conflict began with, or can't be looked
at, Genkan says so first, and sends nothing until the player chooses again.

Any other difference. Both saves stay where they are, this device's is also archived in RomM
(outside the slot, under names of its own with the time: the save the conflict began with, and the
latest since if it was played on), and nothing goes either way until the player chooses or both
sides hold the same save. The status stays "Conflict" until then, also when a sync failed, with the
reason beside it, so the choice is always there. Two cases are not conflicts:

- Neither side changed since they were in step, or they differ only in the emulator's own files.
- RomM's save would go over another game's file. Nothing is replaced, and the status says whose it is.

## The resume state

One per game and core, the built-in player's own. The side that changed since the two were last in
step goes to the other. When both changed, both are kept: this device's goes up beside RomM's under
a name of its own, and from then on only that one is replaced, never another device's. Once this
device takes RomM's, there is one line again.

RomM's comes down whole or not at all, and the device's own isn't lost: it moves along the last three,
as after a play, and the Load page shows it ("Where you left off before").

A resume state holds the save as it was then, so going on from an old one and saving in the game
replaces a newer save. As a play ends, Genkan notes which save its resume state was left with. If
the save is another one at the next start:

1. It's copied to `Genkan/save-backups` before the game starts, the same save once.
2. Start comes first, and Continue says it is from before the newer save. Chosen, it asks once more.
3. If the copy can't be made, or takes more than five seconds, there's no Continue this time.

A state the player goes on to from there is still from before the newer save: the question comes back
at each start until the game saves. A play that loaded no state goes with the save it started with.

Without a note (a state from before this rule, or a play whose end wasn't seen) a save written after
the state counts as another. For a state another device sent, RomM's times decide: sent before
RomM's newest save, it counts as from before that save. If RomM can't say when that was, the state
stays there until the next start.

A state known to be from before the save here isn't sent as the game's own, as another device would
take it for a newer one. It goes up beside RomM's as `resume-before-save-<time>`, the same file each
time, and no device takes it by itself. One from before another save than the last such state gets a
file of its own. Once the game is left with its save again, its state is the
game's own again, and that file stays in RomM as it is.

There's no question in any other case, nor where the saves aren't synced (3DS, PS2). The pause menu's
"Where you left off" doesn't ask. Where the copy couldn't be made, the menu doesn't load the states
from before this play either.

A state that comes down goes with RomM's newest save, which in a conflict isn't the one here: it's
asked about until RomM's save is taken.

Whether RomM's state changed since the last sync goes by its time, id and size. RomM's answer to an
upload has the time to the millisecond and its list to the second, so less than a second apart is the
same time; a state replaced within that second shows by its id or its size.

## How the built-in player writes a save

1. The battery save is written beside its place, flushed to storage and then renamed over the one
   before. Save states, but for the one that undoes a load, and the sync's notes are flushed too.
2. Before a play's first write, the save it started with is copied to
   `Genkan/save-backups/<player>/<game>/last-play.srm` (or the save's own ending), over the one of
   the play before. No copy, no write.
3. A save that can't be written (the storage full, the access withdrawn) leaves the old one as it was
   and the game running. The player is told why, and it is tried again every 30 seconds, at Home and
   at the end; one that fails at the end is said not to be saved. At Home it's said once, over what
   comes to the front, and not at the tries while the game is away.
4. An empty save file, or an empty file of its clock, starts the game as having none.

The cores that write their saves themselves (PSP, PlayStation 2, GameCube, Wii, Dreamcast, 3DS) don't
go through this.

## PS2 memory cards

In the built-in player each PS2 game has a memory card of its own, `Genkan/saves/lrps2/<file name>.ps2`.
Before, all of them wrote to one shared card in Genkan's own files.

1. A game's first start makes its card. Where the shared card holds saves the game gets a full copy of
   it, and the player is told; else an empty, formatted card. The shared card in slot 2 is treated the
   same, as `<file name> (card 2).ps2`.
2. The shared cards are never written again, and a copy of each is kept in `save-backups/lrps2/shared`.
3. A card is the game's once it's in place whole and listed in `cards.json` beside the cards. If the
   shared card can't be read, or the new one can't be written, the game doesn't start and says why.
4. A game renamed in RomM, or given another id there, keeps its card. Two games with one file name have
   a card each: the second one's name has its RomM id in it. If `cards.json` is lost, the cards are
   found by their names. Where two games have the name and it isn't clear whose `<file name>.ps2` is,
   it isn't used, and the player is told. Renamed to `<file name> (<RomM id>).ps2`, in place of the new
   one, it's that game's.
5. Before each play the card is copied to `save-backups/lrps2/<card>/last-play.ps2`, over the copy of
   the play before. If that fails the game starts, and says so. A damaged card (another size, not
   formatted, its root folder can't be followed) never goes over that copy: the game doesn't start, and
   says where the copy is. Only a blank card nothing was kept of is left to the game to format.
6. A card that has gone is replaced by a new one as in 1, which the player is told. Its last copy stays
   in `save-backups`, and later copies don't go over it. A second card that has gone is told too; it's
   made again only together with the first.
7. A damaged shared card isn't given to a game, which then starts with an empty one and is told. Its
   copy is in `save-backups/lrps2/shared`.

## Test plays

A test play writes none of the real files: its saves folder, its save states and its copy of the
consoles' system files (where the Dreamcast and the PS2 keep their clock and settings) are scratch.
A PS2 game gets an empty, formatted memory card there, not a copy of its own.

What's noted of test plays is kept apart from the real games, and dropped with their scratch saves
once test mode is switched off.

## Known limits

In each of these a save can go up over another without a question. Nothing is lost for good: the one
it replaced is among the slot's older versions in RomM, and can be put back from there.

**A start Genkan couldn't look at.** With Shizuku off (usual after a restart of the device), or too
slow to answer, Genkan can't see an app's save folder as the game starts. If the save was gone then,
the new one the play begins from nothing goes up once Shizuku runs again, as rule 4 can't be checked.
Asking would mean a question after every play without Shizuku, so Genkan doesn't. To be safe, start
Shizuku before playing in an app.

**Played on while a save was half replaced.** Genkan was ended while RomM's save of several files went
into an app's folder, and Shizuku is off from then on, so it can't be put back. A play of that game
starts from the mix. Once Shizuku runs again the save from before the mix goes back, and what the play
saved is only in `Genkan/save-backups`.

**An old copy put back by hand.** Dated today and no longer kept by RomM, in a folder that was never
in step, it looks like a save just made, and goes up.

**An old copy from before these rules.** The notes began with the version that brought these rules. An old copy played on offline with the
version before it, and never sent, looks exactly like an ordinary play not sent yet: it goes up at
the first sync after the upgrade, also over a newer save in RomM.

**Two games that shared a save file before these rules.** Where Genkan never noted which save each
was last in step with, it can't tell whose the file holds at the first start after the upgrade. The
same goes for a play of the other game that was never sent before the upgrade.

**A resume state sent later than a save it's from before.** A device that goes on from an older save
offline, and comes back once another device's newer save is in RomM, sends its state after it.
Nothing here says that state is the older one, so a device that takes it goes on from it with no
question. The same goes for a state sent while that device's save is in conflict. Saving in the game
then replaces the newer save, with no copy on that device; it's among the slot's older versions in RomM.

**A needless question after "Keep this device's".** The state of that play went up during the
conflict, before its save did. RomM's times then say it's from before the save, so another device
that takes both is asked though they belong together. Nothing is lost by either answer.

## Deleting

A save deleted in RomM is never deleted here. One deleted only here comes down again at the next
start, as it may just be with the game's other player: delete it in RomM too.

Deleting a download deletes its save states here. But where the game was left last stays on the device
if it isn't the game's own state in RomM: never sent, or only kept beside it. The message after the
delete says so. On a console whose states aren't synced one always stays. It takes space until then.

It's there again once the same game is downloaded again: the same id and exactly the same file name.
Another game under that id, as another RomM can have, doesn't get it; the state stays where it is,
for its own game. RomM's address isn't compared: one RomM can be reached at several, and another
with the same id and file name would have the same game.
