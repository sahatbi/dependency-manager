# Dependency Manager

A configuration-driven Groovy utility for updating Maven dependencies and parent POMs across multiple Git repositories, including Java-based AWS Lambda projects.

The current version is a standalone updater: it reads a JSON update plan, updates each repository, runs tests, and commits and pushes successful changes. Each repository is processed independently. No database or AI service is required.

> **Development status:** Initial implementation. End-to-end testing against representative Maven repositories is still required. AI diagnosis and repair are not implemented yet.

## Project structure

```text
dependency-manager/
├── README.md
├── .gitignore
└── dependency-updater/
    ├── updateDependencies.groovy   # Standalone update runner
    ├── update-plan.json            # JSON configuration
    ├── repairWorkflow.groovy       # Reserved for future repair workflow
    ├── agents/
    │   ├── diagnostician.md        # Placeholder
    │   ├── fixer.md                # Placeholder
    │   └── reviewer.md             # Placeholder
    ├── schemas/
    │   └── diagnosis.json          # Placeholder
    └── reports/
        └── .gitkeep                # Reserved for future reports
```

The current runner creates `work/` and `logs/` at the repository root by default. Both are ignored by Git.

## Quick start

### Prerequisites

- Java/JDK compatible with Groovy, Maven, and the target projects
- Groovy CLI (including its JSON support)
- Apache Maven, with access to the required parent POMs and dependency artifacts
- Git with read and push access to the target repositories
- Configured Git commit identity, authentication, and Maven repository credentials

Verify your local tools:

```bash
java -version
groovy --version
mvn -version
git --version
```

### Clone the project

```bash
git clone -b develop https://github.com/sahatbi/dependency-manager.git
cd dependency-manager
```

### Configure and run

Edit `dependency-updater/update-plan.json` using the example below. The committed plan intentionally contains an empty `groups` array.

> **Warning:** The runner is not a dry run. It can reset local branches and automatically push commits to configured remote repositories after tests pass. Start with a disposable test repository and use a dedicated work directory.

From the project root:

```bash
groovy dependency-updater/updateDependencies.groovy
```

Optionally set a custom location for repository clones (POSIX shell):

```bash
WORK_ROOT=/opt/dependency-manager/work groovy dependency-updater/updateDependencies.groovy
```

The plan is resolved relative to the script, not the current working directory.

## Configuration

Each group defines a target branch, a commit message, optional Maven updates, and repositories that share those settings.

Example (illustrative values only):

```json
{
  "groups": [
    {
      "branchName": "chore/update-dependencies",
      "commitMessage": "chore: update Maven dependencies",
      "parent": {
        "groupId": "com.example",
        "artifactId": "lambda-parent",
        "version": "2.0.0"
      },
      "dependencies": [
        {
          "groupId": "com.example",
          "artifactId": "shared-library",
          "version": "3.1.0"
        }
      ],
      "repositories": [
        "https://git.example.com/team/example-lambda-a.git",
        "https://git.example.com/team/example-lambda-b.git"
      ]
    }
  ]
}
```

| Field | Required | Description |
| --- | --- | --- |
| `groups` | Yes (unless using a top-level array) | Update groups, processed in order |
| `branchName` | Yes | Target Git branch; `release` and `HEAD` are rejected |
| `commitMessage` | Yes | Message for commits containing changes |
| `parent.version` | No | Target parent POM version |
| `parent.groupId`, `parent.artifactId` | No | Optional expected parent coordinates; checked when the artifact ID is supplied |
| `dependencies` | No | List of dependency coordinates and exact requested versions |
| `repositories` | Yes, for a group to do work | Repository URLs; an empty or omitted list processes nothing |

Each dependency entry needs `groupId`, `artifactId`, and `version`. Alternatively, the combined `groupId:artifactId` coordinate can be supplied as `artifactId` without `groupId`.

The runner also accepts legacy configurations: a top-level array, `branch-name`, `commit-text`, `parentVersion`, and `repos`. Repository entries may be URL strings or objects with a `path` field.

Do not commit private repository URLs or internal dependency coordinates to a public repository. Keep real configuration local or manage it through an appropriate private configuration store. Use Git credential helpers or SSH and Maven settings for authentication; do not embed credentials in URLs.

## Execution workflow

```mermaid
flowchart TD
    A["Load update-plan.json"] --> B{"Next repository?"}
    B -->|Yes| C["Clone or stash and fetch"]
    C --> D["Checkout target branch"]
    D --> E["Update Maven parent and dependencies"]
    E --> F["Update project version"]
    F --> G["Run mvn clean test"]
    G -->|Pass| H["Run mvn clean"]
    H --> I["Stage changes"]
    I --> J{"Staged changes?"}
    J -->|Yes| K["Commit and push"]
    J -->|No| L["Record SKIPPED"]
    K -->|Success| M["Record SUCCESS"]
    G -->|Fail| N["Record FAILED"]
    C -.->|Error| N
    D -.->|Error| N
    E -.->|Error| N
    F -.->|Error| N
    H -.->|Error| N
    I -.->|Error| N
    K -.->|Error| N
    L --> B
    M --> B
    N --> B
    B -->|No| O["Write status.json and print summary"]
```

