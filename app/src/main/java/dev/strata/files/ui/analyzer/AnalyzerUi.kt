package dev.strata.files.ui.analyzer

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import dev.strata.files.vfs.VfsPath

/**
 * What one Analyser tab shows. The tab pager disposes pages that are swiped away and overlays replace the tabs,
 * so this lives outside the composable: coming back lands on the same view, folder and scroll position.
 */
class AnalyzerUi {
    /** The scanned root this state belongs to; another root starts over. */
    var root: VfsPath? = null
        private set
    var view by mutableStateOf(AnalyzerView.SUMMARY)
    /** Folder open in All files; null for the scan root. */
    var allFilesDir by mutableStateOf<VfsPath?>(null)
    /** One list position per All files folder, so going back up lands where the user left. */
    val allFilesScroll = HashMap<VfsPath, LazyListState>()
    val detailScroll = HashMap<AnalyzerView, LazyListState>()

    fun reset(root: VfsPath) {
        this.root = root
        view = AnalyzerView.SUMMARY
        allFilesDir = null
        allFilesScroll.clear()
        detailScroll.clear()
    }
}

/** Holds an [AnalyzerUi] per Analyser tab id for the activity's lifetime. */
class AnalyzerViewModel : ViewModel() {
    private val tabs = HashMap<Long, AnalyzerUi>()

    fun ui(tabId: Long): AnalyzerUi = tabs.getOrPut(tabId) { AnalyzerUi() }

    /** Opens [view] of the analysis of [root] in tab [tabId]; a different root starts over. */
    fun show(tabId: Long, root: VfsPath, view: AnalyzerView) {
        val ui = ui(tabId)
        if (ui.root != root) ui.reset(root)
        ui.view = view
    }

    /** Forgets tabs that were closed. */
    fun retain(tabIds: Collection<Long>) { tabs.keys.retainAll(tabIds.toSet()) }
}
