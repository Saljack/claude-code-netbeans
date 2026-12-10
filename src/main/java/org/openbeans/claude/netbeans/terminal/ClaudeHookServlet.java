package org.openbeans.claude.netbeans.terminal;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Receives Claude Code HTTP hooks ({@link PlanHooks}). Requests must carry
 * the IDE's auth token; anything else is rejected.
 */
public final class ClaudeHookServlet extends HttpServlet {

    private static final Logger LOGGER = Logger.getLogger(ClaudeHookServlet.class.getName());
    private static final int MAX_BODY = 8 * 1024 * 1024;

    private final transient Supplier<String> token;

    public ClaudeHookServlet(Supplier<String> token) {
        this.token = token;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String expected = token.get();
        String provided = req.getHeader("Authorization");
        if (expected == null || provided == null
                || !MessageDigest.isEqual(("Bearer " + expected).getBytes(StandardCharsets.UTF_8),
                        provided.getBytes(StandardCharsets.UTF_8))) {
            resp.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        byte[] body = req.getInputStream().readNBytes(MAX_BODY);
        CompletableFuture<String> answer = PlanHooks.handle(new String(body, StandardCharsets.UTF_8));
        if (answer.isDone()) {
            write(resp, answer.join());
            return;
        }
        AsyncContext async = req.startAsync();
        async.setTimeout((PlanHooks.APPROVAL_TIMEOUT_SECONDS + 60) * 1000L);
        answer.whenComplete((json, error) -> {
            try {
                write((HttpServletResponse) async.getResponse(), error == null ? json : PlanHooks.NO_DECISION);
            } catch (IOException | RuntimeException ex) {
                LOGGER.log(Level.FINE, "Claude hook answer not delivered", ex);
            } finally {
                try {
                    async.complete();
                } catch (RuntimeException ex) {
                    LOGGER.log(Level.FINE, "Claude hook request already finished", ex);
                }
            }
        });
    }

    private static void write(HttpServletResponse resp, String json) throws IOException {
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        resp.getWriter().write(json);
    }
}