### Repository processing

1. **Clone or refresh.** Derive a local directory name from the repository URL. Clone missing repositories. For existing repositories, validate the directory and origin URL, stash tracked and untracked changes, then fetch and prune remote references.
2. **Checkout the target branch.** If the target exists remotely, check it out and reset it to the remote reference. Before resetting, save a backup reference if the branch contains local-only commits. If the remote target does not exist and the current branch is not already the target, checkout `release`, pull with rebase, and checkout or create the local target branch. Existing local target branches are not rebased onto release by this step.
3. **Update dependencies.** Invoke `versions:update-parent` when a parent version is configured, then `versions:use-dep-version` for each dependency. Maven backup POM generation is disabled. The resulting parent version is explicitly checked.
4. **Update the project version.** Read `project.version` using Maven Help Plugin. Increment the minor component and reset the patch to zero for a numeric release version, using a SNAPSHOT suffix. Already-SNAPSHOT versions remain unchanged.
5. **Test and clean.** Run `mvn clean test`, followed by `mvn clean` only if tests succeed.
6. **Commit and push.** Stage all changes with `git add -A`. If changes are staged, commit with the configured message and push the target branch normally (no force-push). Otherwise, mark the repository as skipped.
7. **Record the result.** Capture repository errors and continue processing the remaining repositories.

### Main methods

| Method | Responsibility |
| --- | --- |
| `execute()` | Load configuration, prepare directories, loop through groups and write the summary |
| `processRepository()` | Orchestrate one repository update, record errors and execution result |
| `readDependencySettings()` | Normalize parent and dependency configuration |
| `cloneOrRefreshRepository()` | Clone or validate, stash and fetch |
| `checkoutTargetBranch()` | Synchronize or create the target branch |
| `updateMavenDependencies()` | Apply configured Maven parent and dependency versions |
| `updateProjectVersion()` | Evaluate and update the project version |
| `testAndCleanProject()` | Run Maven tests and cleanup |
| `commitAndPushChanges()` | Stage, commit and push changes if needed |

### Version policy

| Current version | Updated version |
| --- | --- |
| `1.2.3` | `1.3.0-SNAPSHOT` |
| `2.5.7` | `2.6.0-SNAPSHOT` |
| `1.3.0-SNAPSHOT` | Unchanged |
| `1.2.3-RC1` | Unsupported (repository fails) |

Non-SNAPSHOT versions must match the numeric `major.minor.patch` format.

## Logs and results

| Setting | Location |
| --- | --- |
| Configuration | `dependency-updater/update-plan.json` |
| Default work directory | `../work`, relative to the script |
| Work directory override | `WORK_ROOT` environment variable |
| Logs directory | `logs/`, next to the work directory |
| Per-repository log | `<repository-name>-<uuid>.log` |
| Latest run results | `logs/status.json` |

Logs capture commands and their output. Each run writes a JSON array containing one result per repository to `status.json`, replacing the previous status file. Logs remain separate, with unique names.

| Status | Meaning |
| --- | --- |
| `SUCCESS` | Changes committed and pushed successfully |
| `SKIPPED` | No staged changes |
| `FAILED` | A repository operation failed |

A result contains the repository URL, target branch, status, timestamps, log path, and message. Project versions and commit SHA are included when those steps are reached.

Exit codes:

- `0`: No repositories failed (including an empty plan or skipped repositories).
- `1`: At least one repository failed, or a fatal configuration/setup error occurred.

## Operational safeguards and limitations

- Use dedicated clones. Existing local changes are stashed, not automatically reapplied. Locally divergent target commits are preserved under `refs/dependency-updater/backups/<uuid>` before a hard reset.
- The script requires a root `pom.xml` and a compatible `release` branch when starting a new target branch.
- Repositories with the same final URL component share a local directory name; mismatched origins are rejected.
- The script stages **all** changed files, not only POMs. Review the behavior on a test repository before production use.
- Failed updates may leave changes, a local commit, or an unfinished rebase in the work directory; automatic rollback and retry are not implemented.
- Dependency targets are passed to Maven; individual updated dependency versions are not independently verified after the plugin runs.
- Process one run at a time for a given work directory. There is no locking, concurrency control, or persistent execution history.
- Logs and result files may contain sensitive project information. The default generated directories are ignored by Git; custom paths should be protected separately.

## Roadmap

The current goal is a reliable, locally runnable JSON-only updater. Future enhancements:

- Automated tests using isolated Git repositories and representative Maven projects
- Dry-run mode and explicit push control
- Configuration validation, dependency verification, and safer recovery after failures
- Optional AI repair workflow: diagnostician, fixer, reviewer
- Persistent execution history and repository inventory using SQLite, if needed

The repair workflow, agent instructions, and diagnosis schema are currently placeholders and are not invoked by the standalone updater.
