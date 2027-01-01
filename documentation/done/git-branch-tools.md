# Git branch tools — done

Completed on 2027-01-01.

- Added local Git branch tools in the `git` toolset:
  - `git_branch_list` (read-only; included in plan-mode allowlist) lists local branches
    with the current branch marked `*`;
  - `git_branch_create` creates a branch at HEAD and switches to it by default
    (`checkout=false` to stay, `force=true` to overwrite);
  - `git_branch_switch` refuses dirty working trees unless `force=true` and reports an
    already-current branch as a no-op.
- `GitBranchToolsTest` covers creation, listing, dirty-tree refusal, forced switching and
  idempotent switching. `NaruPlanModeToolGateTest` updated with `git_branch_list`.
