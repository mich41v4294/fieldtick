package app.fieldtick.ui.connect

import app.fieldtick.R
import app.fieldtick.model.TransportKind
import app.fieldtick.session.LinkProblem

/**
 * Localised, actionable text for every WP-0 [LinkProblem] variant.
 * Shared by the Connect sheet banner and the Device screen.
 */
fun linkProblemText(text: TextResolver, problem: LinkProblem): String = when (problem) {
    is LinkProblem.MtuTooSmall -> text.get(R.string.ft_dev_mtu_too_small, problem.detector, problem.required)
    is LinkProblem.PermissionDenied -> text.get(
        R.string.ft_connect_problem_permission,
        problem.link.badge,
        problem.reason.ifBlank { text.get(R.string.ft_setup_error_unknown) },
    )
    is LinkProblem.UnlockRequired -> text.get(R.string.ft_connect_problem_unlock)
    is LinkProblem.Detached -> text.get(R.string.ft_connect_problem_detached)
    LinkProblem.NetworkUnavailable -> text.get(R.string.ft_connect_problem_network)
}

/** String resource for the concise headline of a [LinkProblem]. */
fun linkProblemTitleRes(problem: LinkProblem): Int = when (problem) {
    is LinkProblem.MtuTooSmall -> R.string.ft_connect_problem_title_mtu
    is LinkProblem.PermissionDenied -> R.string.ft_connect_problem_title_permission
    is LinkProblem.UnlockRequired -> R.string.ft_connect_problem_title_unlock
    is LinkProblem.Detached -> R.string.ft_connect_problem_title_detached
    LinkProblem.NetworkUnavailable -> R.string.ft_connect_problem_title_network
}

/** True when opening system app settings can help resolve [problem]. */
fun linkProblemOpensSettings(problem: LinkProblem): Boolean =
    problem is LinkProblem.PermissionDenied && problem.link != TransportKind.USB
