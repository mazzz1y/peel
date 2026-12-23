package wtf.mazy.peel.ui.dialog

import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.suspendCancellableCoroutine
import wtf.mazy.peel.R
import wtf.mazy.peel.util.dismissOnDestroyOf
import kotlin.coroutines.resume

/** Shows the dialog and waits for the answer; any way of closing it but the button is a no. */
suspend fun MaterialAlertDialogBuilder.awaitConfirmation(
    activity: AppCompatActivity,
    @StringRes positiveRes: Int,
): Boolean = suspendCancellableCoroutine { cont ->
    var confirmed = false
    val dialog = setPositiveButton(positiveRes) { _, _ -> confirmed = true }
        .setNegativeButton(R.string.cancel, null)
        .setOnDismissListener { if (cont.isActive) cont.resume(confirmed) }
        .create()
    dialog.show()
    dialog.dismissOnDestroyOf(activity)
    cont.invokeOnCancellation { dialog.dismiss() }
}
