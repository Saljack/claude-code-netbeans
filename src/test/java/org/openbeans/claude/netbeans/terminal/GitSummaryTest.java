package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.StoredConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitSummaryTest {

    @TempDir
    Path temp;

    @Test
    void summarizesBranchTrackingAndWorkingTree() throws Exception {
        // given
        Path origin = temp.resolve("origin");
        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            Files.writeString(origin.resolve("a.txt"), "a");
            git.add().addFilepattern("a.txt").call();
            git.commit().setMessage("first").setSign(false).call();
        }
        Path clone = temp.resolve("clone");
        try (Git git = Git.cloneRepository().setURI(origin.toUri().toString()).setDirectory(clone.toFile()).call()) {
            Files.writeString(clone.resolve("b.txt"), "b");
            git.add().addFilepattern("b.txt").call();
            git.commit().setMessage("local 1").setSign(false).call();
            Files.writeString(clone.resolve("c.txt"), "c");
            git.add().addFilepattern("c.txt").call();
            git.commit().setMessage("local 2").setSign(false).call();
            StoredConfig config = git.getRepository().getConfig();
            config.setBoolean("commit", null, "gpgsign", false);
            config.save();
        }
        try (Git git = Git.open(origin.toFile())) {
            Files.writeString(origin.resolve("d.txt"), "d");
            git.add().addFilepattern("d.txt").call();
            git.commit().setMessage("remote").setSign(false).call();
        }
        try (Git git = Git.open(clone.toFile())) {
            git.fetch().call();
        }
        Files.writeString(clone.resolve("a.txt"), "changed");
        Files.writeString(clone.resolve("new.txt"), "new");
        Files.createDirectories(clone.resolve("sub"));

        // when
        GitSummary summary = GitSummary.query(clone.resolve("sub").toFile());

        // then
        assertEquals(new GitSummary("main", 2, 1, 1, 1, 0), summary);
        assertEquals("main, ahead 2, behind 1, 1 changed, 1 untracked", summary.summary());
    }

    @Test
    void returnsNullOutsideRepository() {
        // when
        GitSummary summary = GitSummary.query(temp.toFile());

        // then
        assertNull(summary);
    }

    @Test
    void reportsCleanTree() {
        // given
        GitSummary summary = new GitSummary("main", 0, 0, 0, 0, 0);

        // when
        String text = summary.summary();

        // then
        assertEquals("main, clean", text);
    }
}
