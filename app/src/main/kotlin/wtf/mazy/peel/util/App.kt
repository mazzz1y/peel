package wtf.mazy.peel.util

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** The process-wide context and scope, set as the application starts. */
@SuppressLint("StaticFieldLeak")
object App {

    lateinit var appContext: Context
        private set

    lateinit var appScope: CoroutineScope
        private set

    fun initialize(context: Context) {
        appContext = context
        appScope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, throwable ->
                Log.e("App", "Background work failed", throwable)
            }
        )
    }
}
