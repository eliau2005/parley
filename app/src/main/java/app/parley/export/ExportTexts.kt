package app.parley.export

import app.parley.R
import app.parley.background.Attention

val ExportProblem.sentence: Int
    get() = when (this) {
        ExportProblem.NO_ACCESS -> R.string.export_no_access
        ExportProblem.FOLDER_GONE -> R.string.export_folder_gone
        ExportProblem.NO_SPACE -> R.string.export_no_space
        ExportProblem.OTHER -> R.string.export_other
    }

/** These two need another choice of folder. The others pass by themselves, or after freeing space. */
val ExportProblem.needsFolder: Boolean get() = this == ExportProblem.NO_ACCESS || this == ExportProblem.FOLDER_GONE

fun Attention.exportProblem(problem: ExportProblem?) =
    if (problem == null) cancel(Attention.EXPORT) else show(Attention.EXPORT, R.string.export_stopped, problem.sentence)
