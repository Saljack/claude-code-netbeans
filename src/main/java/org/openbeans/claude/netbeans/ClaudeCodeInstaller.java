package org.openbeans.claude.netbeans;

import org.openide.modules.ModuleInstall;
import org.openide.util.Exceptions;
import org.openide.util.RequestProcessor;
import org.openide.util.lookup.ServiceProvider;

import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.netbeans.api.project.ui.OpenProjects;

/**
 * Manages the lifecycle of the Claude Code NetBeans plugin.
 * Handles installation, startup, and shutdown of the plugin components.
 */
@ServiceProvider(service = ClaudeCodeStatusService.class)
public class ClaudeCodeInstaller extends ModuleInstall implements PropertyChangeListener, ClaudeCodeStatusService {
    
    private static final Logger LOGGER = Logger.getLogger(ClaudeCodeInstaller.class.getName());
    private static final RequestProcessor RP = new RequestProcessor("ClaudeCode", 1);
    
    private WebSocketMCPServer mcpServer;
    private NetBeansMCPHandler mcpHandler;
    private LockFileManager lockFileManager;
    
    /**
     * Called when the module is first installed.
     */
    @Override
    public void restored() {
        LOGGER.info("Claude Code NetBeans plugin is starting up...");

        quietJettyWebSocketNoise();

        // Initialize components
        initializeComponents();

        // Start the MCP server
        startMCPServer();

        // Listen for project changes to update lock file
         OpenProjects.getDefault().addPropertyChangeListener(this);

        LOGGER.info("Claude Code NetBeans plugin started successfully");
    }

