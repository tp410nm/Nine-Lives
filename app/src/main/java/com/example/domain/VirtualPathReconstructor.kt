package com.example.domain

import com.example.data.model.VirtualFolderDoc

/**
 * Cycle-safe folder hierarchy and virtual path reconstructor.
 * Fixes the web archive bug where sync flattened every item to "/<name>".
 */
object VirtualPathReconstructor {

    fun buildFolderPaths(folders: Collection<VirtualFolderDoc>): Map<String, String> {
        val byProviderId = folders.associateBy { it.providerFolderId }
        val cache = HashMap<String, String>(folders.size)

        fun resolve(providerFolderId: String, visiting: MutableSet<String>): String {
            cache[providerFolderId]?.let { return it }
            val folder = byProviderId[providerFolderId] ?: return ""
            if (!visiting.add(providerFolderId)) {
                return "/${sanitizeSegment(folder.name)}"
            }
            val parentId = folder.providerParentId
            val parentPath = if (!parentId.isNullOrBlank() && byProviderId.containsKey(parentId)) {
                resolve(parentId, visiting)
            } else {
                ""
            }
            visiting.remove(providerFolderId)
            val fullPath = if (parentPath.isEmpty() || parentPath == "/") {
                "/${sanitizeSegment(folder.name)}"
            } else {
                "$parentPath/${sanitizeSegment(folder.name)}"
            }
            cache[providerFolderId] = fullPath.take(2048)
            return cache[providerFolderId]!!
        }

        for (folder in folders) {
            resolve(folder.providerFolderId, mutableSetOf())
        }
        return cache
    }

    fun buildFilePath(
        fileName: String,
        providerParentId: String?,
        folderPathsByProviderId: Map<String, String>
    ): String {
        val cleanName = sanitizeSegment(fileName)
        val parentPath = if (!providerParentId.isNullOrBlank()) folderPathsByProviderId[providerParentId] else null
        val path = if (parentPath.isNullOrBlank() || parentPath == "/") {
            "/$cleanName"
        } else {
            "$parentPath/$cleanName"
        }
        return path.take(2048)
    }

    fun sanitizeSegment(raw: String): String {
        val cleaned = raw.replace(CR_LF_REGEX, " ").trim().replace('/', '_')
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "untitled" else cleaned
    }

    private val CR_LF_REGEX = Regex("[\\r\\n]+")
}
