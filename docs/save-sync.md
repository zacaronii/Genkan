# Save sync: the rules

What `SaveSync` keeps to when it syncs a game's save with RomM. Change this page together with the code.

A game's save can be in more than one place on the device: the GameCube's, for one, in Dolphin's app
and in the built-in player. Each place is a copy of its own. For each, Genkan notes which save was
there and which was RomM's newest when the two were last **in step**.

A game's place is that of the player that runs it: the game's own choice of player, else its
console's, as the launcher decides.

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
6. RomM is told only once the save is in place. If that fails, the sync failed, and is tried again.

## When this device's save may go up as the newest, unasked

RomM has none for the game, or all of these hold:

1. RomM finds it newer than its own newest, and takes it (it refuses with 409 when this device never
   had that newest one).
2. RomM's newest is still the one this place was last in step with. Where that was never noted: the
   game's other player has no note either, and the save the game was started from was RomM's newest,
   or is neither older than it by its file's time nor one of the older versions RomM keeps.
3. All the files the save is known to have are here.
4. It wasn't begun from nothing: the game had a save here when it started.

## What makes a conflict

Any other difference. Both saves stay where they are, this device's is also archived in RomM
(outside the slot, under a name of its own with the time, the same contents once), and nothing goes either way until the player chooses or
both sides hold the same save. The status stays "Conflict" until then, also when the archiving or
the rest of a sync failed, so the choice is always there. Two cases are not conflicts:

- Neither side changed since they were in step, or they differ only in the emulator's own files.
- RomM's save would go over another game's file. Nothing is replaced, and the status says whose it is.

## The one limit

The notes began with the version that brought these rules. An old copy played on offline with the
version before it, and never sent, looks exactly like an ordinary play not sent yet: it goes up at
the first sync after the upgrade, also over a newer save in RomM. RomM keeps that one among the
slot's older versions.

## Deleting

A save deleted in RomM is never deleted here. One deleted only here comes down again at the next
start, as it may just be with the game's other player: delete it in RomM too.
