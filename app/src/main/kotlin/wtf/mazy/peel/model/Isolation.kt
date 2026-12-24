package wtf.mazy.peel.model

sealed interface Isolation<out P : ProxyChoice> {
    val isSandboxed: Boolean
        get() = this is Sandboxed

    val isEphemeral: Boolean
        get() = this is Sandboxed && ephemeral

    val proxyOrNull: P?
        get() = (this as? Sandboxed)?.proxy

    companion object {
        /** [stored] with the edits that turned [from] into [to]; proxy and lifetime are separate edits. */
        fun <P : ProxyChoice> withChanges(
            stored: Isolation<P>,
            from: Isolation<P>,
            to: Isolation<P>,
        ): Isolation<P> = when {
            to == from -> stored
            stored is Sandboxed && from is Sandboxed && to is Sandboxed -> Sandboxed(
                ephemeral = if (to.ephemeral != from.ephemeral) to.ephemeral else stored.ephemeral,
                proxy = if (to.proxy != from.proxy) to.proxy else stored.proxy,
            )
            else -> to
        }
    }

    data object Shared : Isolation<Nothing>

    data class Sandboxed<out P : ProxyChoice>(val ephemeral: Boolean, val proxy: P) : Isolation<P>
}
