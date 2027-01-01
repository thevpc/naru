# Git staging tool — done

Completed on 2027-01-01.

- Added `git_stage` in the `git` toolset:
  - stages additions, modifications and deletions for a path/pathspec (default `.`);
  - optional `update=true` restricts staging to tracked files;
  - returns the staged added/changed/removed sets and any remaining uncommitted changes;
  - wears `dev`, `git`, `write` tags and stays out of plan mode.
- Added `GitStageToolTest` verifying added/modified/deleted files are staged correctly.
