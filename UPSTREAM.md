# Upstream

BetterUi started as a snapshot of [Lawnchair](https://github.com/LawnchairLauncher/lawnchair) `16-dev` at
`2fcaea8cc47be3427a9b089698e82cacd700b77b` (2026-11-29). Lawnchair is GPL-3.0, and so is BetterUi.

History was not imported (87k commits), so sync by patch:

```bash
git remote add lawnchair https://github.com/LawnchairLauncher/lawnchair.git
git fetch lawnchair 16-dev
git diff 2fcaea8cc47be3427a9b089698e82cacd700b77b lawnchair/16-dev > upstream.patch
git apply --3way upstream.patch
```

Then update the SHA above to the new base.

Submodule `platform_frameworks_libs_systemui` still points at Lawnchair's fork.
