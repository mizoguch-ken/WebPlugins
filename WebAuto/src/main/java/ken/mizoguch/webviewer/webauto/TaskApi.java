package ken.mizoguch.webviewer.webauto;

/**
 * Public JavaScript sub-facade ({@code webauto.tasks()}) inspecting active/historical tasks,
 * cancelling work, and resolving human-in-the-loop confirmations.
 */
public final class TaskApi {

    private final TaskManager tasks_;

    TaskApi(TaskManager tasks) {
        tasks_ = tasks;
    }

    public Boolean isIdle() {
        return Boolean.valueOf(tasks_.isIdle());
    }

    public String active() {
        return JsonUtil.GSON.toJson(tasks_.activeTasksJsonArray());
    }

    public String list() {
        return tasks_.listJson();
    }

    public String status(String taskId) {
        return tasks_.statusJson(taskId);
    }

    public String result(String taskId) {
        return tasks_.resultJson(taskId);
    }

    public String latestResult() {
        return tasks_.latestResult();
    }

    public Boolean cancel(String taskId) {
        return Boolean.valueOf(tasks_.cancel(taskId));
    }

    public Integer cancelAll() {
        return Integer.valueOf(tasks_.cancelAll());
    }

    public Boolean confirm(String confirmId, boolean approved) {
        return Boolean.valueOf(tasks_.resolveConfirmation(confirmId, approved));
    }
}
