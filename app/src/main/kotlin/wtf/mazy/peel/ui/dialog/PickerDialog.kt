package wtf.mazy.peel.ui.dialog

import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import wtf.mazy.peel.R
import wtf.mazy.peel.model.WebApp
import wtf.mazy.peel.ui.PickerRecyclerAdapter
import wtf.mazy.peel.ui.common.showIcon
import wtf.mazy.peel.util.dismissOnDestroyOf

object PickerDialog {
    fun <T> show(
        activity: AppCompatActivity,
        title: CharSequence,
        items: List<T>,
        onPick: (T) -> Unit,
        configure: MaterialAlertDialogBuilder.() -> Unit = {},
        bind: (T, ImageView, TextView, TextView, TextView) -> Unit,
    ): AlertDialog {
        val recycler = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            setPadding(
                0, resources.getDimensionPixelSize(R.dimen.dialog_list_top_padding), 0, 0,
            )
        }
        var dialog: AlertDialog? = null
        recycler.adapter = PickerRecyclerAdapter(
            items = items,
            onClick = { item ->
                dialog?.dismiss()
                onPick(item)
            },
            bind = bind,
        )
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(recycler)
            .apply(configure)
            .show()
            .dismissOnDestroyOf(activity)
        return dialog
    }

    /** Lets the user choose one of [apps] in a dialog titled [title], with no search. */
    fun showWebAppDialog(
        activity: AppCompatActivity,
        title: CharSequence,
        apps: List<WebApp>,
        onPick: (WebApp) -> Unit,
        onDismiss: () -> Unit,
    ) {
        show(
            activity = activity,
            title = title,
            items = apps,
            onPick = onPick,
            configure = { setOnDismissListener { onDismiss() } },
        ) { webApp, icon, name, _, _ ->
            name.text = webApp.title
            icon.showIcon(webApp.resolveIcon())
        }
    }
}
