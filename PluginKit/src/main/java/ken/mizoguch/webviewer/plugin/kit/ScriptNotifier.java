package ken.mizoguch.webviewer.plugin.kit;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.web.WebEngine;
import ken.mizoguch.webviewer.plugin.WebViewerPlugin;
import netscape.javascript.JSException;

/**
 * a notification a plug-in sends to a function of the page.<br>
 *
 * The plug-in writes the javascript of the notification in the page, so the name of the function
 * is checked by ScriptFunction and the values of the notification are escaped by ScriptValue
 * before they reach this class.<br>
 *
 * A notification which carries values is kept in a queue and taken from the queue when the page
 * is executed : a page which does not read the notifications can not fill the memory of the
 * WebViewer, because the queue has a limit and a notification which does not fit it is dropped
 * and written in the console of the WebViewer.<br>
 *
 * The javascript is executed on the thread of the page, and only when the task of the page has
 * succeeded, so the page is ready to answer the notification.<br>
 *
 * The notification is sent with send() : notify() is the name of a final method of the class
 * Object, so the notification of a plug-in can not be named notify().
 *
 * @author mizoguch-ken
 */
public final class ScriptNotifier {

    /**
     * maximum number of the notifications kept for the page
     */
    public static final int QUEUE_MAX = 1024;

    /**
     * maximum number of queued notifications drained per JavaFX pulse
     */
    public static final int DRAIN_BATCH_MAX = 64;

    private final WebViewerPlugin host_;
    private final String dropped_;
    private final Supplier<String> droppedSupplier_;
    private final BlockingQueue<String> queue_;
    private final boolean resetOnNavigation_;
    private final Object stateLock_ = new Object();
    private final AtomicBoolean drainScheduled_ = new AtomicBoolean(false);
    private final AtomicBoolean pendingNoArg_ = new AtomicBoolean(false);

    private boolean pageWasReady_;
    private volatile String function_;
    private volatile WebEngine engine_;
    private volatile Worker.State state_;

    /**
     * a notification of a plug-in
     *
     * @param host the WebViewer which loaded the plug-in, the plug-in itself
     * @param dropped message written in the console of the WebViewer when a notification is dropped
     */
    public ScriptNotifier(WebViewerPlugin host, String dropped) {
        this(host, dropped, null, true);
    }

    /**
     * a notification of a plug-in whose dropped-notification message is resolved dynamically
     *
     * @param host the WebViewer which loaded the plug-in, the plug-in itself
     * @param droppedSupplier supplier producing the localized dropped message when needed
     */
    public ScriptNotifier(WebViewerPlugin host, Supplier<String> droppedSupplier) {
        this(host, null, droppedSupplier, true);
    }

    /**
     * a notification of a plug-in with configurable navigation reset behavior
     *
     * @param host the WebViewer which loaded the plug-in, the plug-in itself
     * @param droppedSupplier supplier producing the localized dropped message when needed
     * @param resetOnNavigation {@code true} to detach stale JS callbacks and clear queued events on reload
     */
    public ScriptNotifier(WebViewerPlugin host, Supplier<String> droppedSupplier, boolean resetOnNavigation) {
        this(host, null, droppedSupplier, resetOnNavigation);
    }

    private ScriptNotifier(WebViewerPlugin host, String dropped, Supplier<String> droppedSupplier,
            boolean resetOnNavigation) {
        host_ = host;
        dropped_ = dropped;
        droppedSupplier_ = droppedSupplier;
        resetOnNavigation_ = resetOnNavigation;
        queue_ = new LinkedBlockingQueue<>(QUEUE_MAX);
    }

    /**
     * the function of the page which reads the notification
     *
     * @param function name of the function, null when the page does not want the notification
     */
    public void setFunction(String function) {
        String validated = ((function != null) && !ScriptFunction.isValid(function)) ? null : function;
        synchronized (stateLock_) {
            function_ = validated;
        }
        scheduleDrainIfReady();
    }

    /**
     * the function of the page which reads the notification
     *
     * @return the name of the function, null when the page does not want the notification
     */
    public String function() {
        return function_;
    }

    /**
     * the engine of the page the notification is sent to
     *
     * @param engine the engine of the page
     */
    public void setEngine(WebEngine engine) {
        engine_ = engine;
        scheduleDrainIfReady();
    }

    /**
     * the state of the task of the page : the notification is sent only when the task has succeeded
     *
     * @param state the state of the task
     */
    public void setState(Worker.State state) {
        synchronized (stateLock_) {
            if (state == Worker.State.SUCCEEDED) {
                pageWasReady_ = true;
            } else if (resetOnNavigation_ && pageWasReady_
                    && ((state == Worker.State.SCHEDULED) || (state == Worker.State.RUNNING))) {
                function_ = null;
                pendingNoArg_.set(false);
                queue_.clear();
                pageWasReady_ = false;
            }
            state_ = state;
        }
        scheduleDrainIfReady();
    }

