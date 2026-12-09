package org.openbeans.claude.netbeans;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.WriteCallback;
import org.netbeans.api.project.Project;
import org.netbeans.api.project.ProjectUtils;
import org.openide.cookies.EditorCookie;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.loaders.DataObject;
import org.openide.nodes.Node;
import org.openide.util.Mutex;
import org.openide.windows.TopComponent;

import javax.swing.text.Document;
import javax.swing.text.JTextComponent;
import javax.swing.text.StyledDocument;
import javax.swing.event.CaretEvent;
import javax.swing.event.CaretListener;
import org.openide.text.NbDocument;
import java.io.File;
import java.io.InputStream;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import org.netbeans.api.project.ui.OpenProjects;
import java.io.IOException;
import org.openbeans.claude.netbeans.tools.AsyncHandler;
import org.openbeans.claude.netbeans.tools.AsyncResponse;
import org.openbeans.claude.netbeans.tools.CheckDocumentDirty;
import org.openbeans.claude.netbeans.tools.CloseAllDiffTabs;
import org.openbeans.claude.netbeans.tools.CloseTab;
import org.openbeans.claude.netbeans.tools.DiffTabTracker;
import org.openbeans.claude.netbeans.tools.GetCurrentSelection;
import org.openbeans.claude.netbeans.tools.GetDiagnostics;
import org.openbeans.claude.netbeans.tools.GetOpenEditors;
import org.openbeans.claude.netbeans.tools.GetWorkspaceFolders;
import org.openbeans.claude.netbeans.tools.OpenDiff;
import org.openbeans.claude.netbeans.tools.OpenFile;
import org.openbeans.claude.netbeans.tools.SaveDocument;
import org.openbeans.claude.netbeans.tools.params.Content;
import org.openbeans.claude.netbeans.tools.params.OpenDiffResult;

/**
 * Handles Model Context Protocol messages and provides NetBeans IDE capabilities
 * to Claude Code through MCP primitives (Tools, Resources, Prompts).
 */
public class NetBeansMCPHandler {


    private static final Logger LOGGER = Logger.getLogger(NetBeansMCPHandler.class.getName());

    /**
     * Shared callback for async WebSocket sends. Send sites use this so a stuck
     * peer cannot block the calling thread (notably the EDT from caret listeners).
     */
    static final WriteCallback LOG_ON_FAILURE = new WriteCallback() {
        @Override
        public void writeFailed(Throwable cause) {
            LOGGER.log(Level.WARNING, "WebSocket send failed", cause);
        }
    };

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MCPResponseBuilder responseBuilder;
    /**
     * All currently-connected Claude Code sessions. Each terminal tab
     * opens its own WebSocket, so we hold every live one here:
     * notifications (selection_changed, ...) are broadcast to every
     * session, and async tool responses are routed back to arethe specific
     * session that originated the request.
     */
    private final Set<Session> webSocketSessions = ConcurrentHashMap.newKeySet();

    // Selection tracking
    private final Map<JTextComponent, CaretListener> selectionListeners = new WeakHashMap<>();
    private PropertyChangeListener topComponentListener;
    private PropertyChangeListener diffTabListener;
    private JTextComponent currentTextComponent;

    private final CheckDocumentDirty checkDocumentDirtyTool;
    private final CloseAllDiffTabs closeAllDiffTabsTool;
    private final CloseTab closeTabTool;
    private final GetCurrentSelection getCurrentSelectionTool;
    private final GetDiagnostics getDiagnosticsTool;
    private final GetOpenEditors getOpenEditorsTool;
    private final GetWorkspaceFolders getWorkspaceFoldersTool;
    private final OpenDiff openDiffTool;
    private final OpenFile openFileTool;
    private final SaveDocument saveDocument;

