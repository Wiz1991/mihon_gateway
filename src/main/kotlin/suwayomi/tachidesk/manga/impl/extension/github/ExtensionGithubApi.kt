package suwayomi.tachidesk.manga.impl.extension.github

/*
 * Copyright (C) Contributors to the Suwayomi project
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. https://mozilla.org/MPL/2.0/.
 */

import com.google.protobuf.util.JsonFormat
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.radar.mihon_gateway.extension.store.Store
import okhttp3.HttpUrl.Companion.toHttpUrl
import uy.kohesive.injekt.injectLazy

object ExtensionGithubApi {
    private val json = Json { ignoreUnknownKeys = true }
    private val network: NetworkHelper by injectLazy()
    private const val MAX_BYTES = 16 * 1024 * 1024

    @Serializable
    private data class Legacy(
        val name: String, val pkg: String, val apk: String, val lang: String,
        val code: Int, val version: String, val nsfw: Int,
        val hasReadme: Int = 0, val hasChangelog: Int = 0,
        val sources: List<LegacySource> = emptyList(),
    )

    @Serializable
    private data class LegacySource(val name: String, val lang: String, val id: Long, val baseUrl: String)

    internal fun supports(version: String): Boolean {
        val parts = version.split('.')
        return parts.size in 2..3 && parts[0] == "1" &&
            parts[1].toIntOrNull() in 3..6 && parts.all { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    suspend fun findExtensions(repo: String): List<OnlineExtension> {
        val bytes = download(repo)
        if (!repo.toHttpUrl().encodedPath.endsWith(".pb") && bytes.toString(Charsets.UTF_8).trimStart().startsWith("[")) {
            return legacy(bytes, repo)
        }
        val index = index(bytes, repo)
        val list = when (index.extensionsCase) {
            Store.Index.ExtensionsCase.EXTENSIONLIST -> index.extensionList
            Store.Index.ExtensionsCase.EXTENSIONLISTURL -> {
                val url = resolve(repo, index.extensionListUrl)
                val content = download(url)
                if (url.toHttpUrl().encodedPath.endsWith(".pb")) Store.ExtensionList.parseFrom(unpack(content))
                else Store.ExtensionList.newBuilder().also {
                    JsonFormat.parser().ignoringUnknownFields().merge(content.toString(Charsets.UTF_8), it)
                }.build()
            }
            else -> error("Extension index has no extension list")
        }
        return extensions(list, repo)
    }

    private suspend fun download(url: String): ByteArray = network.client.newCall(GET(url)).awaitSuccess().use {
        val bytes = it.body.byteStream().readNBytes(MAX_BYTES + 1)
        require(bytes.size <= MAX_BYTES) { "Extension index exceeds 16 MiB" }
        bytes
    }

    private fun unpack(bytes: ByteArray): ByteArray {
        if (bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return bytes
        return java.util.zip.GZIPInputStream(bytes.inputStream()).use {
            val data = it.readNBytes(MAX_BYTES + 1)
            require(data.size <= MAX_BYTES) { "Decompressed extension index exceeds 16 MiB" }
            data
        }
    }

    private fun index(bytes: ByteArray, repo: String): Store.Index =
        if (repo.toHttpUrl().encodedPath.endsWith(".pb")) Store.Index.parseFrom(unpack(bytes))
        else Store.Index.newBuilder().also {
            JsonFormat.parser().ignoringUnknownFields().merge(bytes.toString(Charsets.UTF_8), it)
        }.build()

    /** Offline parser uses the same path as network ingestion. Linked lists are fetched separately. */
    internal fun parse(bytes: ByteArray, repo: String): List<OnlineExtension> {
        if (!repo.toHttpUrl().encodedPath.endsWith(".pb") && bytes.toString(Charsets.UTF_8).trimStart().startsWith("[")) {
            return legacy(bytes, repo)
        }
        val index = index(bytes, repo)
        require(index.hasExtensionList()) { "Extension index has no inline extension list" }
        return extensions(index.extensionList, repo)
    }

    private fun extensions(list: Store.ExtensionList, repo: String): List<OnlineExtension> =
        list.extensionsList.filter { supports(it.extensionLib) }.map { ext ->
            require(ext.packageName.isNotBlank() && ext.versionCode in 1..Int.MAX_VALUE.toLong()) { "Invalid extension identity/version" }
            require(ext.versionName.substringBeforeLast('.') == ext.extensionLib) { "Inconsistent extension API version" }
            val languages = ext.sourcesList.map { it.language }.distinct()
            OnlineExtension(
                repo = repo.toHttpUrl().resolve(".").toString(), name = ext.name,
                pkgName = ext.packageName, apkName = resolve(repo, ext.resources.apkUrl),
                lang = languages.singleOrNull() ?: "all", versionCode = ext.versionCode.toInt(),
                versionName = ext.versionName,
                isNsfw = ext.contentWarningValue >= Store.ContentWarning.CONTENT_WARNING_MIXED_VALUE,
                hasReadme = false, hasChangelog = false,
                iconUrl = resolve(repo, ext.resources.iconUrl),
                jarUrl = ext.resources.jarUrl.takeIf { it.isNotBlank() }?.let { resolve(repo, it) },
                sources = ext.sourcesList.map { OnlineExtensionSource(it.name, it.language, it.id, it.homeUrl) },
            )
        }.also { entries ->
            require(entries.map { it.pkgName }.distinct().size == entries.size) { "Duplicate extension package" }
        }

    private fun legacy(bytes: ByteArray, repo: String): List<OnlineExtension> {
        val base = repo.toHttpUrl().resolve(".").toString()
        return json.decodeFromString<List<Legacy>>(bytes.toString(Charsets.UTF_8))
            .filter { supports(it.version) }.map {
                OnlineExtension(base, it.name.substringAfter("Tachiyomi: "), it.pkg,
                    getApkUrl(base, it.apk), it.lang, it.code, it.version, it.nsfw == 1,
                    it.hasReadme == 1, it.hasChangelog == 1,
                    it.sources.map { source -> OnlineExtensionSource(source.name, source.lang, source.id, source.baseUrl) },
                    "${base}icon/${it.pkg}.png")
            }
    }

    private fun resolve(repo: String, resource: String): String {
        require(resource.isNotBlank()) { "Missing extension resource URL" }
        return requireNotNull(repo.toHttpUrl().resolve(resource)) { "Invalid extension resource URL" }.toString()
    }

    fun getApkUrl(repo: String, apkName: String): String =
        if (apkName.startsWith("https://") || apkName.startsWith("http://")) apkName.toHttpUrl().toString()
        else resolve(repo, "apk/$apkName")
}