    /**
     * the notifications of the page which are not read yet
     *
     * @return the number of the notifications kept for the page
     */
    public int pending() {
        return queue_.size();
    }

    /**
     * forget the notifications of the page which are not read yet
     */
    public void clear() {
        synchronized (stateLock_) {
            pendingNoArg_.set(false);
            queue_.clear();
        }
    }

    /**
     * send the notification to the page with no value
     */
    public void send() {
        send(null);
    }

    /**
     * send the notification to the page with the values given
     *
     * @param arguments the values of the notification, already written in the javascript of the page
     * by ScriptValue
     */
    public void send(String arguments) {
        if (!enqueueInternal(arguments, true, false)) {
            return;
        }
        scheduleDrainIfReady();
    }

    private void scheduleDrainIfReady() {
        if ((state_ == Worker.State.SUCCEEDED) && (engine_ != null) && (function_ != null)
                && (!queue_.isEmpty() || pendingNoArg_.get())) {
            scheduleDrain();
        }
    }

    private void scheduleDrain() {
        if (drainScheduled_.compareAndSet(false, true)) {
            try {
                Platform.runLater(this::drain);
            } catch (IllegalStateException ex) {
                drainScheduled_.set(false);
            }
        }
    }

    /**
     * drain pending notifications onto the page when ready
     */
    void drain() {
        try {
            if ((function_ == null) || (state_ != Worker.State.SUCCEEDED) || (engine_ == null)) {
                return;
            }
            if (pendingNoArg_.compareAndSet(true, false)) {
                String function = function_;
                WebEngine engine = engine_;
                if ((function != null) && (engine != null) && (state_ == Worker.State.SUCCEEDED)) {
                    try {
                        engine.executeScript(function + "();");
                    } catch (JSException ex) {
                        host_.writeStackTrace(host_.functionName(), ex);
                    }
                }
            }
            int processed = 0;
            while ((processed < DRAIN_BATCH_MAX)
                    && (function_ != null) && (engine_ != null) && (state_ == Worker.State.SUCCEEDED)) {
                String value = queue_.poll();
                if (value == null) {
                    break;
                }
                processed++;
                String function = function_;
                WebEngine engine = engine_;
                if ((function == null) || (engine == null) || (state_ != Worker.State.SUCCEEDED)) {
                    break;
                }
                try {
                    engine.executeScript(function + "(" + value + ");");
                } catch (JSException ex) {
                    host_.writeStackTrace(host_.functionName(), ex);
                }
            }
        } finally {
            drainScheduled_.set(false);
            scheduleDrainIfReady();
        }
    }

    /**
     * keep the values of a notification for the page : the queue has a limit, so a page which
     * does not read the notifications can not fill the memory of the WebViewer, and the
     * notification which does not fit the queue is written in the console of the WebViewer.<br>
     * The method is kept out of Platform.runLater, so a plug-in checks its queue of
     * notifications without the thread of the page of javafx.
     *
     * @param arguments the values of the notification, already written in the javascript of the page
     * by ScriptValue, null when the notification has no value
     * @return true when the page wants the notification
     */
    boolean keep(String arguments) {
        return enqueueInternal(arguments, false, true);
    }

    private boolean enqueueInternal(String arguments, boolean markNoArg, boolean acceptedIfFull) {
        boolean dropped = false;
        synchronized (stateLock_) {
            if (function_ == null) {
                return false;
            }
            if (arguments != null) {
                if (!queue_.offer(arguments)) {
                    dropped = true;
                }
            } else if (markNoArg) {
                pendingNoArg_.set(true);
            }
        }
        if (dropped) {
            String message = (droppedSupplier_ != null) ? droppedSupplier_.get() : dropped_;
            host_.write(host_.functionName(), message, true);
            return acceptedIfFull;
        }
        return true;
    }

    /**
     * write the notification of the page : the method is kept out of Platform.runLater, so a
     * plug-in checks its queue of notifications without the thread of the page of javafx.
     *
     * @param arguments the values of the notification, already written in the javascript of the page
     * by ScriptValue, null when the notification has no value
     */
    void sendToPage(String arguments) {
        String function = function_;
        WebEngine engine = engine_;

        if (function == null) {
            return;
        }
        if (state_ != Worker.State.SUCCEEDED) {
            return;
        }
        if (engine == null) {
            return;
        }

        String value = "";
        if (arguments != null) {
            value = queue_.poll();
            if (value == null) {
                return;
            }
        }

        try {
            engine.executeScript(function + "(" + value + ");");
        } catch (JSException ex) {
            host_.writeStackTrace(host_.functionName(), ex);
        }
    }
}