    /**
     * Suppress NetBeans' modal warning dialog for the benign
     * {@link java.nio.channels.ClosedChannelException} that Jetty logs
     * on every Claude CLI exit (Ctrl+C, /exit, tab close) -- the client
     * tears the socket down without a proper close frame, Jetty logs
     * the trace at SEVERE, and NetBeans' root-logger dialog handler
     * pops a "Warning" modal even though we already handle the close in
     * {@link MCPWebSocketHandler#onWebSocketClose}.
     * <p>
     * The dialog is fired by a {@link java.util.logging.Handler}
     * attached to the JUL root logger. JUL doesn't apply parent-logger
     * filters to records propagated upward -- it only invokes the
     * parent's handlers -- so a filter on the Jetty logger doesn't
     * help. We wrap every existing root handler with a filter that
     * drops records whose {@code thrown} is (or wraps) a
     * ClosedChannelException; every other error still passes.
     */
    private static void quietJettyWebSocketNoise() {
        // Route 1: filter at every Handler attached to the JUL root
        // logger -- catches all SEVERE records logged via
        // Logger.log(...).
        java.util.logging.Logger root = java.util.logging.Logger.getLogger("");
        for (java.util.logging.Handler h : root.getHandlers()) {
            java.util.logging.Filter existing = h.getFilter();
            h.setFilter(record -> {
                if (isClosedChannel(record.getThrown())) {
                    return false;
                }
                return existing == null || existing.isLoggable(record);
            });
        }

        // Route 2: Jetty's WebSocketCoreSession.onEof rethrows the
        // ClosedChannelException into its threadpool, where NetBeans'
        // default UncaughtExceptionHandler turns it into the dialog.
        // Delegate to the previous handler for anything that isn't
        // ClosedChannelException.
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
            if (isClosedChannel(ex)) {
                return;
            }
            if (previous != null) {
                previous.uncaughtException(thread, ex);
            }
        });
    }

    private static boolean isClosedChannel(Throwable t) {
        while (t != null) {
            if (t instanceof java.nio.channels.ClosedChannelException) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }
    
    /**
     * Called when the module is being uninstalled.
     */
    @Override
    public void uninstalled() {
        LOGGER.info("Claude Code NetBeans plugin is shutting down...");
        
         OpenProjects.getDefault().removePropertyChangeListener(this);
        
        // Stop MCP server
        stopMCPServer();
        
        // Clean up lock file
        if (lockFileManager != null) {
            lockFileManager.removeLockFile();
        }
        
        LOGGER.info("Claude Code NetBeans plugin shut down complete");
    }
    
    /**
     * Called when NetBeans is closing.
     */
    @Override
    public void close() {
        uninstalled();
    }
    
    /**
     * Handles property changes, particularly open projects changes.
     */
    @Override
    public void propertyChange(PropertyChangeEvent evt) {
         if (OpenProjects.PROPERTY_OPEN_PROJECTS.equals(evt.getPropertyName())) {
             // Update lock file when projects change
             RP.post(() -> {
                 if (lockFileManager != null) {
                     lockFileManager.updateLockFile();
                 }
             });
         }
    }
    
    /**
     * Initializes all plugin components.
     */
    private void initializeComponents() {
        try {
            // Create MCP handler
            mcpHandler = new NetBeansMCPHandler();
            
            // Create WebSocket server
            mcpServer = new WebSocketMCPServer(mcpHandler);
            
            // Create lock file manager
            lockFileManager = new LockFileManager();
            
            LOGGER.info("Claude Code components initialized");
            
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Failed to initialize Claude Code components", e);
            Exceptions.printStackTrace(e);
        }
    }
    
    /**
     * Starts the MCP WebSocket server and creates the lock file.
     */
    private void startMCPServer() {
        RP.post(() -> {
            try {
                // Validate incoming connections against the same token written to the lock file
                mcpServer.setAuthToken(lockFileManager.getAuthToken());

                // Start the WebSocket server
                if (mcpServer.start()) {
                    int port = mcpServer.getPort();
                    long pid = LockFileManager.getCurrentProcessId();
                    
                    // Create lock file with server information
                    lockFileManager.createLockFile(port, pid);
                    
                    LOGGER.log(Level.INFO, "Claude Code MCP server started on port {0}, PID {1}", 
                              new Object[]{port, pid});
                } else {
                    LOGGER.severe("Failed to start Claude Code MCP server");
                }
                
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error starting Claude Code MCP server", e);
                Exceptions.printStackTrace(e);
            }
        });
    }
    
    /**
     * Stops the MCP WebSocket server.
     */
    private void stopMCPServer() {
        if (mcpServer != null && mcpServer.isRunning()) {
            try {
                mcpServer.stop();
                LOGGER.info("Claude Code MCP server stopped");
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error stopping Claude Code MCP server", e);
            }
        }
    }
    
    /**
     * Gets the current status of the Claude Code integration.
     * 
     * @return status information
     */
    @Override
    public String getStatus() {
        StringBuilder status = new StringBuilder();
        status.append("<b>Claude Code NetBeans Integration</b><br>");
        
        if (mcpServer != null) {
            if (mcpServer.isRunning()) {
                status.append("🟢 MCP Server: Running on port ").append(mcpServer.getPort()).append("<br>");
            } else {
                status.append("🔴 MCP Server: Stopped<br>");
            }
        } else {
            status.append("⚪ MCP Server: Not initialized<br>");
        }
        
        if (lockFileManager != null) {
            if (lockFileManager.isLockFileValid()) {
                status.append("🟢 Lock File: Created<br>");
            } else {
                status.append("🔴 Lock File: Not found<br>");
            }
        } else {
            status.append("⚪ Lock File: Not managed<br>");
        }
        
        status.append("🔧 Process ID: ").append(LockFileManager.getCurrentProcessId());
        
        return status.toString();
    }
    
    /**
     * Checks if the MCP server is currently running.
     * 
     * @return true if the server is running, false otherwise
     */
    @Override
    public boolean isServerRunning() {
        return mcpServer != null && mcpServer.isRunning();
    }
    
    /**
     * Gets the port number the MCP server is running on.
     * 
     * @return port number, or -1 if server is not running
     */
    @Override
    public String getAuthToken() {
        if (mcpServer != null && mcpServer.isRunning() && lockFileManager != null) {
            return lockFileManager.getAuthToken();
        }
        return null;
    }

    @Override
    public int getServerPort() {
        if (mcpServer != null && mcpServer.isRunning()) {
            return mcpServer.getPort();
        }
        return -1;
    }
    
    /**
     * Checks if the lock file is valid and accessible.
     * 
     * @return true if lock file is valid, false otherwise
     */
    @Override
    public boolean isLockFileValid() {
        return lockFileManager != null && lockFileManager.isLockFileValid();
    }
}