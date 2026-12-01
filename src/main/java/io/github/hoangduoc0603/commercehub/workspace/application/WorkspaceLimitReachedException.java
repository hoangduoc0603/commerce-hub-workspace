package io.github.hoangduoc0603.commercehub.workspace.application;

// Account đã sở hữu đủ số Workspace cho phép (BR-03). Không biết gì về HTTP: adapter web đổi thành response 409.
public class WorkspaceLimitReachedException extends RuntimeException {

    private final int limit;

    public WorkspaceLimitReachedException(int limit) {
        super("Workspace limit reached: " + limit);
        this.limit = limit;
    }

    public int getLimit() {
        return limit;
    }
}
