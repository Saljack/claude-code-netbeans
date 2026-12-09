package org.openbeans.claude.netbeans.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.openbeans.claude.netbeans.tools.params.CloseAllDiffTabsParams;
import org.openbeans.claude.netbeans.tools.params.CloseAllDiffTabsResult;
import org.openbeans.claude.netbeans.tools.params.Content;
import org.openide.windows.TopComponent;

public class CloseAllDiffTabs implements Tool<CloseAllDiffTabsParams, CloseAllDiffTabsResult> {

    private static final Logger LOGGER = Logger.getLogger(CloseAllDiffTabs.class.getName());

    @Override
    public String getName() {
        return "closeAllDiffTabs";
    }

    @Override
    public String getDescription() {
        return "Close all diff viewer tabs";
    }

    @Override
    public Class<CloseAllDiffTabsParams> getParameterClass() {
        return CloseAllDiffTabsParams.class;
    }

    /* package protected */ int closeAllDiffTabs() {
        Set<String> tracked = DiffTabTracker.trackedTabNames();
        if (tracked.isEmpty()) {
            return 0;
        }

        int closedCount = 0;
        // Close only the diff tabs this plugin opened. Matching by name
        // heuristics ("diff", " - ", ...) also hit IDE windows such as
        // the Navigator, whose title is "<file> - Navigator".
        for (TopComponent tc : TopComponent.getRegistry().getOpened()) {
            String displayName = tc.getDisplayName();
            if (displayName == null || !tracked.contains(displayName)) {
                continue;
            }
            try {
                tc.close();
                closedCount++;
                LOGGER.log(Level.FINE, "Closed diff tab: {0}", displayName);
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Failed to close diff tab: " + displayName, e);
            }
        }

        return closedCount;
    }

    @Override
    public CloseAllDiffTabsResult run(CloseAllDiffTabsParams params) {
        int count = this.closeAllDiffTabs();

        // Create the content array with the status message
        List<Content> contentList = new ArrayList<>();
        Content content = new Content("text", "CLOSED_" + count + "_DIFF_TABS");
        contentList.add(content);

        return new CloseAllDiffTabsResult(contentList);
    }

}
