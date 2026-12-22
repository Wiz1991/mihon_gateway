package moe.radar.mihon_gateway.network

import okhttp3.Dispatcher

fun dispatcherWithLimitPerHostOnly(): Dispatcher = Dispatcher().apply { maxRequests = Int.MAX_VALUE }
