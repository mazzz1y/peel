package wtf.mazy.peel.ui.linksheet

import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.addCallback
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_COLLAPSED
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.launch
import wtf.mazy.peel.R
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.model.LinkChoice
import wtf.mazy.peel.model.LinkOrigin
import wtf.mazy.peel.model.LinkSheetRows
import wtf.mazy.peel.model.LinkSubject
import wtf.mazy.peel.model.LinkTarget
import wtf.mazy.peel.model.MediaKind
import wtf.mazy.peel.model.Redirectors
import wtf.mazy.peel.model.UnwrappedLink
import wtf.mazy.peel.model.WebApp
import wtf.mazy.peel.model.hasWebAppRelatedTo
import wtf.mazy.peel.model.ownerFor
import wtf.mazy.peel.model.searched
import wtf.mazy.peel.ui.common.ListEmptyState
import wtf.mazy.peel.ui.common.scrollToTopOnChange
import wtf.mazy.peel.ui.dialog.InputDialogConfig
import wtf.mazy.peel.ui.dialog.UrlField
import wtf.mazy.peel.ui.dialog.dismissOnDestroyOf
import wtf.mazy.peel.ui.dialog.showInputDialogRaw
import wtf.mazy.peel.ui.entitylist.PendingDeletes
import wtf.mazy.peel.ui.webapplist.SearchBar
import wtf.mazy.peel.util.LinkMatch
import wtf.mazy.peel.util.LinkOwner
import wtf.mazy.peel.util.applyBottomScreenInsets
import wtf.mazy.peel.util.byAffinity
import wtf.mazy.peel.util.copyToClipboard
import wtf.mazy.peel.util.isSingleWindowHost
import wtf.mazy.peel.util.linkMatch
import wtf.mazy.peel.util.openersOf

/**
 * What to do with a link or a piece of media, as a sheet rising from the bottom like the system's
 * share sheet: what was pressed, its actions, then the web apps to open a web link in, shown as
 * the web-app list's cards in selection mode. Resting, it shows the web apps related to the link,
 * best first; pulled up, or on TV and car screens through its Search button, it shows them all under
 * their search field in place of the target and actions. On TV and car screens it fills the
 * screen. It is Peel's own surface, so it takes Peel's theme even when a web app's window, with
 * its own surface colours, opens it. Every opening ends in exactly one [LinkChoice].
 */