    public NetBeansMCPHandler() {
        this.responseBuilder = new MCPResponseBuilder(objectMapper);
        this.checkDocumentDirtyTool = new CheckDocumentDirty();
        this.closeAllDiffTabsTool = new CloseAllDiffTabs();
        this.closeTabTool = new CloseTab();
        this.getCurrentSelectionTool = new GetCurrentSelection();
        this.getDiagnosticsTool = new GetDiagnostics();
        this.getOpenEditorsTool = new GetOpenEditors();
        this.getWorkspaceFoldersTool = new GetWorkspaceFolders();
        this.openDiffTool = new OpenDiff();
        this.openFileTool = new OpenFile();
        this.saveDocument = new SaveDocument();
    }

    /**
     * Handles incoming MCP messages and routes them to appropriate handlers.
     *
     * @param message the JSON-RPC message
     * @return response JSON string, or null if no response needed
     */
    public String handleMessage(JsonNode message, Session session) {
        try {
            String method = message.get("method").asText();
            JsonNode params = message.get("params");
            // A message without an "id" field is a JSON-RPC notification: we
            // MUST NOT send any response back, even an error. Track this so the
            // default branch can short-circuit on unknown notifications.
            boolean isNotification = !message.has("id") || message.get("id").isNull();
            Integer id = isNotification ? null : message.get("id").asInt();

            LOGGER.log(Level.FINE, "Processing MCP method: {0}", method);

            ObjectNode response = responseBuilder.objectNode();
            response.put("jsonrpc", "2.0");
            if (id != null) {
                response.put("id", id);
            }

            switch (method) {
                case "initialize":
                    response.set("result", handleInitialize(params));
                    return objectMapper.writeValueAsString(response);

                case "notifications/initialized":
                case "notifications/cancelled":
                case "ide_connected":
                    // Claude-side notifications; nothing to do, never respond.
                    return null;

                case "tools/list":
                    response.set("result", handleToolsList());
                    break;

                case "tools/call":
                    JsonNode toolResult = handleToolsCall(params, id, session);
                    if (toolResult == null) {
                        // Async tool - no immediate response
                        return null;
                    }
                    response.set("result", toolResult);
                    break;

                case "resources/list":
                    response.set("result", handleResourcesList());
                    break;

                case "resources/read":
                    response.set("result", handleResourcesRead(params));
                    break;

                case "prompts/list":
                    response.set("result", handlePromptsList());
                    break;

                default:
                    if (isNotification) {
                        LOGGER.log(Level.FINE, "Ignoring unknown notification: {0}", method);
                        return null;
                    }
                    LOGGER.log(Level.WARNING, "Unknown MCP method: {0}", method);
                    return responseBuilder.createErrorResponse(id, -32601, "Method not found", method);
            }

            return objectMapper.writeValueAsString(response);

        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Error handling MCP message", e);
            return responseBuilder.createErrorResponse(null, -32603, "Internal error", e.getMessage());
        }
    }

    /**
     * Handles MCP initialize request.
     */
    private JsonNode handleInitialize(JsonNode params) {
        ObjectNode result = responseBuilder.objectNode();
        // Echo the client's requested protocol version when present, falling back to a known-good default.
        String protocolVersion = (params != null && params.hasNonNull("protocolVersion"))
                ? params.get("protocolVersion").asText() : "2024-11-05";
        result.put("protocolVersion", protocolVersion);

        ObjectNode capabilities = responseBuilder.objectNode();

        ObjectNode toolsCapability = responseBuilder.objectNode();
        toolsCapability.put("listChanged", true);
        capabilities.set("tools", toolsCapability);

        ObjectNode resourcesCapability = responseBuilder.objectNode();
        resourcesCapability.put("subscribe", true);
        resourcesCapability.put("listChanged", true);
        capabilities.set("resources", resourcesCapability);

        ObjectNode promptsCapability = responseBuilder.objectNode();
        promptsCapability.put("listChanged", true);
        capabilities.set("prompts", promptsCapability);

        result.set("capabilities", capabilities);

        ObjectNode serverInfo = responseBuilder.objectNode();
        serverInfo.put("name", "netbeans-mcp-server");
        serverInfo.put("version", "1.0.0");
        result.set("serverInfo", serverInfo);

        return result;
    }

