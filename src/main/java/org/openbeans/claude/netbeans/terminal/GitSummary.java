package org.openbeans.claude.netbeans.terminal;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.netbeans.libs.git.GitBranch;
import org.netbeans.libs.git.GitClient;
import org.netbeans.libs.git.GitException;
import org.netbeans.libs.git.GitRepository;
import org.netbeans.libs.git.GitStatus;
import org.netbeans.libs.git.SearchCriteria;
import org.netbeans.libs.git.progress.ProgressMonitor;

/** Branch and working-tree summary of a git repository, read through the NetBeans Git library. */
record GitSummary(String branch, int ahead, int behind, int changed, int untracked, int conflicted) {

    private static final Logger LOGGER = Logger.getLogger(GitSummary.class.getName());

    /** Summary of the repository containing {@code dir}, or null if it is not in one. Slow: call off the EDT. */
    static GitSummary query(File dir) {
        File root = repositoryRoot(dir);
        if (root == null) {
            return null;
        }
        GitClient client = null;
        try {
            client = GitRepository.getInstance(root).createClient();
            ProgressMonitor pm = new SilentMonitor();
            GitBranch active = client.getBranches(true, pm).values().stream()
                    .filter(GitBranch::isActive)
                    .findFirst()
                    .orElse(null);
            int ahead = 0;
            int behind = 0;
            GitBranch tracked = active != null ? active.getTrackedBranch() : null;
            if (tracked != null) {
                ahead = countCommits(client, tracked.getId(), active.getId(), pm);
                behind = countCommits(client, active.getId(), tracked.getId(), pm);
            }
            int changed = 0;
            int untracked = 0;
            int conflicted = 0;
            for (GitStatus status : client.getStatus(new File[] {root}, pm).values()) {
                if (status.getStatusIndexWC() == GitStatus.Status.STATUS_IGNORED) {
                    continue;
                }
                if (status.isConflict()) {
                    conflicted++;
                } else if (!status.isTracked()) {
                    untracked++;
                } else if (status.getStatusHeadWC() != GitStatus.Status.STATUS_NORMAL
                        || status.getStatusHeadIndex() != GitStatus.Status.STATUS_NORMAL) {
                    changed++;
                }
            }
            return new GitSummary(active != null ? active.getName() : null,
                    ahead, behind, changed, untracked, conflicted);
        } catch (GitException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Cannot read git status of " + root, ex);
            return null;
        } finally {
            if (client != null) {
                client.release();
            }
        }
    }

    /** Commits reachable from {@code to} but not from {@code from}. */
    private static int countCommits(GitClient client, String from, String to, ProgressMonitor pm)
            throws GitException {

        SearchCriteria criteria = new SearchCriteria();
        criteria.setRevisionFrom(from);
        criteria.setRevisionTo(to);
        criteria.setIncludeMerges(true);
        return client.log(criteria, pm).length;
    }

    private static File repositoryRoot(File dir) {
        for (File d = dir.getAbsoluteFile(); d != null; d = d.getParentFile()) {
            if (new File(d, ".git").exists()) {
                return d;
            }
        }
        return null;
    }

    /** One-line summary, e.g. {@code main, ahead 1, 3 changed, 2 untracked}. */
    String summary() {
        List<String> parts = new ArrayList<>();
        parts.add(branch != null && !GitBranch.NO_BRANCH.equals(branch) ? branch : "detached HEAD");
        if (ahead > 0) {
            parts.add("ahead " + ahead);
        }
        if (behind > 0) {
            parts.add("behind " + behind);
        }
        if (conflicted > 0) {
            parts.add(conflicted + " conflicted");
        }
        if (changed > 0) {
            parts.add(changed + " changed");
        }
        if (untracked > 0) {
            parts.add(untracked + " untracked");
        }
        if (changed == 0 && untracked == 0 && conflicted == 0) {
            parts.add("clean");
        }
        return String.join(", ", parts);
    }

    private static final class SilentMonitor extends ProgressMonitor {

        @Override
        public boolean isCanceled() {
            return false;
        }

        @Override
        public void started(String command) {
        }

        @Override
        public void finished() {
        }

        @Override
        public void preparationsFailed(String message) {
        }

        @Override
        public void notifyError(String message) {
        }

        @Override
        public void notifyWarning(String message) {
        }
    }
}
