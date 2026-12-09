package io.github.lturcsanyi.gtodo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

// Process-wide scope for delayed (undoable) writes, so they still run if the
// activity is closed during the undo window.
object AppScope : CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.IO)