class LinkSheet private constructor(
    private val activity: AppCompatActivity,
    private val subject: LinkSubject,
    private val origin: LinkOrigin,
    private val tapped: Boolean,
    private val everyApp: List<WebApp>,
    private val groupTitles: Map<String, String>,
    private val onChoice: (LinkChoice) -> Unit,
) : BottomSheetDialog(ContextThemeWrapper(activity, R.style.AppTheme), R.style.AppTheme_LinkSheet) {

    private var target = LinkTarget.of(subject)
    private val candidates = LinkSheetRows.candidates(everyApp, origin)

    private var matches = emptyMap<WebApp, LinkMatch>()
    private var query = ""
    private var rows = emptyList<WebApp>()
    private var chosen: LinkChoice = LinkChoice.Dismissed
    private val adapter = LinkSheetAdapter(groupTitles, ::pick)
    private lateinit var decor: View
    private lateinit var actions: LinkSheetActions

    private val singleWindow = context.isSingleWindowHost()

    private var shortWindow = false

    /** The web apps and their search, when there is a list at all. */
    private var apps: Apps? = null

    private class Apps(val emptyState: ListEmptyState, val bar: SearchBar)

    private lateinit var fold: LinkSheetFold

    /** The link every choice uses, as last edited; null for media that is not a link. */
    private val link: UnwrappedLink? get() = target.link

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.view_link_sheet)
        decor = checkNotNull(window).decorView
        bindTarget()
        bindActions()
        // Without a web link, or with no web app to open it in, the sheet has no list to search.
        link?.takeIf { candidates.isNotEmpty() }?.let(::bindApps)
        setOnDismissListener { onChoice(chosen) }
        setUpSheet()
    }

    private fun <V : View> view(id: Int): V = decor.requireViewById(id)

    private fun onClick(id: Int, action: () -> Unit) = view<View>(id).setOnClickListener { action() }

    private fun bindTarget() {
        view<ImageView>(R.id.linkSheetTargetIcon).setImageResource(subjectIcon())
        val targetView = view<View>(R.id.linkSheetTarget)
        // On the whole target rather than the title alone, which would take the target's taps.
        targetView.setOnLongClickListener {
            val title = target.title ?: return@setOnLongClickListener false
            context.copyToClipboard(title, R.string.text_copied)
            true
        }
        if (link != null) targetView.setOnClickListener { editLink() } else targetView.isClickable = false
        onClick(R.id.linkSheetShare) { target.shareable?.let { choose(LinkChoice.Share(it, target.title)) } }
        showTarget()
    }

    @DrawableRes
    private fun subjectIcon(): Int = when (subject) {
        is LinkSubject.Web -> R.drawable.ic_symbols_link_24
        is LinkSubject.Media -> when (subject.kind) {
            MediaKind.IMAGE -> R.drawable.ic_symbols_image_wght300_24
            MediaKind.VIDEO -> R.drawable.ic_symbols_movie_wght300_24
            MediaKind.AUDIO -> R.drawable.ic_symbols_music_note_wght300_24
        }
    }

    private fun showTarget() {
        val title = target.title
        view<TextView>(R.id.linkSheetTargetTitle).text = title ?: target.shownAddress
        view<TextView>(R.id.linkSheetTargetAddress).apply {
            text = target.shownAddress
            isVisible = title != null
        }
        view<View>(R.id.linkSheetShare).isVisible = target.shareable != null
    }

    private fun bindActions() {
        val image = subject.image
        actions = LinkSheetActions(
            view(R.id.linkSheetActions),
            hasLink = link != null,
            hasImage = image != null,
            window = origin as? LinkOrigin.Window,
        ) { app -> chooseForLink { LinkChoice.ExternalApp(it.launchUrl, app) } }
        if (image != null) {
            onClick(R.id.linkSheetDownloadImage) { choose(LinkChoice.DownloadImage(image)) }
            onClick(R.id.linkSheetShareImage) { choose(LinkChoice.ShareImage(image)) }
        }
        onClick(R.id.linkSheetThisWindow) { chooseForLink { LinkChoice.CurrentWindow(it.launchUrl) } }
        onClick(R.id.linkSheetIncognito) { chooseForLink { LinkChoice.Incognito(it.launchUrl) } }
        onClick(R.id.linkSheetSystem) { chooseForLink { LinkChoice.System(it.launchUrl) } }
        onClick(R.id.linkSheetAdd) { chooseForLink { LinkChoice.Add(it.destination) } }
        onClick(R.id.linkSheetSearch, ::startSearch)
        showLinkActions()
    }

    private fun showLinkActions() {
        val current = link
        val tie = current?.takeIf { tapped }?.let { everyApp.ownerFor(it.destination) } as? LinkOwner.Tie
        val windowApp = (origin as? LinkOrigin.Window.App)?.app
        actions.show(
            openers = current?.launchUrl?.let(context::openersOf),
            canAdd = current != null && !everyApp.hasWebAppRelatedTo(
                related = { it.linkMatch(current.destination).related },
                sandboxOf = DataManager::effectiveSandbox,
            ),
            // Nothing pulls the sheet up on TV and car screens, and a window too short for the best
            // matches folds them away with nothing saying where they went, so a button opens them.
            canSearch = current != null && (singleWindow || shortWindow) && candidates.isNotEmpty(),
            onlyApps = tie != null,
            windowTied = tie != null && tie.apps.any { it.uuid == windowApp?.uuid },
        )
    }

    private fun bindApps(current: UnwrappedLink) {
        val list = view<RecyclerView>(R.id.linkSheetList)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        adapter.scrollToTopOnChange { list }
        list.applyBottomScreenInsets()
        val bar = view<SearchBar>(R.id.linkSheetSearchBar)
        bar.bindKeyboard(WindowCompat.getInsetsController(checkNotNull(window), bar))
        bar.onQueryChanged = { text ->
            query = text
            render()
        }
        bar.onSearch = { rows.firstOrNull()?.let(::pick) }
        bar.onActiveChanged = { active ->
            if (active || !fold.rest()) fold.render()
            if (!active && singleWindow) view<View>(R.id.linkSheetSearch).requestFocus()
        }
        // Only the web apps' own view claims back, so the resting sheet keeps its predictive back.
        // Enabling the callback re-registers it after the sheet's, which is what lets it win.
        val searchBack = onBackPressedDispatcher.addCallback(this, enabled = false) {
            when {
                bar.lowerKeyboard() -> Unit
                bar.isActive -> bar.close()
                else -> behavior.state = STATE_COLLAPSED
            }
        }
        fold = LinkSheetFold(
            behavior,
            view(R.id.linkSheetRoot),
            singleWindow,
            bar,
            onWebAppsShown = { searchBack.isEnabled = it },
            onFitChanged = { fits ->
                shortWindow = !fits
                showLinkActions()
            },
        )
        apps = Apps(ListEmptyState(view(R.id.linkSheetEmptyState)), bar)
        reorder(current)
    }

    private fun setUpSheet() {
        view<View>(R.id.linkSheetHandle).isVisible = !singleWindow
        view<View>(R.id.linkSheetApps).isVisible = apps != null
        val root = view<View>(R.id.linkSheetRoot)
        // Without the handle, the target keeps from the top the inset it keeps from the sides.
        if (singleWindow) {
            root.updatePadding(top = context.resources.getDimensionPixelSize(R.dimen.list_card_margin_horizontal))
        }
        if (apps == null) {
            root.applyBottomScreenInsets()
            fold = LinkSheetFold(behavior, root, singleWindow, bar = null)
        }
        refold()
    }

    private fun refold() = fold.update(restingRows(), rows.size)

    private fun restingRows(): Int = LinkSheetRows.restingCount(rows, matches::getValue)

    private fun startSearch() {
        val bar = apps?.bar ?: return
        fold.expandForSearch()
        bar.isVisible = true
        bar.focusQuery()
    }

    private fun reorder(current: UnwrappedLink) {
        matches = candidates.byAffinity(current.destination)
        render()
    }

    private fun render() {
        val apps = apps ?: return
        rows = matches.keys.toList().searched(query, groupTitles)
        adapter.submit(rows)
        apps.emptyState.render(rows.isEmpty())
    }

    private fun editLink() {
        val current = link ?: return
        lateinit var input: EditText
        val config = InputDialogConfig(
            hintRes = R.string.url,
            prefill = current.launchUrl,
            url = true,
            accepts = UrlField.FULL,
            onInputReady = { input = it },
        )
        val dialog = activity.showInputDialogRaw(config) { field, _ ->
            applyLink(Redirectors.unwrap(field.text.toString().trim()))
        }
        input.requestFocus()
        dialog.window?.let { WindowCompat.getInsetsController(it, input).show(WindowInsetsCompat.Type.ime()) }
    }

    private fun applyLink(edited: UnwrappedLink) {
        target = target.edited(edited)
        showTarget()
        showLinkActions()
        reorder(edited)
        refold()
    }

    private fun pick(app: WebApp) = chooseForLink { LinkChoice.App(app, it.launchUrl) }

    private fun chooseForLink(choice: (UnwrappedLink) -> LinkChoice) {
        link?.let { choose(choice(it)) }
    }

    private fun choose(choice: LinkChoice) {
        chosen = choice
        dismiss()
    }

    companion object {
        /**
         * Asks what to do with [subject], opened from [origin]. [onChoice] gets exactly one
         * answer, after the sheet is gone; closing it answers [LinkChoice.Dismissed]. A [tapped]
         * link that web apps set as default for their site tie for shows only the web apps.
         */
        fun show(
            activity: AppCompatActivity,
            subject: LinkSubject,
            origin: LinkOrigin,
            tapped: Boolean = false,
            onChoice: (LinkChoice) -> Unit,
        ) {
            activity.lifecycleScope.launch {
                val pending = PendingDeletes.webApps
                val everyApp = if (subject is LinkSubject.Web) {
                    DataManager.queryAllWebApps().filterNot { it.uuid in pending }
                } else emptyList()
                if (activity.isFinishing) {
                    onChoice(LinkChoice.Dismissed)
                    return@launch
                }
                val groupTitles = DataManager.groups.associate { it.uuid to it.title }
                LinkSheet(activity, subject, origin, tapped, everyApp, groupTitles, onChoice).run {
                    show()
                    dismissOnDestroyOf(activity)
                }
            }
        }
    }
}