    /**
     * Sends the notifications/initialized notification after successful initialization.
     */
    // sendInitializedNotification() removed: per MCP spec the client
    // sends notifications/initialized to the server, not the other way
    // around. Receiving that notification is handled in handleMessage().

    /**
     * Lists available tools (executable functions).
     */
    private JsonNode handleToolsList() {
        ArrayNode tools = responseBuilder.arrayNode();

        // Core Claude Code tools - names/descriptions in code, schemas from JSON
        tools.add(createToolDefinition("openFile", "Opens a file in the editor", "OpenFileParams"));
        tools.add(createToolDefinition("getWorkspaceFolders", "Get list of workspace folders (open projects)", "getWorkspaceFolders"));
        tools.add(createToolDefinition("getOpenEditors", "Get list of currently open editor tabs", "getOpenEditors"));
        tools.add(createToolDefinition("getCurrentSelection", "Get the current text selection in the active editor", "getCurrentSelection"));
        tools.add(createToolDefinition("close_tab", "Close an open editor tab", "CloseTabParams"));
        tools.add(createToolDefinition("getDiagnostics", "Get diagnostic information (errors, warnings) for files", "GetDiagnosticsParams"));
        tools.add(createToolDefinition("checkDocumentDirty", "Check if a document has unsaved changes", "CheckDocumentDirtyParams"));
        tools.add(createToolDefinition("saveDocument", "Save a document to disk", "SaveDocumentParams"));
        tools.add(createToolDefinition("closeAllDiffTabs", "Close all diff viewer tabs", "CloseAllDiffTabsParams"));
        tools.add(createToolDefinition("openDiff", "Open a git diff for the file", "OpenDiffParams"));

        ObjectNode result = responseBuilder.objectNode();
        result.set("tools", tools);
        return result;
    }

