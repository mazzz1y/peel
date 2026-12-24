package wtf.mazy.peel.ui.webapplist

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import wtf.mazy.peel.R
import wtf.mazy.peel.model.DataManager
import wtf.mazy.peel.ui.common.ListEmptyState
import wtf.mazy.peel.ui.dragReorderCallback
import wtf.mazy.peel.util.App
import wtf.mazy.peel.util.applyBottomScreenInsets
import wtf.mazy.peel.util.setBottomClearance

class WebAppListFragment : Fragment(R.layout.fragment_web_app_list) {
    private lateinit var adapter: WebAppListAdapter
    private lateinit var list: RecyclerView
    private lateinit var emptyState: ListEmptyState
    private var itemTouchHelper: ItemTouchHelper? = null

    private val dragScale = 1.05f
    private var dragging = false
    private var unsavedOrders = 0

    var groupFilter: String? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        groupFilter = arguments?.getString(ARG_GROUP_FILTER)

        adapter = WebAppListAdapter(
            activity = requireAppCompatActivity(),
            selection = (activity as? WebAppListHost)?.selectionController,
        )
        adapter.groupFilter = groupFilter
        val isEmpty = adapter.updateWebAppList()

        list = view.findViewById(R.id.web_app_list)
        emptyState = ListEmptyState(view.findViewById(R.id.empty_state_text))

        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        list.applyBottomScreenInsets()
        applyBottomClearance()

        attachDragHelper()
        updateDragEnabled()
        emptyState.render(isEmpty)

        (activity as? WebAppListHost)?.registerFragment(groupFilter, this)
    }

    override fun onDestroyView() {
        (activity as? WebAppListHost)?.unregisterFragment(groupFilter)
        super.onDestroyView()
    }

    fun updateWebAppList() {
        // The stored order would take the dragged row from under the finger, or put back one just dropped.
        if (dragging || unsavedOrders > 0) return
        val isEmpty = adapter.updateWebAppList()
        updateDragEnabled()
        emptyState.render(isEmpty)
    }

    fun applyBottomClearance() {
        list.setBottomClearance((activity as WebAppListHost).listBottomClearance)
    }

    private fun attachDragHelper() {
        itemTouchHelper = ItemTouchHelper(itemTouchCallback)
        itemTouchHelper?.attachToRecyclerView(list)
    }

    private fun updateDragEnabled() {
        val selection = (activity as? WebAppListHost)?.selectionController
        if (selection?.isActive == true) {
            itemTouchHelper?.attachToRecyclerView(null)
        } else {
            itemTouchHelper?.attachToRecyclerView(list)
        }
    }

    private fun requireAppCompatActivity(): AppCompatActivity =
        requireNotNull(activity as? AppCompatActivity) {
            "WebAppListFragment must be hosted by an AppCompatActivity."
        }

    private val itemTouchCallback =
        dragReorderCallback(
            onMove = { from, to -> adapter.moveItem(from, to) },
            onDrop = {
                // A rotation ends the drag after this view is gone.
                val order = adapter.currentList.map { it.entity.uuid }
                dragging = false
                unsavedOrders += 1
                App.appScope.launch(Dispatchers.Main.immediate) {
                    try {
                        DataManager.reorderWebApps(order)
                    } finally {
                        unsavedOrders -= 1
                        if (view != null) updateWebAppList()
                    }
                }
            },
            onPickUp = ::animatePickedUp,
            onRelease = ::animateDropped,
        )

    private fun animatePickedUp(view: View) {
        dragging = true
        AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, "scaleX", 1f, dragScale),
                ObjectAnimator.ofFloat(view, "scaleY", 1f, dragScale),
                ObjectAnimator.ofFloat(view, "elevation", view.elevation, 16f),
            )
            duration = 150
            start()
        }
    }

    private fun animateDropped(view: View) {
        AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, "scaleX", dragScale, 1f),
                ObjectAnimator.ofFloat(view, "scaleY", dragScale, 1f),
                ObjectAnimator.ofFloat(view, "elevation", 16f, 2f),
            )
            duration = 150
            start()
        }
    }

    companion object {
        const val ARG_GROUP_FILTER = "group_filter"
        const val UNGROUPED_FILTER = "__ungrouped__"

        fun newInstance(groupFilter: String?): WebAppListFragment {
            return WebAppListFragment().apply {
                arguments = Bundle().apply { putString(ARG_GROUP_FILTER, groupFilter) }
            }
        }
    }
}
