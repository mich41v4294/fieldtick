package app.fieldtick.lint

import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.Vendor
import com.android.tools.lint.detector.api.CURRENT_API
import com.android.tools.lint.detector.api.Issue

/** Registers FieldTick's architecture checks (documented in docs/LINT_RULES.md). */
class FieldTickIssueRegistry : IssueRegistry() {
    override val issues: List<Issue> = listOf(
        ToastInComposeDetector.ISSUE,
        RunCatchingSuspendDetector.ISSUE,
        MissingNbspBeforeUnitDetector.ISSUE,
        RawMaterialDialogDetector.ISSUE,
        GraphFromComposableDetector.ISSUE,
        DirectSharedPreferencesDetector.ISSUE,
    )

    override val api: Int = CURRENT_API

    // Lint 32 (AGP 9.x) is the oldest API level the checks are written against.
    override val minApi: Int = 14

    override val vendor: Vendor = Vendor(vendorName = "FieldTick", identifier = "app.fieldtick:lint-rules")
}
