package dev.dependencymanager.acp

/** Application-level output: no ACP SDK types escape the adapter. */
final class PromptResult {
    final String text
    final String stopReason

    PromptResult(String text, String stopReason) {
        this.text = text
        this.stopReason = stopReason
    }

    boolean isCompleted() {
        stopReason == 'end_turn'
    }
}
