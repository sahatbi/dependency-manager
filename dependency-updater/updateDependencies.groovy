#!/usr/bin/env groovy
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.nio.file.Files
import java.time.Instant

// Git, Maven and Groovy must be installed. Configure credentials separately.
class DependencyUpdater {
    static Map run(File cwd, File log, List args, boolean capture = false, List allowed = [0]) {
        List<String> command = args.collect { it.toString() }
        log.append('\n$ ' + command.join(' ') + '\n', 'UTF-8')
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd).redirectErrorStream(true)
        builder.environment().put('GIT_TERMINAL_PROMPT', '0')
        Process process = builder.start()
        StringBuilder output = new StringBuilder()
        process.inputStream.withReader('UTF-8') { reader ->
            log.withWriterAppend('UTF-8') { writer ->
                reader.eachLine { line ->
                    writer.write(line + '\n')
                    if (capture) output.append(line).append('\n')
                }
            }
        }
        int code = process.waitFor()
        if (!allowed.contains(code)) throw new IllegalStateException("${command[0]} ${command[1]} failed (exit ${code})")
        [code: code, output: output.toString().trim()]
    }

    static Map git(File cwd, File log, List args, boolean capture = false, List allowed = [0]) {
        run(cwd, log, ['git'] + args, capture, allowed)
    }

    static void mvn(File cwd, File log, List args) {
        run(cwd, log, ['mvn', '-B', '-Dstyle.color=never'] + args)
    }

    static String evaluate(File cwd, File log, String expression) {
        File output = Files.createTempFile(log.parentFile.toPath(), 'maven-eval-', '.txt').toFile()
        try {
            mvn(cwd, log, ['help:evaluate', '-q', "-Dexpression=${expression}", "-Doutput=${output.absolutePath}"])
            String value = output.getText('UTF-8').trim()
            if (!value || value.contains('null object or invalid expression')) {
                throw new IllegalStateException("Cannot evaluate ${expression}")
            }
            return value
        } finally {
            output.delete()
        }
    }

    static boolean refExists(File cwd, File log, String ref) {
        git(cwd, log, ['show-ref', '--verify', '--quiet', ref], false, [0, 1]).code == 0
    }

    static String required(Object value, String label) {
        if (!(value instanceof CharSequence) || !value.toString().trim()) {
            throw new IllegalArgumentException("${label} is required")
        }
        value.toString().trim()
    }

    static String coordinate(Map dependency) {
        String artifact = required(dependency.artifactId, 'artifactId')
        String result = dependency.groupId ? "${dependency.groupId}:${artifact}" : artifact
        if (!(result ==~ /[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+/)) {
            throw new IllegalArgumentException('Dependency requires groupId and artifactId')
        }
        result
    }

    static String nextVersion(String version) {
        if (version.endsWith('-SNAPSHOT')) return version
        def match = version =~ /^(\d+)\.(\d+)\.(\d+)$/
        if (!match.matches()) throw new IllegalArgumentException("Unsupported project version: ${version}")
        "${match[0][1]}.${new BigInteger(match[0][2]) + 1}.0-SNAPSHOT"
    }

    static Map processRepository(Map group, Object repo, File workRoot, File logDir) {
        String id = UUID.randomUUID().toString()
        Map result = [repository: null, branch: null, status: 'FAILED', startedAt: Instant.now().toString()]
        File log = new File(logDir, "${id}.log")
        try {
            String url = repositoryUrl(repo)
            result.repository = url
            String name = repositoryName(url)
            log = new File(logDir, "${name}-${id}.log")

            String branch = required(group.branchName ?: group['branch-name'], 'Branch name')
            String commitMessage = required(group.commitMessage ?: group['commit-text'], 'Commit message')
            result.branch = branch
            validateBranch(workRoot, log, branch)
            Map settings = readDependencySettings(group)

            File cwd = cloneOrRefreshRepository(workRoot, log, url, name, id)
            checkoutTargetBranch(cwd, log, branch, id)
            updateMavenDependencies(cwd, log, settings)
            updateProjectVersion(cwd, log, result)
            testAndCleanProject(cwd, log)
            commitAndPushChanges(cwd, log, branch, commitMessage, result)
        } catch (Exception error) {
            result.message = error.message ?: error.class.simpleName
            log.append("\nFAILED: ${result.message}\n", 'UTF-8')
        } finally {
            result.log = log.absolutePath
            result.finishedAt = Instant.now().toString()
        }
        result
    }

    static String repositoryUrl(Object repo) {
        String url = required(repo instanceof Map ? repo.path : repo, 'Repository URL')
        if (url.startsWith('-') || url ==~ /(?i)https?:\/\/[^\/]*@.*/) {
            throw new IllegalArgumentException('Invalid repository URL or embedded HTTP credentials')
        }
        url
    }

    static String repositoryName(String url) {
        String name = url.replaceAll(/\/+$/, '').tokenize('/').last().replaceFirst(/\.git$/, '')
        if (!(name ==~ /[A-Za-z0-9][A-Za-z0-9._-]*/)) {
            throw new IllegalArgumentException('Cannot derive a safe repository directory name')
        }
        name
    }

    static void validateBranch(File workRoot, File log, String branch) {
        if (branch.startsWith('-') || (branch in ['release', 'HEAD'])) {
            throw new IllegalArgumentException('Choose an update branch other than release or HEAD')
        }
        git(workRoot, log, ['check-ref-format', "refs/heads/${branch}"])
    }

    static Map readDependencySettings(Map group) {
        Map parent = group.parent instanceof Map ? group.parent : [:]
        Object requestedParent = parent.version ?: group.parentVersion
        String parentVersion = requestedParent == null ? null : required(requestedParent, 'Parent version')
        String parentCoordinate = parent.artifactId ? coordinate(parent) : null
        List dependencies = group.dependencies == null ? [] : group.dependencies
        List targets = dependencies.collect { dependency ->
            if (!(dependency instanceof Map)) throw new IllegalArgumentException('Invalid dependency entry')
            [coordinate: coordinate(dependency), version: required(dependency.version, 'Dependency version')]
        }
        [parentVersion: parentVersion, parentCoordinate: parentCoordinate, targets: targets]
    }

    static File cloneOrRefreshRepository(File workRoot, File log, String url, String name, String id) {
        File cwd = new File(workRoot, name)
        if (cwd.exists()) {
            if (!cwd.isDirectory() || cwd.canonicalFile.parentFile != workRoot.canonicalFile) {
                throw new IllegalStateException('Unsafe existing repository directory')
            }
            String top = git(cwd, log, ['rev-parse', '--show-toplevel'], true).output
            if (new File(top).canonicalFile != cwd.canonicalFile) {
                throw new IllegalStateException('Existing directory is not a repository root')
            }
            String origin = git(cwd, log, ['remote', 'get-url', 'origin'], true).output
            if (origin != url) throw new IllegalStateException('Existing repository origin does not match configuration')
            git(cwd, log, ['stash', 'push', '--include-untracked', '-m', "dependency-updater ${id}"])
            git(cwd, log, ['fetch', '--prune', 'origin'])
        } else {
            git(workRoot, log, ['clone', '--', url, cwd.absolutePath])
        }
        cwd
    }

    static void checkoutTargetBranch(File cwd, File log, String branch, String id) {
        String current = git(cwd, log, ['branch', '--show-current'], true).output
        String remoteRef = "refs/remotes/origin/${branch}"
        String localRef = "refs/heads/${branch}"
        if (refExists(cwd, log, remoteRef)) {
            if (current != branch) {
                if (refExists(cwd, log, localRef)) git(cwd, log, ['checkout', branch])
                else git(cwd, log, ['checkout', '-b', branch, remoteRef])
            }
            // Save local-only commits before the requested hard reset.
            if (git(cwd, log, ['merge-base', '--is-ancestor', 'HEAD', remoteRef], false, [0, 1]).code == 1) {
                git(cwd, log, ['update-ref', "refs/dependency-updater/backups/${id}", 'HEAD'])
            }
            git(cwd, log, ['reset', '--hard', remoteRef])
        } else if (current != branch) {
            if (refExists(cwd, log, 'refs/heads/release')) {
                git(cwd, log, ['checkout', 'release'])
            } else {
                git(cwd, log, ['checkout', '-b', 'release', 'origin/release'])
            }
            git(cwd, log, ['pull', '--rebase', 'origin', 'release'])
            if (refExists(cwd, log, localRef)) git(cwd, log, ['checkout', branch])
            else git(cwd, log, ['checkout', '-b', branch])
        }
    }

    static void updateMavenDependencies(File cwd, File log, Map settings) {
        String parentVersion = settings.parentVersion
        String parentCoordinate = settings.parentCoordinate
        List targets = settings.targets
        if (!new File(cwd, 'pom.xml').isFile()) throw new IllegalStateException('Root pom.xml not found')
        if (parentVersion) {
            if (parentCoordinate) {
                String actual = evaluate(cwd, log, 'project.parent.groupId') + ':' + evaluate(cwd, log, 'project.parent.artifactId')
                if (actual != parentCoordinate) throw new IllegalStateException('Configured parent does not match POM parent')
            }
            mvn(cwd, log, ['versions:update-parent', "-DparentVersion=[${parentVersion}]",
                           '-DallowDowngrade=true', "-DallowSnapshots=${parentVersion.endsWith('-SNAPSHOT')}",
                           '-DgenerateBackupPoms=false'])
            if (evaluate(cwd, log, 'project.parent.version') != parentVersion) {
                throw new IllegalStateException('Maven did not reach the configured parent version')
            }
        }
        targets.each { target ->
            mvn(cwd, log, ['versions:use-dep-version', "-Dincludes=${target.coordinate}",
                           "-DdepVersion=${target.version}", "-DallowSnapshots=${target.version.endsWith('-SNAPSHOT')}",
                           '-DgenerateBackupPoms=false'])
        }
    }

    static void updateProjectVersion(File cwd, File log, Map result) {
        String oldVersion = evaluate(cwd, log, 'project.version')
        String newVersion = nextVersion(oldVersion)
        result.oldVersion = oldVersion
        result.newVersion = newVersion
        if (oldVersion != newVersion) {
            mvn(cwd, log, ['versions:set', "-DnewVersion=${newVersion}", '-DgenerateBackupPoms=false'])
        }
    }

    static void testAndCleanProject(File cwd, File log) {
        mvn(cwd, log, ['clean', 'test'])
        mvn(cwd, log, ['clean'])
    }

    static void commitAndPushChanges(File cwd, File log, String branch, String commitMessage, Map result) {
        git(cwd, log, ['add', '-A'])
        if (git(cwd, log, ['diff', '--cached', '--quiet'], false, [0, 1]).code == 0) {
            result.status = 'SKIPPED'
            result.message = 'No staged changes'
        } else {
            git(cwd, log, ['commit', '-m', commitMessage])
            result.commitSha = git(cwd, log, ['rev-parse', 'HEAD'], true).output
            git(cwd, log, ['push', '-u', 'origin', branch])
            result.status = 'SUCCESS'
            result.message = 'Committed and pushed'
        }
    }

    static int execute(File scriptDir) {
        Object plan = new JsonSlurper().parse(new File(scriptDir, 'update-plan.json'))
        Object groups = plan instanceof List ? plan : (plan instanceof Map ? plan.groups : null)
        if (!(groups instanceof List)) throw new IllegalArgumentException('Configuration must contain a groups array')
        groups.each { group ->
            if (!(group instanceof Map) || !((group.repositories ?: group.repos ?: []) instanceof List)) {
                throw new IllegalArgumentException('Each group must contain a repository list')
            }
        }
        String envRoot = System.getenv('WORK_ROOT')
        File root = (envRoot ? new File(envRoot) : new File(scriptDir, '../work')).canonicalFile
        if (root.parentFile == null) throw new IllegalArgumentException('WORK_ROOT cannot be a filesystem root')
        File logDir = new File(root.parentFile, 'logs').canonicalFile
        if (root == logDir || !((root.isDirectory() || root.mkdirs()) && (logDir.isDirectory() || logDir.mkdirs()))) {
            throw new IllegalStateException('Cannot create separate work and log directories')
        }

        List results = []
        groups.each { group ->
            (group.repositories ?: group.repos ?: []).each { repo ->
                Map result = processRepository(group, repo, root, logDir)
                results.add(result)
                println "${result.status}: ${result.repository ?: '(invalid repository)'} — ${result.message}"
            }
        }
        File status = new File(logDir, 'status.json')
        status.setText(JsonOutput.prettyPrint(JsonOutput.toJson(results)) + '\n', 'UTF-8')
        println "\nSummary: ${results.size()} total, " +
                "${results.count { it.status == 'SUCCESS' }} succeeded, " +
                "${results.count { it.status == 'SKIPPED' }} skipped, " +
                "${results.count { it.status == 'FAILED' }} failed"
        results.each { println "${it.status}: ${it.repository ?: '(invalid repository)'} — ${it.message}" }
        println "Status: ${status.absolutePath}"
        results.any { it.status == 'FAILED' } ? 1 : 0
    }
}

try {
    File scriptSource = new File(getClass().protectionDomain.codeSource.location.toURI())
    File scriptDir = scriptSource.isDirectory() ? scriptSource : scriptSource.parentFile
    System.exit(DependencyUpdater.execute(scriptDir))
} catch (Exception error) {
    System.err.println("Dependency updater failed: ${error.message}")
    System.exit(1)
}