    /**
     * Handles tool call requests.
     * @param params Tool call parameters
     * @param requestId Request ID for async response handling
     * @return JsonNode result for sync tools, null for async tools
     */
    private JsonNode handleToolsCall(JsonNode params, Integer requestId, Session originSession) {
        String toolName = params.get("name").asText();
        JsonNode arguments = params.get("arguments");

        try {
            // Tools read/modify editor, window and document state through Swing/Window-System
            // APIs that are only safe on the AWT event thread. Running them on the WebSocket
            // worker thread can deadlock against IDE UI operations (e.g. opening a MultiView
            // editor), so dispatch every tool call on the event thread.
            Object result = Mutex.EVENT.readAccess((Mutex.Action<Object>) () -> {
                try {
                    return dispatchTool(toolName, arguments);
                } catch (RuntimeException re) {
                    throw re;
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            });

            // Check if result is async
            if (result instanceof AsyncResponse) {
                AsyncResponse asyncResponse = (AsyncResponse) result;
                // Capture the originating session so the response goes to
                // the tab that asked for it, even after other tabs connect
                // and overwrite the shared-handler state.
                final Session responseSession = originSession;
                asyncResponse.setHandler(new AsyncHandler() {
                    @Override
                    public void sendResponse(Object finalResult) {
                        sendAsyncToolResponse(requestId, finalResult, responseSession);
                    }
                });
                return null; // No immediate response
            }

            // Sync response
            return responseBuilder.createToolResponse(result);

        } catch (Exception e) {
            // Mutex.Action wraps checked tool exceptions in IllegalStateException; unwrap for the message.
            Throwable cause = (e instanceof IllegalStateException && e.getCause() != null) ? e.getCause() : e;
            LOGGER.log(Level.SEVERE, "Error executing tool: " + toolName, cause);

            return responseBuilder.createToolResponse("Error: " + cause.getMessage());
        }
    }

    /**
     * Dispatches a tool call to its implementation. Must run on the AWT event thread
     * (see {@link #handleToolsCall}); the tools access Swing/editor/window state.
     */
    private Object dispatchTool(String toolName, JsonNode arguments) throws Exception {
        switch (toolName) {
            // Core Claude Code tools
            case "openFile":
                return this.openFileTool.run(this.openFileTool.parseArguments(arguments));
            case "getWorkspaceFolders":
                return this.getWorkspaceFoldersTool.run(this.getWorkspaceFoldersTool.parseArguments(arguments));
            case "getOpenEditors":
                return this.getOpenEditorsTool.run(this.getOpenEditorsTool.parseArguments(arguments));
            case "getCurrentSelection":
                return this.getCurrentSelectionTool.run(this.getCurrentSelectionTool.parseArguments(arguments));
            case "close_tab":
                return this.closeTabTool.run(this.closeTabTool.parseArguments(arguments));
            case "getDiagnostics":
                return this.getDiagnosticsTool.run(this.getDiagnosticsTool.parseArguments(arguments));
            case "checkDocumentDirty":
                return this.checkDocumentDirtyTool.run(this.checkDocumentDirtyTool.parseArguments(arguments));
            case "saveDocument":
                return this.saveDocument.run(this.saveDocument.parseArguments(arguments));
            case "closeAllDiffTabs":
                return this.closeAllDiffTabsTool.run(this.closeAllDiffTabsTool.parseArguments(arguments));
            case "openDiff":
                return this.openDiffTool.run(this.openDiffTool.parseArguments(arguments));
            default:
                throw new IllegalArgumentException("Unknown tool: " + toolName);
        }
    }

    /**
     * Sends an async tool response via WebSocket.
     * @param requestId The original request ID
     * @param result The tool result to send
     */
    private void sendAsyncToolResponse(Integer requestId, Object result, Session targetSession) {
        try {
            if (targetSession == null || !targetSession.isOpen()) {
                LOGGER.log(Level.WARNING,
                        "Cannot send async response for request {0}: originating WebSocket session is closed",
                        requestId);
                return;
            }

            ObjectNode response = responseBuilder.objectNode();
            response.put("jsonrpc", "2.0");
            response.put("id", requestId);
            response.set("result", responseBuilder.createToolResponse(result));

            String message = objectMapper.writeValueAsString(response);
            targetSession.getRemote().sendString(message, LOG_ON_FAILURE);

            LOGGER.log(Level.INFO, "Sent async tool response for request ID: {0}", requestId);
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Error sending async tool response", e);
        }
    }

    /**
     * Data class to hold project information.
     */
    private static class ProjectData {
        final String path;
        final String displayName;

        ProjectData(String path, String displayName) {
            this.path = path;
            this.displayName = displayName;
        }
    }

    /**
     * Retrieves project data from NetBeans Platform.
     */
    private List<ProjectData> getOpenProjectsData() {
        List<ProjectData> projectDataList = new ArrayList<>();
        Project[] openProjects = OpenProjects.getDefault().getOpenProjects();

        for (Project project : openProjects) {
            String path = project.getProjectDirectory().getPath();
            String displayName = ProjectUtils.getInformation(project).getDisplayName();
            projectDataList.add(new ProjectData(path, displayName));
        }

        return projectDataList;
    }

    /**
     * Lists available resources.
     */
    private JsonNode handleResourcesList() {
        ArrayNode resources = responseBuilder.arrayNode();

        // Get project data from NetBeans
        List<ProjectData> projectDataList = getOpenProjectsData();

        // Build MCP response from the data
        for (ProjectData projectData : projectDataList) {
            ObjectNode resource = responseBuilder.objectNode();
            resource.put("uri", "project://" + projectData.path);
            resource.put("name", projectData.displayName);
            resource.put("description", "NetBeans project: " + projectData.displayName);
            resource.put("mimeType", "application/json");
            resources.add(resource);
        }

        ObjectNode result = responseBuilder.objectNode();
        result.set("resources", resources);
        return result;
    }

    /**
     * Reads a resource.
     */
    private JsonNode handleResourcesRead(JsonNode params) {
        String uri = params.get("uri").asText();

        if (uri.startsWith("project://")) {
            String projectPath = uri.substring("project://".length());
            //XXX: This is probably doing the wrong thing
            return getProjectInfo(projectPath);
        }

        throw new IllegalArgumentException("Unknown resource URI: " + uri);
    }

    /**
     * Lists available prompts.
     */
    private JsonNode handlePromptsList() {
        ArrayNode prompts = responseBuilder.arrayNode();

        ObjectNode codeReviewPrompt = responseBuilder.objectNode();
        codeReviewPrompt.put("name", "code_review");
        codeReviewPrompt.put("description", "Review code in NetBeans project");
        prompts.add(codeReviewPrompt);

        ObjectNode result = responseBuilder.objectNode();
        result.set("prompts", prompts);
        return result;
    }

    // Helper methods

    private JsonNode getProjectInfo(String projectPath) {
        FileObject projectDir = FileUtil.toFileObject(new File(projectPath));
        if (projectDir == null) {
            throw new IllegalArgumentException("Project not found: " + projectPath);
        }

        ObjectNode projectInfo = responseBuilder.objectNode();
        projectInfo.put("path", projectPath);
        projectInfo.put("name", projectDir.getName());

        ArrayNode files = responseBuilder.arrayNode();
        // projectInfo.set("files", files);

        return projectInfo;
    }

    private ObjectNode createToolDefinition(String toolName, String description, String schemaFileName) {
        ObjectNode tool = responseBuilder.objectNode();
        tool.put("name", toolName);
        tool.put("description", description);

        try {
            // Load parameter schema from JSON file
            String schemaPath = "/org/openbeans/claude/netbeans/tools/schemas/" + schemaFileName + ".json";
            InputStream inputStream = getClass().getResourceAsStream(schemaPath);

            if (inputStream == null) {
                // Fall back to empty schema if file not found
                LOGGER.warning("Schema file not found: " + schemaPath);
                ObjectNode inputSchema = responseBuilder.objectNode();
                inputSchema.put("type", "object");
                inputSchema.set("properties", responseBuilder.objectNode());
                inputSchema.set("required", responseBuilder.arrayNode());
                tool.set("inputSchema", inputSchema);
            } else {
                ObjectMapper mapper = new ObjectMapper();
                JsonNode schema = mapper.readTree(inputStream);
                inputStream.close();

                // Set the loaded schema as inputSchema
                tool.set("inputSchema", schema);
            }

        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Error loading parameter schema for: " + toolName, e);
            // Return minimal schema as fallback
            ObjectNode inputSchema = responseBuilder.objectNode();
            inputSchema.put("type", "object");
            inputSchema.set("properties", responseBuilder.objectNode());
            inputSchema.set("required", responseBuilder.arrayNode());
            tool.set("inputSchema", inputSchema);
        }

        return tool;
    }

    /**
     * Register a newly-connected Claude Code WebSocket session. Selection
     * tracking + diff-tab tracking start when the first session arrives
     * and stop when the last one leaves (see
     * {@link #removeWebSocketSession(Session)}).
     */
    public void addWebSocketSession(Session session) {
        if (session == null) {
            return;
        }
        boolean wasEmpty = webSocketSessions.isEmpty();
        webSocketSessions.add(session);
        if (wasEmpty) {
            startSelectionTracking();
            startDiffTabTracking();
        }
    }

    /**
     * Unregister a closed WebSocket session.
     */
    public void removeWebSocketSession(Session session) {
        if (session == null) {
            return;
        }
        webSocketSessions.remove(session);
        if (webSocketSessions.isEmpty()) {
            stopSelectionTracking();
            stopDiffTabTracking();
        }
    }

    /**
     * Starts tracking selection changes in editors.
     */
    private void startSelectionTracking() {
        // Listen for TopComponent activation changes
        topComponentListener = new PropertyChangeListener() {
            @Override
            public void propertyChange(PropertyChangeEvent evt) {
                if (TopComponent.Registry.PROP_ACTIVATED.equals(evt.getPropertyName())) {
                    TopComponent activated = TopComponent.getRegistry().getActivated();
                    if (activated != null) {
                        trackEditorSelection(activated);
                    }
                }
            }
        };

        TopComponent.getRegistry().addPropertyChangeListener(topComponentListener);

        // Track the currently active editor if any
        TopComponent activated = TopComponent.getRegistry().getActivated();
        if (activated != null) {
            trackEditorSelection(activated);
        }

        LOGGER.log(Level.FINE, "Started selection tracking");
    }

    /**
     * Stops tracking selection changes.
     */
    private void stopSelectionTracking() {
        // Remove TopComponent listener
        if (topComponentListener != null) {
            TopComponent.getRegistry().removePropertyChangeListener(topComponentListener);
            topComponentListener = null;
        }

        // Remove all selection listeners
        for (Map.Entry<JTextComponent, CaretListener> entry : selectionListeners.entrySet()) {
            entry.getKey().removeCaretListener(entry.getValue());
        }
        selectionListeners.clear();
        currentTextComponent = null;

        LOGGER.log(Level.FINE, "Stopped selection tracking");
    }

    /**
     * Starts tracking diff tab closures for async response handling.
     */
    private void startDiffTabTracking() {
        diffTabListener = new PropertyChangeListener() {
            @Override
            public void propertyChange(PropertyChangeEvent evt) {
                if (TopComponent.Registry.PROP_TC_CLOSED.equals(evt.getPropertyName())) {
                    TopComponent closed = (TopComponent) evt.getNewValue();
                    if (closed != null) {
                        String tabName = closed.getDisplayName();
                        if (tabName != null && DiffTabTracker.isTracked(tabName)) {
                            handleDiffTabClosed(tabName);
                        }
                    }
                }
            }
        };

        TopComponent.getRegistry().addPropertyChangeListener(diffTabListener);
        LOGGER.log(Level.FINE, "Started diff tab tracking");
    }

    /**
     * Stops tracking diff tab closures.
     */
    private void stopDiffTabTracking() {
        if (diffTabListener != null) {
            TopComponent.getRegistry().removePropertyChangeListener(diffTabListener);
            diffTabListener = null;
        }
        LOGGER.log(Level.FINE, "Stopped diff tab tracking");
    }

    /**
     * Handles a diff tab being closed, sending the async response.
     */
    private void handleDiffTabClosed(String tabName) {
        AsyncHandler handler = DiffTabTracker.remove(tabName);
        if (handler != null) {
            LOGGER.log(Level.INFO, "Diff tab closed: {0}", tabName);

            // Create response with DIFF_REJECTED status
            List<Content> contentList = new ArrayList<>();
            contentList.add(new Content("text", "DIFF_REJECTED"));
            contentList.add(new Content("text", tabName));
            OpenDiffResult result = new OpenDiffResult(contentList);

            handler.sendResponse(result);
        }
    }

    /**
     * Tracks selection changes in the given TopComponent if it's an editor.
     */
    private void trackEditorSelection(TopComponent tc) {
        // EditorCookie.getOpenedPanes() asserts it runs on the EDT. This
        // method is usually called from the TopComponent registry listener
        // (EDT), but the initial call from startSelectionTracking() comes
        // from the WebSocket connect (Jetty thread) -- marshal it over.
        if (!javax.swing.SwingUtilities.isEventDispatchThread()) {
            javax.swing.SwingUtilities.invokeLater(() -> trackEditorSelection(tc));
            return;
        }
        try {
            Node[] nodes = tc.getActivatedNodes();
            if (nodes != null && nodes.length > 0) {
                EditorCookie editorCookie = nodes[0].getLookup().lookup(EditorCookie.class);
                if (editorCookie != null) {
                    JTextComponent[] panes = editorCookie.getOpenedPanes();
                    if (panes != null && panes.length > 0) {
                        JTextComponent textComponent = panes[0];

                        // Only track if it's a different component
                        if (textComponent != currentTextComponent) {
                            // Remove listener from previous component
                            if (currentTextComponent != null) {
                                CaretListener listener = selectionListeners.remove(currentTextComponent);
                                if (listener != null) {
                                    currentTextComponent.removeCaretListener(listener);
                                }
                            }

                            // Add listener to new component
                            currentTextComponent = textComponent;
                            CaretListener listener = new CaretListener() {
                                @Override
                                public void caretUpdate(CaretEvent e) {
                                    sendSelectionChangeEvent(textComponent, nodes[0]);
                                }
                            };

                            textComponent.addCaretListener(listener);
                            selectionListeners.put(textComponent, listener);

                            // Send initial selection event
                            sendSelectionChangeEvent(textComponent, nodes[0]);
                        }
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error tracking editor selection", e);
        }
    }

    /**
     * Sends a selection_changed event to Claude Code via WebSocket.
     */
    private void sendSelectionChangeEvent(JTextComponent textComponent, Node node) {
        try {
            if (webSocketSessions.isEmpty()) {
                return;
            }

            // Get selection details
            String selectedText = textComponent.getSelectedText();
            int selectionStart = textComponent.getSelectionStart();
            int selectionEnd = textComponent.getSelectionEnd();

            // Get document and file info
            Document doc = textComponent.getDocument();
            DataObject dataObject = node.getLookup().lookup(DataObject.class);

            if (doc instanceof StyledDocument && dataObject != null) {
                StyledDocument styledDoc = (StyledDocument) doc;
                FileObject fileObject = dataObject.getPrimaryFile();

                if (fileObject != null) {
                    ObjectNode params = buildSelectionChangedParams(
                            fileObject, styledDoc, selectedText, selectionStart, selectionEnd);
                    if (params == null) {
                        return;
                    }
                    ObjectNode notification = responseBuilder.createNotification("selection_changed", params);
                    String message = objectMapper.writeValueAsString(notification);
                    // Async: caret events fire on the EDT, and a blocking send can
                    // jam the EDT (and therefore all MCP tool calls) if the WebSocket
                    // peer stops draining its buffer. Broadcast to every
                    // connected Claude tab.
                    for (Session s : webSocketSessions) {
                        if (s.isOpen()) {
                            s.getRemote().sendString(message, LOG_ON_FAILURE);
                        }
                    }

                    LOGGER.log(Level.FINE, "Sent selection_changed event: {0}", message);
                }
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error sending selection change event", e);
        }
    }

    /**
     * Builds the selection_changed payload, or returns null if the FileObject
     * has no on-disk path (e.g. files inside a JAR or other virtual filesystem).
     * Returning null tells the caller to skip the notification.
     */
    ObjectNode buildSelectionChangedParams(FileObject fileObject,
                                            StyledDocument styledDoc,
                                            String selectedText,
                                            int selectionStart,
                                            int selectionEnd) {
        // FileUtil.toFile() returns null for non-local FileObjects.
        File file = toLocalFile(fileObject);
        if (file == null) {
            return null;
        }
        String absolutePath = file.getAbsolutePath();
        String fileUrl = "file://" + absolutePath;

        // Calculate line and column positions (0-based for protocol)
        int startLine = NbDocument.findLineNumber(styledDoc, selectionStart);
        int startColumn = NbDocument.findLineColumn(styledDoc, selectionStart);
        int endLine = NbDocument.findLineNumber(styledDoc, selectionEnd);
        int endColumn = NbDocument.findLineColumn(styledDoc, selectionEnd);

        // Create selection_changed notification
        ObjectNode params = responseBuilder.objectNode();

        // Add text (selected text or empty string)
        params.put("text", selectedText != null ? selectedText : "");

        // Add file paths
        params.put("filePath", absolutePath);
        params.put("fileUrl", fileUrl);

        // Add selection object
        ObjectNode selection = responseBuilder.objectNode();

        ObjectNode start = responseBuilder.objectNode();
        start.put("line", startLine);
        start.put("character", startColumn);
        selection.set("start", start);

        ObjectNode end = responseBuilder.objectNode();
        end.put("line", endLine);
        end.put("character", endColumn);
        selection.set("end", end);

        // Set isEmpty based on whether there's selected text
        selection.put("isEmpty", selectedText == null || selectedText.isEmpty());

        params.set("selection", selection);

        return params;
    }

    /** Test seam: wraps {@link FileUtil#toFile} so tests can simulate non-local FileObjects. */
    File toLocalFile(FileObject fileObject) {
        return FileUtil.toFile(fileObject);
    }
}