package moe.radar.mihon_gateway.telemetry

import io.opentelemetry.api.common.Attributes
import io.opentelemetry.instrumentation.runtimemetrics.java8.GarbageCollector
import io.opentelemetry.instrumentation.runtimemetrics.java8.MemoryPools
import io.opentelemetry.instrumentation.runtimemetrics.java8.Threads
import moe.radar.mihon_gateway.extension.InstalledExtensions

fun startGauges(installed: InstalledExtensions, proxies: ProxyUse) {
    watchExtensions(installed)
    watchProxies(proxies)
    watchJvm()
}

private fun watchExtensions(installed: InstalledExtensions) {
    Telemetry.meter.gaugeBuilder("extension.installed").ofLongs().buildWithCallback { gauge ->
        for (release in installed.all().map { it.release }) {
            gauge.record(1, Attributes.of(Label.extension, release.packageName, Label.version, release.versionName))
        }
    }
}

private fun watchProxies(proxies: ProxyUse) {
    Telemetry.meter.gaugeBuilder("proxy.resting").ofLongs().buildWithCallback { gauge ->
        for ((name, isResting) in proxies.restsNowByName()) {
            gauge.record(if (isResting) 1 else 0, Attributes.of(Label.proxy, name))
        }
    }
}

private fun watchJvm() {
    MemoryPools.registerObservers(Telemetry.openTelemetry)
    GarbageCollector.registerObservers(Telemetry.openTelemetry)
    Threads.registerObservers(Telemetry.openTelemetry)
}
