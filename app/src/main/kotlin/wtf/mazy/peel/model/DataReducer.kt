package wtf.mazy.peel.model

object DataReducer {

    fun withExistingProxies(state: DataState): DataState {
        val proxyUuids = state.proxyUuids
        return state.copy(
            webApps = state.webApps.map { it.withExistingProxy(proxyUuids) },
            groups = state.groups.map { it.withExistingProxy(proxyUuids) },
        )
    }

    fun movingWebAppsToGroup(state: DataState, uuids: Set<String>, groupUuid: String?): DataState {
        // Order is scoped to a group, so a moved app has to be renumbered onto the end of the
        // destination; keeping its old value would collide with whatever already sits there.
        var nextOrder = state.webApps
            .filter { it.uuid !in uuids && it.groupUuid == groupUuid }
            .maxOfOrNull { it.order }
            ?.plus(1) ?: 0
        val movedOrders = state.webApps
            .filter { it.uuid in uuids }
            .sortedBy { it.order }
            .associate { it.uuid to nextOrder++ }
        return state.copy(
            webApps = state.webApps.map { webApp ->
                val order = movedOrders[webApp.uuid] ?: return@map webApp
                webApp.copy(groupUuid = groupUuid, order = order)
            },
        )
    }

    /** Web apps whose group is gone belong to none, or no screen would list them. */
    fun withExistingGroups(state: DataState): DataState {
        val groupUuids = state.groups.mapTo(mutableSetOf()) { it.uuid }
        val stranded = state.webApps
            .filter { it.groupUuid != null && it.groupUuid !in groupUuids }
            .mapTo(mutableSetOf()) { it.uuid }
        return if (stranded.isEmpty()) state else movingWebAppsToGroup(state, stranded, groupUuid = null)
    }

    fun reorderingWebApps(state: DataState, orderedUuids: List<String>): DataState {
        val requested = orderedUuids.toSet()
        val orders = state.webApps
            .groupBy { it.groupUuid }
            .values
            .filter { scope -> scope.any { it.uuid in requested } }
            .flatMap { scope ->
                reordered(scope.sortedBy { it.order }.map { it.uuid }, orderedUuids).entries
            }
            .associate { it.key to it.value }
        return state.copy(
            webApps = state.webApps.map { webApp ->
                orders[webApp.uuid]?.let { webApp.copy(order = it) } ?: webApp
            },
        )
    }

    fun reorderingGroups(state: DataState, orderedUuids: List<String>): DataState {
        val orders = reordered(state.groups.sortedBy { it.order }.map { it.uuid }, orderedUuids)
        return state.copy(groups = state.groups.map { it.copy(order = orders.getValue(it.uuid)) })
    }

    // The dragged list can lack rows, such as one waiting for its delete to be undone. Those keep
    // their place, and the others are dealt into the places left.
    private fun reordered(current: List<String>, requested: List<String>): Map<String, Int> {
        val moved = requested.toSet().intersect(current.toSet())
        val next = moved.iterator()
        return current
            .map { if (it in moved) next.next() else it }
            .withIndex()
            .associate { it.value to it.index }
    }
}
