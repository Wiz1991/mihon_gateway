package moe.radar.mihon_gateway.service

import moe.radar.mihon_gateway.extension.ExtensionIndex
import moe.radar.mihon_gateway.extension.ExtensionInstaller
import moe.radar.mihon_gateway.extension.HeldBackReleases
import moe.radar.mihon_gateway.extension.InstalledExtensions
import moe.radar.mihon_gateway.proto.InstallExtensionRequest
import moe.radar.mihon_gateway.proto.ListExtensionsResponse
import moe.radar.mihon_gateway.proto.UninstallExtensionRequest
import moe.radar.mihon_gateway.proto.UpdateExtensionRequest
import moe.radar.mihon_gateway.proto.listExtensionsResponse

class ExtensionCalls(
    private val index: ExtensionIndex,
    private val installed: InstalledExtensions,
    private val installer: ExtensionInstaller,
    private val heldBack: HeldBackReleases,
) {
    suspend fun list(): ListExtensionsResponse {
        index.refreshUnlessItJustFailed()
        val offered = index.offers.map { offer ->
            val running = installed.find(offer.pkgName)
            val newEvasions = heldBack.evasionsOf(offer.pkgName, offer.versionCode) - running?.evasions.orEmpty()
            toProto(offer, running, newEvasions)
        }
        val notOffered = installed.all().filter { index.find(it.release.packageName) == null }.map(::notOfferedToProto)
        return listExtensionsResponse { extensions += offered + notOffered }
    }

    suspend fun install(request: InstallExtensionRequest) =
        logFailure { explainFailure(::refusedBecauseOf) { installer.install(request.pkgName, request.acceptCheckEvasion) } }

    suspend fun update(request: UpdateExtensionRequest) {
        installed.find(request.pkgName) ?: throw refused("${request.pkgName} is not installed")
        logFailure { explainFailure(::refusedBecauseOf) { installer.install(request.pkgName, request.acceptCheckEvasion) } }
    }

    suspend fun uninstall(request: UninstallExtensionRequest) {
        val wasPresent = logFailure { explainFailure(::refusedBecauseOf) { installer.uninstallIfPresent(request.pkgName) } }
        if (!wasPresent) throw refused("${request.pkgName} is not installed")
    }
}
