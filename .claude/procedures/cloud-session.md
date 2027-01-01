# Working in a cloud session

A cloud session runs in a container that is thrown away. The checkout is cloned fresh when the
container starts, and everything that was not pushed is gone when the container is reclaimed. The
person cannot see the working tree, open a file or run a command. They see only the chat.

That is the whole reason this file exists. The project rule stays as it is: **never commit until
the user asks** (see "User Preferences" in `CLAUDE.md`). But "leave it in the working tree and let
the user review it" does not work here, because there is no tree for them to look at and the tree
does not survive the night. So the rule is kept, and a place is added where work can be parked
without asking.

## Two branches

| Branch | What goes there | Who asks |
|---|---|---|
| `claude/bench` | test benches, replay harnesses, measurement scripts, throwaway experiments | nobody — push freely, as often as you like |
| a work branch (`aimi-v14`, ...) | anything that ships to a phone, and anything the user will build an APK from | the user, every time, in words |

`claude/bench` is a parking place, not a queue for review. Nothing is merged from it. When an
experiment on it turns into a change worth keeping, the change is made again on the work branch,
and that needs the user's OK like any other change.

Rebase `claude/bench` on the work branch when you need its newest code. Never the other way round.

## Three classes of change

Ask at the level the change can hurt, not at the level it is easy to describe.

1. **Engine code** — anything that can change a dose: the loop, the guards, the profile, the pump
   driver. Propose, wait for a clear yes, then edit. This is the project rule, unchanged.
2. **Bench and test code** — agree on the *experiment*, not on every line. "Run it on a closed
   loop with a 0.6 U ceiling" is the yes; you do not come back for each counter you add to the
   bench to answer it. Say afterwards what you changed.
3. **Documentation and notes** — write it and show it. A file under `.claude/` or `_docs/` that
   changes no behaviour needs no separate approval, but still no commit to the work branch until
   asked.

## Before a push to a work branch

Run the suite CI runs, not the modules you touched. The command is in
`.github/workflows/unit-tests.yml`; add `--continue` yourself:

```
./gradlew --console=plain --no-daemon --continue \
  testFullDebugUnitTest testDebugUnitTest jvmTest testAndroidHostTest :desktop:shell:test
```

A push to `claude/bench` does not need it. That is the point of the branch. A push that touches no
code at all — markdown only — does not need it either.

## Things this container gets wrong

- **The locale is POSIX.** Gradle must be run as `LC_ALL=C.UTF-8 ./gradlew ...`, or tests that read
  or write non-ASCII fail for no reason that is in the code. `-Dfile.encoding=UTF-8` does not fix
  it. This is the container, not a defect in the repo: do not "fix" it with a commit.
- **There is no `/dev/kvm`.** A graphical Android emulator cannot run. Host tests and the replay
  benches are the only way to see the algorithm move.
- **One Gradle build at a time**, no daemon, `--max-workers=2..3`. Two builds contend on the build
  cache and fail tasks that are fine.
- **Temporary files go to the session scratchpad**, never into the checkout. They do not survive
  either, so anything the user will want again has to be pushed or written into the chat.
- **Use `git -C <root>`**, never `cd <root>; git ...` — see the Bash rules in `CLAUDE.md`.

## Ending a session

Before the user leaves, say plainly what will not survive: uncommitted files, scratchpad data,
upstream clones. Then ask once whether to push. Do not push because the session is ending; the
reason to push is that the work is worth keeping.
